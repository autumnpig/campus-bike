#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";
import { findTaskById, matchesAnyGlob, normalizeRelPath } from "../dag/task-loader.mjs";

const ALL_CHECKS = [
  "allowed-paths",
  "sql-injection",
  "openapi-coverage",
  "markdown-quality",
  "secrets-scan",
  "offline-check",
  "arch-check",
];

const MERMAID_TYPES = new Set([
  "flowchart",
  "graph",
  "sequenceDiagram",
  "stateDiagram-v2",
  "stateDiagram",
  "classDiagram",
  "erDiagram",
  "xychart-beta",
  "gantt",
  "pie",
  "journey",
  "mindmap",
  "timeline",
  "gitGraph",
]);

function walkFiles(dirPath, predicate = () => true, out = []) {
  if (!fs.existsSync(dirPath)) return out;
  for (const entry of fs.readdirSync(dirPath, { withFileTypes: true })) {
    if (entry.name === "node_modules" || entry.name === "target" || entry.name === ".git" || entry.name === ".work" || entry.name === "dist") {
      continue;
    }
    const full = path.join(dirPath, entry.name);
    if (entry.isDirectory()) {
      walkFiles(full, predicate, out);
    } else if (entry.isFile() && predicate(full)) {
      out.push(full);
    }
  }
  return out;
}

export function getChangedFiles(repoRoot, baseRef = null) {
  const files = new Set();
  const diffCmds = [
    ["diff", "-z", "--name-status"],
    ["diff", "-z", "--name-status", "--cached"],
  ];
  if (baseRef) {
    diffCmds.push(["diff", "-z", "--name-status", `${baseRef}...HEAD`]);
  }
  for (const args of diffCmds) {
    const res = spawnSync("git", args, { cwd: repoRoot, encoding: "utf8", maxBuffer: 20 * 1024 * 1024 });
    if (res.status !== 0) {
      throw new Error(
        `git ${args.join(" ")} 失败 (exit=${res.status}): ${(res.stderr || res.stdout || "").trim()}`,
      );
    }
    if (!res.stdout) continue;
    const tokens = res.stdout.split("\0").filter(Boolean);
    for (let i = 0; i < tokens.length; i += 1) {
      const status = tokens[i];
      if (/^[RC]\d*/.test(status)) {
        const oldPath = tokens[i + 1];
        const newPath = tokens[i + 2];
        if (oldPath) files.add(normalizeRelPath(oldPath));
        if (newPath) files.add(normalizeRelPath(newPath));
        i += 2;
      } else {
        const filePath = tokens[i + 1];
        if (filePath) files.add(normalizeRelPath(filePath));
        i += 1;
      }
    }
  }

  const untracked = spawnSync("git", ["ls-files", "-z", "--others", "--exclude-standard"], {
    cwd: repoRoot,
    encoding: "utf8",
    maxBuffer: 20 * 1024 * 1024,
  });
  if (untracked.status !== 0) {
    throw new Error(
      `git ls-files 失败 (exit=${untracked.status}): ${(untracked.stderr || untracked.stdout || "").trim()}`,
    );
  }
  if (untracked.stdout) {
    for (const p of untracked.stdout.split("\0").filter(Boolean)) {
      files.add(normalizeRelPath(p));
    }
  }
  return [...files].sort();
}

function getGitDiffText(repoRoot, baseRef = null) {
  const chunks = [];
  const cmds = [["diff"], ["diff", "--cached"]];
  if (baseRef) cmds.push(["diff", `${baseRef}...HEAD`]);
  for (const args of cmds) {
    const res = spawnSync("git", args, { cwd: repoRoot, encoding: "utf8", maxBuffer: 10 * 1024 * 1024 });
    if (res.status !== 0) {
      throw new Error(
        `git ${args.join(" ")} 失败 (exit=${res.status}): ${(res.stderr || res.stdout || "").trim()}`,
      );
    }
    if (res.stdout) chunks.push(res.stdout);
  }
  return chunks.join("\n");
}

