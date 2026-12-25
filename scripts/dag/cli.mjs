#!/usr/bin/env node
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";
import { DagEngine, runWorktreeLifecycle } from "./engine.mjs";
import { loadTasks } from "./task-loader.mjs";

function parseArgs(argv) {
  const args = {
    command: argv[0] && !argv[0].startsWith("-") ? argv[0] : "status",
    tasksDir: "tasks",
    taskId: null,
    dryRun: true,
    json: false,
  };
  const start = argv[0] && !argv[0].startsWith("-") ? 1 : 0;
  for (let i = start; i < argv.length; i += 1) {
    const a = argv[i];
    if (a === "--tasks-dir" && argv[i + 1]) {
      args.tasksDir = argv[++i];
    } else if (a === "--task" && argv[i + 1]) {
      args.taskId = argv[++i];
    } else if (a === "--real") {
      args.dryRun = false;
    } else if (a === "--dry-run") {
      args.dryRun = true;
    } else if (a === "--json") {
      args.json = true;
    } else if (a === "-h" || a === "--help") {
      args.help = true;
    }
  }
  return args;
}

function main() {
  const t0 = performance.now();
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    console.log(
      "Usage: node scripts/dag/cli.mjs <status|plan|simulate|run> [--tasks-dir tasks] [--task E01] [--dry-run|--real] [--json]",
    );
    return;
  }

  const { tasks, errors } = loadTasks(args.tasksDir);
  if (errors.length > 0) {
    console.error(`[dag-cli] 任务加载失败:\n- ${errors.join("\n- ")}`);
    process.exit(1);
  }

  const engine = new DagEngine(tasks);

  if (args.command === "status") {
    const readyBatch = engine.computeConflictFreeSet();
    const theo = engine.getTheoreticalConcurrency();
    const durationMs = Number((performance.now() - t0).toFixed(2));
    const payload = {
      ok: true,
      durationMs,
      snapshot: engine.snapshot(),
      nextConflictFreeBatch: readyBatch,
      theoreticalMaxConcurrency: theo.count,
      sameLayerConflicts: engine.analysis.sameLayerConflicts,
    };
    console.log(args.json ? JSON.stringify(payload, null, 2) : formatStatus(payload));
    return;
  }

  if (args.command === "plan") {
    const target = args.taskId
      ? tasks.filter((t) => t.id === args.taskId)
      : tasks.filter((t) => engine.getState(t.id) === "READY");
    const plans = target.map((t) => runWorktreeLifecycle(t, { dryRun: true }).plan);
    const durationMs = Number((performance.now() - t0).toFixed(2));
    console.log(JSON.stringify({ ok: true, durationMs, plans }, null, 2));
    return;
  }

  if (args.command === "simulate") {
    const steps = [];
    const active = [];
    while (true) {
      const dispatched = engine.dispatchReady();
      for (const id of dispatched) active.push(id);
      if (active.length === 0) break;
      // Complete earliest active task first to prove event-driven unlocking
      const first = active.shift();
      const unlocked = engine.complete(first);
      steps.push({ dispatched, completed: first, unlockedAfter: unlocked });
    }
    const durationMs = Number((performance.now() - t0).toFixed(2));
    const finalState = engine.snapshot().byState;
    const ok = finalState.DONE.length === tasks.length;
    const payload = {
      ok,
      durationMs,
      total: tasks.length,
      done: finalState.DONE.length,
      deadlocked: !ok,
      steps,
      finalState,
    };
    console.log(JSON.stringify(payload, null, 2));
    if (!ok) process.exit(1);
    return;
  }

  if (args.command === "run") {
    if (!args.taskId) {
      console.error("[dag-cli] run 命令必须指定 --task <taskId>");
      process.exit(1);
    }
    const task = tasks.find((t) => t.id === args.taskId);
    if (!task) {
      console.error(`[dag-cli] 未找到任务 "${args.taskId}"`);
      process.exit(1);
    }
    const result = runWorktreeLifecycle(task, { dryRun: args.dryRun });
    console.log(JSON.stringify(result, null, 2));
    if (!result.ok) process.exit(1);
    return;
  }

  console.error(`[dag-cli] 未知子命令: "${args.command}"`);
  process.exit(1);
}

function formatStatus(p) {
  const lines = [
    `[dag-cli] OK (${p.durationMs}ms) total=${p.snapshot.total}`,
    `  READY: ${p.snapshot.byState.READY.join(", ") || "-"}`,
    `  PENDING: ${p.snapshot.byState.PENDING.join(", ") || "-"}`,
    `  nextConflictFreeBatch: ${p.nextConflictFreeBatch.join(", ") || "-"}`,
    `  theoreticalMaxConcurrency: ${p.theoreticalMaxConcurrency}`,
    `  sameLayerConflicts: ${p.sameLayerConflicts.length}`,
  ];
  return lines.join("\n");
}

const isEntry =
  process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntry) {
  main();
}
