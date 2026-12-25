#!/usr/bin/env node
import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";
import { findTaskById } from "../dag/task-loader.mjs";

const REF_RE = /\$ref:\s*['"]?#\/components\/([a-zA-Z0-9_]+)\/([a-zA-Z0-9_.-]+)['"]?/g;
const DEFAULT_MAX_FILE_LINES = 140;
const DEFAULT_MAX_FILE_CHARS = 5500;

/**
 * Pure Node line/indentation index for OpenAPI 3.x YAML files.
 * Extracts path entries and component entries without external YAML libraries.
 */
export function indexOpenApi(yamlText) {
  const lines = yamlText.split(/\r?\n/);
  const paths = new Map();
  const components = new Map(); // "section/name" -> blockText

  let topSection = null;
  let compSection = null;

  let curPathKey = null;
  let curPathStart = -1;

  let curCompKey = null;
  let curCompStart = -1;

  const flushPath = (endLine) => {
    if (curPathKey !== null) {
      let end = endLine;
      while (end > curPathStart && lines[end - 1].trim() === "") end -= 1;
      paths.set(curPathKey, lines.slice(curPathStart, end).join("\n"));
      curPathKey = null;
      curPathStart = -1;
    }
  };

  const flushComp = (endLine) => {
    if (curCompKey !== null) {
      let end = endLine;
      while (end > curCompStart && lines[end - 1].trim() === "") end -= 1;
      components.set(curCompKey, lines.slice(curCompStart, end).join("\n"));
      curCompKey = null;
      curCompStart = -1;
    }
  };

  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i];
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith("#")) continue;

    const indent = line.length - line.trimStart().length;

    if (indent === 0) {
      flushPath(i);
      flushComp(i);
      compSection = null;
      const m = line.match(/^([a-zA-Z0-9_-]+):/);
      topSection = m ? m[1] : null;
      continue;
    }

    if (topSection === "paths") {
      if (indent === 2 && /^(?:"\/|'\/|\/)/.test(trimmed)) {
        flushPath(i);
        const keyMatch = trimmed.match(/^["']?(\/[^"':]*)["']?\s*:/);
        if (keyMatch) {
          curPathKey = keyMatch[1].trim();
          curPathStart = i;
        }
      }
      continue;
    }

    if (topSection === "components") {
      if (indent === 2) {
        flushComp(i);
        const m = trimmed.match(/^([a-zA-Z0-9_-]+):/);
        compSection = m ? m[1] : null;
      } else if (indent === 4 && compSection) {
        flushComp(i);
        const m = trimmed.match(/^([a-zA-Z0-9_.-]+):/);
        if (m) {
          curCompKey = `${compSection}/${m[1]}`;
          curCompStart = i;
        }
      }
    }
  }

  flushPath(lines.length);
  flushComp(lines.length);

  return { paths, components, totalLines: lines.length, totalBytes: Buffer.byteLength(yamlText, "utf8") };
}

function collectRefs(text) {
  const refs = [];
  REF_RE.lastIndex = 0;
  let m;
  while ((m = REF_RE.exec(text)) !== null) {
    refs.push(`${m[1]}/${m[2]}`);
  }
  return refs;
}

/**
 * Extract only matching OpenAPI paths and the recursively reachable $ref component subset.
 */