function runTimed(name, fn) {
  const t0 = performance.now();
  try {
    const res = fn();
    return {
      name,
      ok: res.ok,
      durationMs: Number((performance.now() - t0).toFixed(2)),
      issues: res.issues || [],
      stats: res.stats || {},
    };
  } catch (err) {
    return {
      name,
      ok: false,
      durationMs: Number((performance.now() - t0).toFixed(2)),
      issues: [{ severity: "error", message: `检查异常: ${err.message}` }],
      stats: {},
    };
  }
}

/** 1. allowedPaths whitelist check */
export function checkAllowedPaths(repoRoot, allowedGlobs, options = {}) {
  const changed = options.changedFiles ?? getChangedFiles(repoRoot, options.baseRef);
  if (!allowedGlobs || allowedGlobs.length === 0) {
    return { ok: true, issues: [], stats: { changedCount: changed.length, skipped: true } };
  }
  const issues = [];
  for (const file of changed) {
    if (!matchesAnyGlob(file, allowedGlobs)) {
      issues.push({
        severity: "error",
        file,
        message: `越界修改: "${file}" 不在 allowedPaths [${allowedGlobs.join(", ")}] 内`,
      });
    }
  }
  return {
    ok: issues.length === 0,
    issues,
    stats: { changedCount: changed.length, allowedGlobs },
  };
}

