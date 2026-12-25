#!/usr/bin/env node
import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";
import { analyzeDag, loadTasks } from "./task-loader.mjs";

function parseArgs(argv) {
  const args = {
    tasksDir: "tasks",
    out: ".work/TASKS.generated.md",
    check: false,
    strictConflicts: false,
    json: false,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const a = argv[i];
    if (a === "--tasks-dir" && argv[i + 1]) {
      args.tasksDir = argv[++i];
    } else if (a === "--out" && argv[i + 1]) {
      args.out = argv[++i];
    } else if (a === "--check") {
      args.check = true;
    } else if (a === "--strict-conflicts") {
      args.strictConflicts = true;
    } else if (a === "--json") {
      args.json = true;
    } else if (a === "-h" || a === "--help") {
      args.help = true;
    }
  }
  return args;
}

export function renderTasksMarkdown(tasks, analysis) {
  const statusCount = { todo: 0, in_progress: 0, review: 0, done: 0, blocked: 0 };
  for (const t of tasks) {
    statusCount[t.status] = (statusCount[t.status] || 0) + 1;
  }

  const lines = [];
  lines.push("# 去中心化任务汇总视图（自动生成）");
  lines.push("");
  lines.push("> 由 `scripts/dag/render-tasks.mjs` 从 `tasks/*.json` 自动校验并渲染，不覆写历史 `TASKS.md`。");
  lines.push("");
  lines.push("## 汇总统计");
  lines.push("");
  lines.push(`- 总任务数：${tasks.length}`);
  lines.push(
    `- 状态分布：todo=${statusCount.todo}、in_progress=${statusCount.in_progress}、review=${statusCount.review}、done=${statusCount.done}、blocked=${statusCount.blocked}`,
  );
  lines.push(`- 拓扑层数：${analysis.layerGroups.length}`);
  lines.push(`- 同层 \`allowedPaths\` 静态冲突：${analysis.sameLayerConflicts.length}`);
  lines.push("");

  lines.push("## 拓扑分层与任务清单");
  lines.push("");
  lines.push("| 层级 | ID | 标题 | 状态 | 负责人角色 | 前置依赖 | 允许路径 | 验证命令 |");
  lines.push("|---|---|---|---|---|---|---|---|");
  for (let layer = 0; layer < analysis.layerGroups.length; layer += 1) {
    const group = analysis.layerGroups[layer] || [];
    for (const t of group) {
      const deps = t.dependsOn.length ? t.dependsOn.join(", ") : "-";
      const allowed = t.allowedPaths.map((p) => `\`${p}\``).join(", ");
      const verify = `\`${t.verifyCmd.replaceAll("|", "\\|")}\``;
      lines.push(
        `| L${layer} | ${t.id} | ${t.title} | ${t.status} | ${t.ownerRole} | ${deps} | ${allowed} | ${verify} |`,
      );
    }
  }
  lines.push("");

  lines.push("## 同层路径冲突静态检测");
  lines.push("");
  if (analysis.sameLayerConflicts.length === 0) {
    lines.push("- 未检测到同层 `allowedPaths` 冲突，同层任务可安全并行。");
  } else {
    for (const c of analysis.sameLayerConflicts) {
      const detail = c.pairs.map(([a, b]) => `\`${a}\` ↔ \`${b}\``).join(", ");
      lines.push(`- L${c.layer} 冲突：${c.taskA} 与 ${c.taskB}（${detail}）`);
    }
  }
  lines.push("");

  return lines.join("\n");
}

function main() {
  const t0 = performance.now();
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    console.log(
      "Usage: node scripts/dag/render-tasks.mjs [--tasks-dir tasks] [--out .work/TASKS.generated.md] [--check] [--strict-conflicts] [--json]",
    );
    return;
  }

  const { tasks, errors: loadErrors } = loadTasks(args.tasksDir);
  const analysis = analyzeDag(tasks);
  const allErrors = [...loadErrors, ...analysis.errors];
  if (args.strictConflicts && analysis.sameLayerConflicts.length > 0) {
    for (const c of analysis.sameLayerConflicts) {
      allErrors.push(`同层路径冲突(L${c.layer}): ${c.taskA} 与 ${c.taskB}`);
    }
  }

  if (allErrors.length > 0) {
    const durationMs = Number((performance.now() - t0).toFixed(2));
    if (args.json) {
      console.log(JSON.stringify({ ok: false, durationMs, errors: allErrors }, null, 2));
    } else {
      console.error(`[render-tasks] 校验失败 (${durationMs}ms):`);
      for (const e of allErrors) console.error(`  - ${e}`);
    }
    process.exit(1);
  }

  const md = renderTasksMarkdown(tasks, analysis);
  const outPath = path.resolve(args.out);
  if (path.basename(outPath) === "TASKS.md" && path.dirname(outPath) === process.cwd()) {
    console.error("[render-tasks] 禁止覆写根目录历史 TASKS.md，请指定其他 --out 路径（例如 .work/TASKS.generated.md）。");
    process.exit(1);
  }

  if (args.check) {
    if (!fs.existsSync(outPath)) {
      console.error(`[render-tasks] --check 失败: 输出文件不存在 (${outPath})`);
      process.exit(1);
    }
    const current = fs.readFileSync(outPath, "utf8");
    if (current !== md) {
      console.error(`[render-tasks] --check 失败: ${outPath} 与 tasks/*.json 不一致，请重新运行渲染。`);
      process.exit(1);
    }
  } else {
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, md, "utf8");
  }

  const durationMs = Number((performance.now() - t0).toFixed(2));
  if (args.json) {
    console.log(
      JSON.stringify(
        {
          ok: true,
          durationMs,
          tasks: tasks.length,
          layers: analysis.layerGroups.length,
          sameLayerConflicts: analysis.sameLayerConflicts,
          out: outPath,
        },
        null,
        2,
      ),
    );
  } else {
    console.log(
      `[render-tasks] OK (${durationMs}ms): ${tasks.length} tasks, ${analysis.layerGroups.length} layers, ${analysis.sameLayerConflicts.length} same-layer conflicts -> ${outPath}`,
    );
  }
}

const isEntry =
  process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntry) {
  main();
}