export function sliceOpenApi(yamlText, requestedPaths = []) {
  const index = indexOpenApi(yamlText);
  if (!requestedPaths || requestedPaths.length === 0) {
    return {
      requestedPaths: [],
      matchedPaths: [],
      missingPaths: [],
      yaml: "",
      componentKeys: [],
      missingRefs: [],
      baselineLines: index.totalLines,
      baselineBytes: index.totalBytes,
    };
  }

  const matched = [];
  const matchedPathSet = new Set();
  const missingPaths = [];
  for (const req of requestedPaths) {
    let reqHit = false;
    for (const [apiPath, block] of index.paths.entries()) {
      const hit = req.endsWith("*")
        ? apiPath.startsWith(req.slice(0, -1))
        : apiPath === req || apiPath.startsWith(`${req}/`);
      if (hit) {
        reqHit = true;
        if (!matchedPathSet.has(apiPath)) {
          matchedPathSet.add(apiPath);
          matched.push({ apiPath, block });
        }
      }
    }
    if (!reqHit) missingPaths.push(req);
  }

  const visited = new Set();
  const queue = [];
  for (const item of matched) {
    for (const ref of collectRefs(item.block)) {
      if (!visited.has(ref)) {
        visited.add(ref);
        queue.push(ref);
      }
    }
  }

  const missingRefs = [];
  while (queue.length > 0) {
    const key = queue.shift();
    const block = index.components.get(key);
    if (!block) {
      missingRefs.push(key);
      continue;
    }
    for (const nested of collectRefs(block)) {
      if (!visited.has(nested)) {
        visited.add(nested);
        queue.push(nested);
      }
    }
  }

  const resolvedKeys = [...visited].filter((k) => index.components.has(k)).sort();
  const bySection = new Map();
  for (const key of resolvedKeys) {
    const [sec] = key.split("/");
    if (!bySection.has(sec)) bySection.set(sec, []);
    bySection.get(sec).push(index.components.get(key));
  }

  const parts = [];
  if (matched.length > 0) {
    parts.push("paths:");
    for (const item of matched) parts.push(item.block);
  }
  if (bySection.size > 0) {
    parts.push("components:");
    for (const [sec, blocks] of bySection.entries()) {
      parts.push(`  ${sec}:`);
      for (const b of blocks) parts.push(b);
    }
  }

  return {
    requestedPaths,
    matchedPaths: matched.map((m) => m.apiPath),
    missingPaths,
    componentKeys: resolvedKeys,
    missingRefs,
    yaml: parts.join("\n"),
    baselineLines: index.totalLines,
    baselineBytes: index.totalBytes,
  };
}

/**
 * Slice specific table sections (### 4.x <table_name> ...) from docs/DATABASE.md.
 */
export function sliceDatabaseMd(dbText, tableNames = []) {
  const lines = dbText.split(/\r?\n/);
  const baselineLines = lines.length;
  const baselineBytes = Buffer.byteLength(dbText, "utf8");
  if (!tableNames || tableNames.length === 0) {
    return { requestedTables: [], matchedTables: [], missingTables: [], markdown: "", baselineLines, baselineBytes };
  }

  const wanted = new Set(tableNames.map((t) => t.trim()));
  const foundNames = new Set();
  const sections = [];

  for (let i = 0; i < lines.length; i += 1) {
    const m = lines[i].match(/^###\s+4\.\d+\s+([a-zA-Z0-9_]+)/);
    if (!m) continue;
    const tableName = m[1];
    if (!wanted.has(tableName)) continue;
    foundNames.add(tableName);
    let end = i + 1;
    while (end < lines.length && !/^#{2,3}\s+/.test(lines[end])) {
      end += 1;
    }
    while (end > i + 1 && lines[end - 1].trim() === "") end -= 1;
    sections.push({ tableName, startLine: i + 1, endLine: end, content: lines.slice(i, end).join("\n") });
  }

  const missingTables = tableNames.map((t) => t.trim()).filter((t) => !foundNames.has(t));
  return {
    requestedTables: tableNames,
    matchedTables: sections.map((s) => ({
      tableName: s.tableName,
      startLine: s.startLine,
      endLine: s.endLine,
    })),
    missingTables,
    markdown: sections.map((s) => s.content).join("\n\n"),
    baselineLines,
    baselineBytes,
  };
}

function extractSignatures(filePath, content) {
  const lines = content.split(/\r?\n/);
  const sigs = [];
  const ext = path.extname(filePath);
  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i];
    const isJsSig =
      /\.(mjs|js|ts|tsx|vue)$/.test(ext) &&
      /^\s*export\s+(default\s+)?(async\s+)?(function|class|const|let|type|interface|enum)\b/.test(line);
    const isJavaSig =
      ext === ".java" &&
      /^\s*(public|protected|@RestController|@Controller|@Service|@GetMapping|@PostMapping|@PutMapping|@PatchMapping|@DeleteMapping|@RequestMapping)/.test(
        line,
      );
    if (isJsSig || isJavaSig) {
      sigs.push(`L${i + 1}: ${line.trim()}`);
    }
  }
  return sigs;
}

function extractLocalImports(filePath, content, repoRoot) {
  const found = [];
  const importRe = /^\s*import\s+(?:[\s\S]*?\s+from\s+)?["'](\.[^"']+)["']/gm;
  let m;
  while ((m = importRe.exec(content)) !== null) {
    const spec = m[1];
    const baseDir = path.dirname(path.resolve(repoRoot, filePath));
    const candidates = [
      path.resolve(baseDir, spec),
      path.resolve(baseDir, `${spec}.mjs`),
      path.resolve(baseDir, `${spec}.ts`),
      path.resolve(baseDir, `${spec}.js`),
    ];
    for (const c of candidates) {
      if (fs.existsSync(c) && fs.statSync(c).isFile()) {
        found.push(path.relative(repoRoot, c).replaceAll("\\", "/"));
        break;
      }
    }
  }
  return [...new Set(found)];
}