/** 2. MyBatis SQL injection redline scan (${...}) */
export function checkSqlInjection(repoRoot, options = {}) {
  const files = options.files
    ? options.files.map((f) => path.resolve(repoRoot, f))
    : walkFiles(path.join(repoRoot, "backend"), (f) => {
        if (!/\.(xml|java)$/.test(f)) return false;
        if (f.includes("/src/test/")) return false;
        const base = path.basename(f);
        if (base === "pom.xml" || /^logback.*\.xml$/i.test(base) || /^checkstyle.*\.xml$/i.test(base)) {
          return false;
        }
        return true;
      });

  const issues = [];
  for (const abs of files) {
    if (!fs.existsSync(abs)) continue;
    const rel = normalizeRelPath(path.relative(repoRoot, abs));
    const text = fs.readFileSync(abs, "utf8");
    const lines = text.split(/\r?\n/);
    let inTextBlock = false;
    let textBlockHasSql = false;
    let inXmlSql = false;
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i];
      const trimmed = line.trim();
      if (abs.endsWith(".xml")) {
        if (/<(?:select|insert|update|delete|sql)\b/i.test(line)) inXmlSql = true;
      }
      if (abs.endsWith(".java")) {
        const tripleCount = (line.match(/"""/g) || []).length;
        if (tripleCount % 2 === 1) {
          inTextBlock = !inTextBlock;
          textBlockHasSql = inTextBlock && /\b(SELECT|INSERT|UPDATE|DELETE|WHERE|ORDER BY|GROUP BY)\b/i.test(line);
        } else if (inTextBlock && /\b(SELECT|INSERT|UPDATE|DELETE|WHERE|ORDER BY|GROUP BY)\b/i.test(line)) {
          textBlockHasSql = true;
        }
      }
      // Skip comments
      if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("<!--")) {
        if (abs.endsWith(".xml") && /<\/(?:select|insert|update|delete|sql)>/i.test(line)) inXmlSql = false;
        continue;
      }
      if (/\$\{[^}]+\}/.test(line) && !/@Value\s*\(\s*["']\$\{/.test(line)) {
        if (abs.endsWith(".java")) {
          const inPersistence =
            rel.includes("/persistence/") ||
            /@(Select|Insert|Update|Delete|SelectProvider|UpdateProvider)/.test(line) ||
            textBlockHasSql ||
            /\b(SELECT|INSERT|UPDATE|DELETE|WHERE|ORDER BY|GROUP BY)\b/i.test(line);
          if (inPersistence) {
            issues.push({
              severity: "error",
              file: rel,
              line: i + 1,
              message: `检测到潜在 MyBatis/SQL 字符串插值 \${...}: ${trimmed.slice(0, 120)}`,
            });
          }
        } else if (inXmlSql || /\b(SELECT|INSERT|UPDATE|DELETE|WHERE|ORDER BY|GROUP BY)\b/i.test(line) || !abs.endsWith(".xml")) {
          issues.push({
            severity: "error",
            file: rel,
            line: i + 1,
            message: `检测到潜在 MyBatis/SQL 字符串插值 \${...}: ${trimmed.slice(0, 120)}`,
          });
        }
      }
      if (abs.endsWith(".xml") && /<\/(?:select|insert|update|delete|sql)>/i.test(line)) {
        inXmlSql = false;
      }
    }
  }
  return { ok: issues.length === 0, issues, stats: { scannedFiles: files.length } };
}

function normalizeApiPath(p) {
  let clean = String(p || "").trim();
  if (!clean.startsWith("/")) clean = `/${clean}`;
  clean = clean.replace(/\/+/g, "/");
  if (clean.length > 1 && clean.endsWith("/")) clean = clean.slice(0, -1);
  return clean.replace(/\{[^}]+\}/g, "{}");
}

function extractQuotedStrings(argText) {
  const out = [];
  const re = /"([^"]*)"/g;
  let m;
  while ((m = re.exec(argText)) !== null) {
    out.push(m[1]);
  }
  return out;
}

/** 3. OpenAPI path coverage against backend *Controller.java */
export function checkOpenApiCoverage(repoRoot, options = {}) {
  const openapiFile = path.join(repoRoot, "docs", "openapi.yaml");
  if (!fs.existsSync(openapiFile)) {
    return { ok: true, issues: [], stats: { skipped: true } };
  }
  const yaml = fs.readFileSync(openapiFile, "utf8");
  const specPaths = new Map(); // normalized -> raw
  let inPaths = false;
  for (const line of yaml.split(/\r?\n/)) {
    if (/^paths:\s*$/.test(line)) {
      inPaths = true;
      continue;
    }
    if (inPaths && /^[a-zA-Z0-9_-]+:/.test(line)) {
      break;
    }
    if (inPaths) {
      const m = line.match(/^  (\/api\/v1[^:]*):\s*$/);
      if (m) {
        const raw = m[1].trim();
        specPaths.set(normalizeApiPath(raw), raw);
      }
    }
  }

  const controllerFiles = options.controllerFiles
    ? options.controllerFiles.map((f) => path.resolve(repoRoot, f))
    : walkFiles(path.join(repoRoot, "backend"), (f) => f.endsWith("Controller.java"));

  const implPaths = new Map(); // normalized -> { raw, file }
  for (const abs of controllerFiles) {
    if (!fs.existsSync(abs)) continue;
    const rel = normalizeRelPath(path.relative(repoRoot, abs));
    const src = fs.readFileSync(abs, "utf8");
    const classIdx = src.search(/\bpublic\s+class\b|\bclass\s+[A-Z]/);
    const header = classIdx > 0 ? src.slice(0, classIdx) : "";
    const body = classIdx > 0 ? src.slice(classIdx) : src;

    let classBases = [""];
    const classReqMatch = header.match(/@RequestMapping\s*\(([\s\S]*?)\)/);
    if (classReqMatch) {
      const vals = extractQuotedStrings(classReqMatch[1]);
      if (vals.length > 0) classBases = vals;
    }

    const methodRe = /@(GetMapping|PostMapping|PutMapping|DeleteMapping|PatchMapping|RequestMapping)(?:\s*\(([^)]*)\))?/g;
    let m;
    while ((m = methodRe.exec(body)) !== null) {
      const arg = m[2] || "";
      const subPaths = arg ? extractQuotedStrings(arg) : [""];
      const effectiveSubs = subPaths.length > 0 ? subPaths : [""];
      for (const base of classBases) {
        for (const sub of effectiveSubs) {
          const joined = `${base}${sub.startsWith("/") || !sub ? sub : `/${sub}`}`;
          if (!joined.startsWith("/api/v1")) continue;
          const norm = normalizeApiPath(joined);
          if (!implPaths.has(norm)) implPaths.set(norm, { raw: joined, file: rel });
        }
      }
    }
  }

  const issues = [];
  for (const [norm, raw] of specPaths.entries()) {
    if (!implPaths.has(norm)) {
      issues.push({
        severity: "error",
        message: `OpenAPI 路径未在后端 Controller 中找到映射: ${raw}`,
      });
    }
  }
  const extraPaths = [];
  for (const [norm, info] of implPaths.entries()) {
    if (!specPaths.has(norm)) {
      extraPaths.push({ path: info.raw, file: info.file });
      issues.push({
        severity: "warning",
        file: info.file,
        message: `后端 Controller 映射未在 docs/openapi.yaml 登记: ${info.raw}`,
      });
    }
  }

  const errorCount = issues.filter((i) => i.severity === "error").length;
  return {
    ok: errorCount === 0,
    issues,
    stats: {
      specPaths: specPaths.size,
      implementedPaths: implPaths.size,
      missingCount: errorCount,
      extraCount: extraPaths.length,
    },
  };
}

function slugifyHeading(text) {
  return text
    .trim()
    .toLowerCase()
    .replace(/[`*_~]/g, "")
    .replace(/[^\p{L}\p{N}\s-]/gu, "")
    .replace(/\s+/g, "-");
}

function countTableColumns(line) {
  const trimmed = line.trim().replace(/^\|/, "").replace(/\|$/, "");
  return trimmed.split(/(?<!\\)\|/).length;
}

/** 4. Markdown quality: relative links, table columns, Mermaid fenced block types */
export function checkMarkdownQuality(repoRoot, options = {}) {
  let mdFiles;
  if (options.files) {
    mdFiles = options.files.map((f) => path.resolve(repoRoot, f));
  } else if (options.allMd) {
    mdFiles = walkFiles(repoRoot, (f) => f.endsWith(".md"));
  } else {
    const changed = options.changedFiles ?? getChangedFiles(repoRoot, options.baseRef);
    mdFiles = changed.filter((f) => f.endsWith(".md")).map((f) => path.resolve(repoRoot, f));
  }

  const issues = [];
  for (const abs of mdFiles) {
    if (!fs.existsSync(abs)) continue;
    const rel = normalizeRelPath(path.relative(repoRoot, abs));
    const lines = fs.readFileSync(abs, "utf8").split(/\r?\n/);

    let inFence = false;
    let fenceLang = "";
    let mermaidStartLine = -1;
    let mermaidLines = [];
    let tableExpectedCols = null;

    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i];
      const trimmed = line.trim();

      const fenceMatch = trimmed.match(/^(`{3,})\s*([a-zA-Z0-9_-]*)/);
      if (fenceMatch) {
        if (!inFence) {
          inFence = true;
          fenceLang = fenceMatch[2] || "";
          tableExpectedCols = null;
          if (fenceLang === "mermaid") {
            mermaidStartLine = i + 1;
            mermaidLines = [];
          }
        } else {
          if (fenceLang === "mermaid") {
            const firstNonEmpty = mermaidLines.find((l) => l.trim() && !l.trim().startsWith("%%"));
            if (!firstNonEmpty) {
              issues.push({
                severity: "error",
                file: rel,
                line: mermaidStartLine,
                message: "Mermaid 代码块为空",
              });
            } else {
              const typeWord = firstNonEmpty.trim().split(/\s+/)[0];
              if (!MERMAID_TYPES.has(typeWord)) {
                issues.push({
                  severity: "error",
                  file: rel,
                  line: mermaidStartLine,
                  message: `不支持的 Mermaid 图类型 "${typeWord}"`,
                });
              }
            }
          }
          inFence = false;
          fenceLang = "";
        }
        continue;
      }

      if (inFence) {
        if (fenceLang === "mermaid") mermaidLines.push(line);
        continue;
      }

      // Check relative Markdown links [text](target)
      const linkRe = /(?<!!)\[[^\]]+\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g;
      let lm;
      while ((lm = linkRe.exec(line)) !== null) {
        const target = lm[1];
        if (
          target.startsWith("http://") ||
          target.startsWith("https://") ||
          target.startsWith("mailto:") ||
          target.startsWith("file://") ||
          target.startsWith("#")
        ) {
          continue;
        }
        const [relPart, anchorPart] = target.split("#");
        if (!relPart) continue;
        const resolved = path.resolve(path.dirname(abs), relPart);
        if (!fs.existsSync(resolved)) {
          issues.push({
            severity: "error",
            file: rel,
            line: i + 1,
            message: `相对链接目标不存在: "${target}"`,
          });
        } else if (anchorPart && resolved.endsWith(".md")) {
          const targetContent = fs.readFileSync(resolved, "utf8");
          const anchors = new Set();
          for (const hLine of targetContent.split(/\r?\n/)) {
            const hm = hLine.match(/^#{1,6}\s+(.+)$/);
            if (hm) anchors.add(slugifyHeading(hm[1]));
          }
          const wantedSlug = decodeURIComponent(anchorPart).toLowerCase();
          if (wantedSlug && !anchors.has(wantedSlug)) {
            issues.push({
              severity: "warning",
              file: rel,
              line: i + 1,
              message: `内部锚点可能无效: "${target}"`,
            });
          }
        }
      }

      // Check Markdown table column consistency
      if (/^\|.*\|$/.test(trimmed)) {
        const cols = countTableColumns(trimmed);
        if (tableExpectedCols === null) {
          tableExpectedCols = cols;
        } else if (cols !== tableExpectedCols) {
          issues.push({
            severity: "error",
            file: rel,
            line: i + 1,
            message: `Markdown 表格列数不一致: 期望 ${tableExpectedCols} 列，实际 ${cols} 列`,
          });
        }
      } else {
        tableExpectedCols = null;
      }
    }
  }

  const errorCount = issues.filter((i) => i.severity === "error").length;
  return { ok: errorCount === 0, issues, stats: { checkedFiles: mdFiles.length } };
}

/** 5. Credentials / secrets leak scan */
const SECRET_PATTERNS = [
  { name: "private_key", re: /-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/ },
  { name: "github_token", re: /\bgh[pousr]_[A-Za-z0-9]{30,}\b/ },
  { name: "openai_key", re: /\bsk-[A-Za-z0-9]{20,}\b/ },
  { name: "aws_key", re: /\bAKIA[0-9A-Z]{16}\b/ },
  {
    name: "hardcoded_admin_password",
    re: /CAMPUS_ADMIN_PASSWORD\s*[:=]\s*["']?(?!\$\{|\s*$|changeme|replace|your_|<)[^"'\s#]{4,}/i,
  },
];

export function checkSecrets(repoRoot, options = {}) {
  const issues = [];
  const textsToScan = [];

  if (options.files) {
    for (const f of options.files) {
      const abs = path.resolve(repoRoot, f);
      if (fs.existsSync(abs) && fs.statSync(abs).isFile()) {
        textsToScan.push({
          label: normalizeRelPath(path.relative(repoRoot, abs)),
          content: fs.readFileSync(abs, "utf8"),
        });
      }
    }
  } else {
    const diffText = options.diffText ?? getGitDiffText(repoRoot, options.baseRef);
    if (diffText) {
      let currentFile = "<git-diff>";
      const addedByFile = new Map();
      for (const line of diffText.split(/\r?\n/)) {
        if (line.startsWith("+++ b/")) {
          currentFile = normalizeRelPath(line.slice(6).trim());
          continue;
        }
        if (line.startsWith("+++ /dev/null")) {
          currentFile = "/dev/null";
          continue;
        }
        if (
          currentFile === "scripts/verify/verify-fast.mjs" ||
          currentFile === "scripts/verify/verify-fast.test.mjs" ||
          currentFile === "/dev/null" ||
          currentFile.endsWith(".example")
        ) {
          continue;
        }
        if (line.startsWith("+") && !line.startsWith("+++")) {
          if (!addedByFile.has(currentFile)) addedByFile.set(currentFile, []);
          addedByFile.get(currentFile).push(line.slice(1));
        }
      }
      for (const [label, linesArr] of addedByFile.entries()) {
        if (linesArr.length > 0) {
          textsToScan.push({ label, content: linesArr.join("\n") });
        }
      }
    }
    const untracked = (options.changedFiles ?? getChangedFiles(repoRoot, options.baseRef)).filter(
      (f) => !f.endsWith(".example"),
    );
    for (const rel of untracked) {
      const abs = path.resolve(repoRoot, rel);
      if (fs.existsSync(abs) && fs.statSync(abs).isFile() && /\.(mjs|js|ts|vue|java|xml|yml|yaml|json|md|properties|sh|env)$/.test(rel)) {
        // Avoid self-matching regex definitions in verify-fast.mjs / verify-fast.test.mjs
        if (rel === "scripts/verify/verify-fast.mjs" || rel === "scripts/verify/verify-fast.test.mjs") continue;
        textsToScan.push({ label: rel, content: fs.readFileSync(abs, "utf8") });
      }
    }
  }

  for (const item of textsToScan) {
    const lines = item.content.split(/\r?\n/);
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i];
      for (const pat of SECRET_PATTERNS) {
        if (pat.re.test(line)) {
          issues.push({
            severity: "error",
            file: item.label,
            line: i + 1,
            message: `疑似凭据/敏感信息泄露 (${pat.name})`,
          });
        }
      }
    }
  }

  return { ok: issues.length === 0, issues, stats: { scannedSources: textsToScan.length } };
}

/** 6. Offline / no external HTTP(S) request check for web/src and web/index.html */
export function checkOfflineWeb(repoRoot, options = {}) {
  const files = options.files
    ? options.files.map((f) => path.resolve(repoRoot, f))
    : [
        path.join(repoRoot, "web", "index.html"),
        ...walkFiles(path.join(repoRoot, "web", "src"), (f) => {
          if (f.includes(".test.") || f.includes(".spec.")) return false;
          return /\.(ts|tsx|js|jsx|vue|css|html)$/.test(f);
        }),
      ];

  const issues = [];
  const urlRe = /https?:\/\/[^\s"'`)>]+/gi;
  for (const abs of files) {
    if (!fs.existsSync(abs)) continue;
    const rel = normalizeRelPath(path.relative(repoRoot, abs));
    const lines = fs.readFileSync(abs, "utf8").split(/\r?\n/);
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i];
      urlRe.lastIndex = 0;
      let m;
      while ((m = urlRe.exec(line)) !== null) {
        const url = m[0];
        // Allow localhost / 127.0.0.1 and SVG XML namespace URIs
        if (/^https?:\/\/(127\.0\.0\.1|localhost)(:\d+|\/|$)/i.test(url)) continue;
        if (/^http:\/\/www\.w3\.org\/(2000\/svg|1999\/xlink)/i.test(url)) continue;
        issues.push({
          severity: "error",
          file: rel,
          line: i + 1,
          message: `检测到违规外部网络 URL（演示必须支持断网）: ${url}`,
        });
      }
    }
  }

  return { ok: issues.length === 0, issues, stats: { scannedFiles: files.length } };
}

/** 7. Real architecture layering check (default-on) */
export function checkArchSlot(repoRoot, options = {}) {
  const issues = [];
  const controllerFiles = options.controllerFiles
    ? options.controllerFiles.map((f) => path.resolve(repoRoot, f))
    : walkFiles(path.join(repoRoot, "backend", "app", "src", "main", "java"), (f) => {
        if (!f.endsWith(".java")) return false;
        if (f.endsWith("Controller.java")) return true;
        const src = fs.readFileSync(f, "utf8");
        return /@(RestController|Controller)\b/.test(src);
      });

  for (const abs of controllerFiles) {
    if (!fs.existsSync(abs)) continue;
    const rel = normalizeRelPath(path.relative(repoRoot, abs));
    if (rel.includes("/persistence/")) continue;
    const lines = fs.readFileSync(abs, "utf8").split(/\r?\n/);
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i];
      const trimmed = line.trim();
      if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue;
      if (/\bcn\.campusbike\.[a-zA-Z0-9_]+\.persistence\./.test(line)) {
        issues.push({
          severity: "error",
          file: rel,
          line: i + 1,
          message: `架构违规: Controller 禁止直接依赖 persistence 层 (${trimmed.slice(0, 100)})`,
        });
      } else if (/^\s*import\s+.*\b(Mapper|Entity)\s*;/.test(line)) {
        issues.push({
          severity: "error",
          file: rel,
          line: i + 1,
          message: `架构违规: Controller 禁止直接导入 Mapper/Entity (${trimmed.slice(0, 100)})`,
        });
      } else if (/^\s*(?:private|protected|public)\s+(?:final\s+)?[A-Za-z0-9_<>]*(?:Mapper|Entity)\b/.test(line)) {
        issues.push({
          severity: "error",
          file: rel,
          line: i + 1,
          message: `架构违规: Controller 禁止持有或暴露 Mapper/Entity 类型 (${trimmed.slice(0, 100)})`,
        });
      }
    }
  }

  const plannerFiles = options.plannerFiles
    ? options.plannerFiles.map((f) => path.resolve(repoRoot, f))
    : walkFiles(path.join(repoRoot, "backend", "planner", "src", "main", "java"), (f) =>
        f.endsWith(".java"),
      );

  const plannerForbidden = [
    { name: "spring", re: /\borg\.springframework\b/ },
    { name: "java.sql", re: /\bjava\.sql\b/ },
    { name: "java.net", re: /\bjava\.net(?:\.http)?\./ },
    { name: "mybatis", re: /\borg\.apache\.ibatis\b/ },
    { name: "system_clock", re: /\b(?:System\.currentTimeMillis|Instant\.now|LocalDateTime\.now)\s*\(/ },
  ];

  for (const abs of plannerFiles) {
    if (!fs.existsSync(abs)) continue;
    const rel = normalizeRelPath(path.relative(repoRoot, abs));
    const lines = fs.readFileSync(abs, "utf8").split(/\r?\n/);
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i];
      const trimmed = line.trim();
      if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue;
      for (const rule of plannerForbidden) {
        if (rule.re.test(line)) {
          issues.push({
            severity: "error",
            file: rel,
            line: i + 1,
            message: `planner 隔离违规 (${rule.name}): ${trimmed.slice(0, 100)}`,
          });
        }
      }
      const importMatch = line.match(/^\s*import\s+(?:static\s+)?(cn\.campusbike\.([a-zA-Z0-9_]+)\.[^;]+);/);
      if (importMatch && importMatch[2] !== "planner") {
        issues.push({
          severity: "error",
          file: rel,
          line: i + 1,
          message: `planner 隔离违规: 禁止依赖非 planner 包 (${importMatch[1]})`,
        });
      }
    }
  }

  const changed = options.changedFiles || [];
  const touchedGenerated = changed.filter(
    (f) =>
      f.startsWith("web/src/api/generated/") ||
      f.startsWith("backend/app/src/main/java/cn/campusbike/generated/"),
  );
  if (touchedGenerated.length > 0 && !options.skipGeneratedHint) {
    issues.push({
      severity: "warning",
      message: `检测到变更涉及生成目录 (${touchedGenerated.length} 个文件)，请确保已通过 node scripts/codegen/gen-api.mjs --check`,
    });
  }

  const errorCount = issues.filter((i) => i.severity === "error").length;
  return {
    ok: errorCount === 0,
    issues,
    stats: {
      controllerCount: controllerFiles.length,
      plannerFileCount: plannerFiles.length,
      touchedGeneratedCount: touchedGenerated.length,
    },
  };
}

export function runVerifyFast(options = {}) {
  const t0 = performance.now();
  const repoRoot = path.resolve(options.repoRoot || process.cwd());
  const baseRef = options.baseRef || null;
  const changedFiles = options.changedFiles ?? getChangedFiles(repoRoot, baseRef);

  let allowedGlobs = options.allowedGlobs || [];
  if (options.taskId) {
    const task = findTaskById(path.join(repoRoot, options.tasksDir || "tasks"), options.taskId);
    allowedGlobs = [...new Set([...allowedGlobs, ...task.allowedPaths])];
  }

  const requested = options.checks ? options.checks : [...ALL_CHECKS];
  if (options.withArch && !requested.includes("arch-check")) {
    requested.push("arch-check");
  }

  const registry = {
    "allowed-paths": () => checkAllowedPaths(repoRoot, allowedGlobs, { changedFiles, baseRef }),
    "sql-injection": () => checkSqlInjection(repoRoot),
    "openapi-coverage": () => checkOpenApiCoverage(repoRoot),
    "markdown-quality": () => checkMarkdownQuality(repoRoot, { changedFiles, baseRef, allMd: options.allMd }),
    "secrets-scan": () => checkSecrets(repoRoot, { changedFiles, baseRef }),
    "offline-check": () => checkOfflineWeb(repoRoot),
    "arch-check": () => checkArchSlot(repoRoot, { changedFiles }),
  };

  const results = [];
  for (const name of requested) {
    if (!registry[name]) {
      results.push({
        name,
        ok: false,
        durationMs: 0,
        issues: [{ severity: "error", message: `未知检查项: "${name}"` }],
        stats: {},
      });
      continue;
    }
    results.push(runTimed(name, registry[name]));
  }

  const totalMs = Number((performance.now() - t0).toFixed(2));
  const ok = results.every((r) => r.ok);
  return { ok, totalMs, changedFilesCount: changedFiles.length, results };
}

function parseArgs(argv) {
  const args = {
    taskId: null,
    tasksDir: "tasks",
    allowedGlobs: [],
    baseRef: null,
    checks: null,
    withArch: false,
    allMd: false,
    json: false,
    root: process.cwd(),
  };
  for (let i = 0; i < argv.length; i += 1) {
    const a = argv[i];
    if (a === "--task" && argv[i + 1]) args.taskId = argv[++i];
    else if (a === "--tasks-dir" && argv[i + 1]) args.tasksDir = argv[++i];
    else if (a === "--allowed" && argv[i + 1]) {
      args.allowedGlobs = argv[++i].split(",").map((s) => s.trim()).filter(Boolean);
    } else if (a === "--base" && argv[i + 1]) args.baseRef = argv[++i];
    else if (a === "--checks" && argv[i + 1]) {
      args.checks = argv[++i].split(",").map((s) => s.trim()).filter(Boolean);
    } else if (a === "--root" && argv[i + 1]) args.root = argv[++i];
    else if (a === "--with-arch") args.withArch = true;
    else if (a === "--all-md") args.allMd = true;
    else if (a === "--json") args.json = true;
    else if (a === "-h" || a === "--help") args.help = true;
  }
  return args;
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    console.log(
      "Usage: node scripts/verify/verify-fast.mjs [--task E01] [--allowed 'a/**,b/**'] [--base main] [--checks list] [--all-md] [--with-arch] [--json]",
    );
    return;
  }

  const report = runVerifyFast({
    repoRoot: args.root,
    taskId: args.taskId,
    tasksDir: args.tasksDir,
    allowedGlobs: args.allowedGlobs,
    baseRef: args.baseRef,
    checks: args.checks,
    withArch: args.withArch,
    allMd: args.allMd,
  });

  if (args.json) {
    console.log(JSON.stringify(report, null, 2));
  } else {
    console.log(`[verify-fast] ${report.ok ? "PASS" : "FAIL"} (${report.totalMs}ms, changed=${report.changedFilesCount})`);
    for (const r of report.results) {
      const icon = r.ok ? "PASS" : "FAIL";
      const warnCount = r.issues.filter((i) => i.severity === "warning").length;
      const errCount = r.issues.filter((i) => i.severity === "error").length;
      console.log(`  [${icon}] ${r.name} (${r.durationMs}ms) errors=${errCount} warnings=${warnCount}`);
      for (const issue of r.issues.slice(0, 10)) {
        const loc = issue.file ? `${issue.file}${issue.line ? `:${issue.line}` : ""}` : "";
        console.log(`    - [${issue.severity}] ${loc ? `${loc} ` : ""}${issue.message}`);
      }
      if (r.issues.length > 10) {
        console.log(`    ... 还有 ${r.issues.length - 10} 条`);
      }
    }
  }

  if (!report.ok) process.exit(1);
}

const isEntry =
  process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntry) {
  main();
}