export function readSourceSnippet(repoRoot, relPath, opts = {}) {
  const maxLines = opts.maxLines ?? DEFAULT_MAX_FILE_LINES;
  const maxChars = opts.maxChars ?? DEFAULT_MAX_FILE_CHARS;
  const absPath = path.resolve(repoRoot, relPath);
  if (!fs.existsSync(absPath)) {
    return { path: relPath, exists: false, truncated: false, totalLines: 0, content: "", signatures: [], deps: [] };
  }
  const content = fs.readFileSync(absPath, "utf8");
  const lines = content.split(/\r?\n/);
  const signatures = extractSignatures(relPath, content);
  const directDeps = extractLocalImports(relPath, content, repoRoot).slice(0, 6);
  const depSummaries = directDeps.map((depRel) => {
    const depAbs = path.resolve(repoRoot, depRel);
    const depText = fs.readFileSync(depAbs, "utf8");
    return { path: depRel, signatures: extractSignatures(depRel, depText).slice(0, 12) };
  });

  if (lines.length <= maxLines && content.length <= maxChars) {
    return {
      path: relPath,
      exists: true,
      truncated: false,
      totalLines: lines.length,
      content,
      signatures,
      deps: depSummaries,
    };
  }

  const head = lines.slice(0, 40).map((l, idx) => `${idx + 1}: ${l}`).join("\n");
  const tail = lines.slice(-15).map((l, idx) => `${lines.length - 14 + idx}: ${l}`).join("\n");
  const summary = [
    `[TRUNCATED: 共 ${lines.length} 行 / ${content.length} 字符，已提取导出签名与首尾片段]`,
    "--- Signatures ---",
    ...(signatures.length ? signatures : ["(未检测到显式导出签名)"]),
    "--- Head (L1-L40) ---",
    head,
    `--- Tail (L${lines.length - 14}-L${lines.length}) ---`,
    tail,
  ].join("\n");

  return {
    path: relPath,
    exists: true,
    truncated: true,
    totalLines: lines.length,
    content: summary,
    signatures,
    deps: depSummaries,
  };
}

export function summarizeLocalArtifact(repoRoot, relPath, maxSummaryLines = 25) {
  const absPath = path.resolve(repoRoot, relPath);
  if (!fs.existsSync(absPath)) {
    return { path: relPath, absPath, exists: false, summary: "" };
  }
  const text = fs.readFileSync(absPath, "utf8");
  const lines = text.split(/\r?\n/);
  const picked = [];
  for (let i = 0; i < lines.length && picked.length < maxSummaryLines; i += 1) {
    const trimmed = lines[i].trim();
    if (!trimmed) continue;
    if (/^#{1,3}\s+/.test(trimmed) || /^[-*]\s+/.test(trimmed) || /通过|失败|待|结论|PASS|FAIL/.test(trimmed)) {
      picked.push(`L${i + 1}: ${trimmed}`);
    }
  }
  return {
    path: relPath,
    absPath,
    exists: true,
    totalLines: lines.length,
    summary: picked.join("\n"),
  };
}

export function buildContextPack(task, options = {}) {
  const t0 = performance.now();
  const repoRoot = path.resolve(options.repoRoot || process.cwd());
  const openapiPath = path.join(repoRoot, "docs", "openapi.yaml");
  const dbPath = path.join(repoRoot, "docs", "DATABASE.md");

  const slices = task.docsSlices || {};
  const openapiText = fs.existsSync(openapiPath) ? fs.readFileSync(openapiPath, "utf8") : "";
  const dbText = fs.existsSync(dbPath) ? fs.readFileSync(dbPath, "utf8") : "";

  const apiSlice = sliceOpenApi(openapiText, slices.openapiPaths || []);
  const dbSlice = sliceDatabaseMd(dbText, slices.tables || []);
  const fileSnippets = (slices.files || []).map((f) => readSourceSnippet(repoRoot, f, options));
  const artifacts = (slices.localArtifacts || []).map((a) => summarizeLocalArtifact(repoRoot, a));

  const pack = {
    task: {
      id: task.id,
      title: task.title,
      status: task.status,
      ownerRole: task.ownerRole,
      dependsOn: task.dependsOn || [],
      acceptanceIds: task.acceptanceIds || [],
      allowedPaths: task.allowedPaths || [],
      verifyCmd: task.verifyCmd,
      notes: slices.notes || "",
    },
    openapi: {
      requestedPaths: apiSlice.requestedPaths,
      matchedPaths: apiSlice.matchedPaths,
      missingPaths: apiSlice.missingPaths,
      componentCount: apiSlice.componentKeys.length,
      componentKeys: apiSlice.componentKeys,
      missingRefs: apiSlice.missingRefs,
      yaml: apiSlice.yaml,
    },
    database: {
      requestedTables: dbSlice.requestedTables,
      matchedTables: dbSlice.matchedTables,
      missingTables: dbSlice.missingTables,
      markdown: dbSlice.markdown,
    },
    files: fileSnippets,
    localArtifacts: artifacts,
    metrics: {
      baselineDocsBytes: apiSlice.baselineBytes + dbSlice.baselineBytes,
      baselineDocsLines: apiSlice.baselineLines + dbSlice.baselineLines,
      openapiBytes: apiSlice.baselineBytes,
      openapiLines: apiSlice.baselineLines,
      databaseBytes: dbSlice.baselineBytes,
      databaseLines: dbSlice.baselineLines,
      durationMs: 0,
    },
  };

  const md = formatContextPackMarkdown(pack);
  const outputBytes = Buffer.byteLength(md, "utf8");
  const outputLines = md.split(/\r?\n/).length;
  const baseline = pack.metrics.baselineDocsBytes || 1;
  pack.metrics.outputBytes = outputBytes;
  pack.metrics.outputLines = outputLines;
  pack.metrics.compressionRatio = Number((outputBytes / baseline).toFixed(4));
  pack.metrics.bytesSavedPct = Number(((1 - outputBytes / baseline) * 100).toFixed(2));
  pack.metrics.durationMs = Number((performance.now() - t0).toFixed(2));

  return { pack, markdown: formatContextPackMarkdown(pack) };
}

export function formatContextPackMarkdown(pack) {
  const { task, openapi, database, files, localArtifacts, metrics } = pack;
  const lines = [];
  lines.push(`# Context Pack · ${task.id} ${task.title}`);
  lines.push("");
  lines.push("## 1. 任务与硬约束");
  lines.push("");
  lines.push(`- 角色：\`${task.ownerRole}\` | 状态：\`${task.status}\` | 依赖：${task.dependsOn.join(", ") || "无"}`);
  if (task.acceptanceIds.length) {
    lines.push(`- 验收编号：${task.acceptanceIds.join(", ")}`);
  }
  lines.push(`- 允许修改路径（\`allowedPaths\`）：${task.allowedPaths.map((p) => `\`${p}\``).join(", ")}`);
  lines.push(`- 必过验证命令（\`verifyCmd\`）：\`${task.verifyCmd}\``);
  if (task.notes) {
    lines.push(`- 说明：${task.notes}`);
  }
  lines.push("");

  lines.push("## 2. OpenAPI 契约精准切片");
  lines.push("");
  if ((openapi.requestedPaths || []).length === 0) {
    lines.push("- 本任务无 OpenAPI 切片配置。");
  } else {
    if (openapi.matchedPaths.length > 0) {
      lines.push(
        `- 匹配路径（${openapi.matchedPaths.length}）：${openapi.matchedPaths.map((p) => `\`${p}\``).join(", ")}`,
      );
      lines.push(`- 递归可达 \`$ref\` 组件（${openapi.componentCount}）：${openapi.componentKeys.slice(0, 20).map((k) => `\`${k}\``).join(", ")}${openapi.componentKeys.length > 20 ? " ..." : ""}`);
    } else {
      lines.push("- 未命中任何 OpenAPI 路径。");
    }
    if ((openapi.missingPaths || []).length > 0) {
      lines.push(`- 未命中路径警告（missingPaths）：${openapi.missingPaths.map((p) => `\`${p}\``).join(", ")}`);
    }
    if (openapi.missingRefs.length) {
      lines.push(`- 缺失引用警告：${openapi.missingRefs.join(", ")}`);
    }
    if (openapi.yaml) {
      lines.push("");
      lines.push("```yaml");
      lines.push(openapi.yaml);
      lines.push("```");
    }
  }
  lines.push("");

  lines.push("## 3. DATABASE.md 表结构精准切片");
  lines.push("");
  if ((database.requestedTables || []).length === 0) {
    lines.push("- 本任务无数据库表切片配置。");
  } else {
    if (database.matchedTables.length > 0) {
      lines.push(
        `- 匹配表（${database.matchedTables.length}）：${database.matchedTables.map((t) => `\`${t.tableName}\` (L${t.startLine}-L${t.endLine})`).join(", ")}`,
      );
    } else {
      lines.push("- 未命中任何数据库表。");
    }
    if ((database.missingTables || []).length > 0) {
      lines.push(`- 未命中表警告（missingTables）：${database.missingTables.map((t) => `\`${t}\``).join(", ")}`);
    }
    if (database.markdown) {
      lines.push("");
      lines.push(database.markdown);
    }
  }
  lines.push("");

  lines.push("## 4. 目标源码与直接依赖摘要");
  lines.push("");
  if (files.length === 0) {
    lines.push("- 未配置目标源码文件。");
  } else {
    for (const f of files) {
      lines.push(`### \`${f.path}\`${f.exists ? `（${f.totalLines} 行${f.truncated ? "，已截断摘要" : ""}）` : "（尚不存在）"}`);
      if (f.exists && f.content) {
        lines.push("```text");
        lines.push(f.content);
        lines.push("```");
      }
      if (f.deps?.length) {
        lines.push("直接依赖导出签名：");
        for (const d of f.deps) {
          lines.push(`- \`${d.path}\`: ${d.signatures.slice(0, 5).join(" | ") || "(无显式导出)"}`);
        }
      }
      lines.push("");
    }
  }

  if (localArtifacts.length > 0) {
    lines.push("## 5. 本地未入库参考产物");
    lines.push("");
    for (const a of localArtifacts) {
      lines.push(`- \`${a.path}\` → 绝对路径：\`${a.absPath}\`${a.exists ? `（共 ${a.totalLines} 行）` : "（不存在）"}`);
      if (a.exists && a.summary) {
        lines.push("```text");
        lines.push(a.summary);
        lines.push("```");
      }
    }
    lines.push("");
  }

  lines.push("## 6. 压缩比指标");
  lines.push("");
  lines.push(
    `- 全量 \`docs/openapi.yaml\` + \`docs/DATABASE.md\` 基线：${metrics.baselineDocsBytes} bytes / ${metrics.baselineDocsLines} 行`,
  );
  if (metrics.outputBytes !== undefined) {
    lines.push(
      `- 当前 Context Pack 输出：${metrics.outputBytes} bytes / ${metrics.outputLines} 行（体积占比 ${(metrics.compressionRatio * 100).toFixed(2)}%，节省 ${metrics.bytesSavedPct}%）`,
    );
  }
  lines.push("");
  return lines.join("\n");
}

function parseArgs(argv) {
  const args = {
    taskId: null,
    tasksDir: "tasks",
    root: process.cwd(),
    format: "md",
    out: null,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const a = argv[i];
    if (a === "--task" && argv[i + 1]) args.taskId = argv[++i];
    else if (a === "--tasks-dir" && argv[i + 1]) args.tasksDir = argv[++i];
    else if (a === "--root" && argv[i + 1]) args.root = argv[++i];
    else if (a === "--format" && argv[i + 1]) args.format = argv[++i];
    else if (a === "--out" && argv[i + 1]) args.out = argv[++i];
    else if (a === "-h" || a === "--help") args.help = true;
  }
  return args;
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help || !args.taskId) {
    console.log(
      "Usage: node scripts/context-pack/build.mjs --task <taskId> [--tasks-dir tasks] [--root .] [--format md|json] [--out <file>]",
    );
    process.exit(args.help ? 0 : 1);
  }

  const task = findTaskById(path.resolve(args.root, args.tasksDir), args.taskId);
  const { pack, markdown } = buildContextPack(task, { repoRoot: args.root });
  const output = args.format === "json" ? JSON.stringify(pack, null, 2) : markdown;

  if (args.out) {
    const outPath = path.resolve(args.root, args.out);
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, output, "utf8");
    console.log(
      `[context-pack] OK (${pack.metrics.durationMs}ms): ${task.id} -> ${outPath} (${pack.metrics.outputBytes} bytes vs ${pack.metrics.baselineDocsBytes} baseline, saved ${pack.metrics.bytesSavedPct}%)`,
    );
  } else {
    process.stdout.write(output);
  }
}

const isEntry =
  process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntry) {
  main();
}
