#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";
import { getChangedFiles } from "./verify-fast.mjs";

const TEMURIN_21_HOME = "/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home";

/**
 * Plan L0 checks based on changed file categories:
 * - pure docs (*.md, tasks/**): markdown-quality + secrets-scan (+ render-tasks if tasks/**)
 * - web/** changes: verify-fast offline+secrets + npm lint/typecheck/unit
 * - backend/** changes: verify-fast sql+openapi+secrets + ./mvnw -B test (affected module/all unit tests)
 * - scripts/** changes: node --test for touched script directories
 */
export function planL0Checks(changedFiles, options = {}) {
  const files = [...new Set(changedFiles || [])];
  if (files.length === 0) {
    return { categories: [], commands: [] };
  }

  const hasWeb = files.some((f) => f.startsWith("web/"));
  const hasBackend = files.some((f) => f.startsWith("backend/"));
  const hasDocs = files.some((f) => f.endsWith(".md") || f.startsWith("docs/"));
  const hasTasks = files.some((f) => f.startsWith("tasks/"));
  const hasScripts = files.some((f) => f.startsWith("scripts/"));

  const categories = [];
  const commands = [];

  if (hasDocs || files.every((f) => f.endsWith(".md"))) {
    categories.push("docs");
    commands.push({
      name: "verify-docs",
      cmd: "node scripts/verify/verify-fast.mjs --checks markdown-quality,secrets-scan",
      cwd: options.repoRoot || process.cwd(),
    });
  }

  if (hasTasks) {
    categories.push("tasks");
    commands.push({
      name: "render-tasks-check",
      cmd: "node scripts/dag/render-tasks.mjs --out .work/TASKS.generated.md",
      cwd: options.repoRoot || process.cwd(),
    });
  }

  if (hasScripts) {
    categories.push("scripts");
    commands.push({
      name: "scripts-unit-tests",
      cmd: "node --test scripts/dag/*.test.mjs scripts/context-pack/*.test.mjs scripts/verify/*.test.mjs",
      cwd: options.repoRoot || process.cwd(),
    });
  }

  if (hasWeb) {
    categories.push("web");
    const webFiles = files.filter((f) => f.startsWith("web/"));
    const webL0Script = path.join(options.repoRoot || process.cwd(), "scripts", "web-l0.mjs");
    commands.push({
      name: "verify-web-fast",
      cmd: "node scripts/verify/verify-fast.mjs --checks offline-check,secrets-scan",
      cwd: options.repoRoot || process.cwd(),
    });
    if (fs.existsSync(webL0Script) && webFiles.length > 0) {
      commands.push({
        name: "web-l0",
        cmd: `node scripts/web-l0.mjs --files "${webFiles.join(",")}"`,
        cwd: options.repoRoot || process.cwd(),
      });
    } else {
      commands.push({
        name: "web-l0",
        cmd: "npm --prefix web run lint && npm --prefix web run typecheck && npm --prefix web run test:unit",
        cwd: options.repoRoot || process.cwd(),
      });
    }
  }

  if (hasBackend) {
    categories.push("backend");
    const backendModules = new Set();
    for (const f of files) {
      if (f.startsWith("backend/planner/")) backendModules.add("planner");
      if (f.startsWith("backend/app/")) backendModules.add("app");
    }
    const moduleFlag =
      backendModules.size === 1 ? ` -pl ${[...backendModules][0]}` : "";
    const javaHomePrefix = fs.existsSync(TEMURIN_21_HOME)
      ? `JAVA_HOME="${TEMURIN_21_HOME}" `
      : "";
    commands.push({
      name: "verify-backend-fast",
      cmd: "node scripts/verify/verify-fast.mjs --checks sql-injection,openapi-coverage,secrets-scan",
      cwd: options.repoRoot || process.cwd(),
    });
    commands.push({
      name: "backend-l0-test",
      cmd: `${javaHomePrefix}./backend/mvnw -f backend/pom.xml -B test${moduleFlag}`,
      cwd: options.repoRoot || process.cwd(),
    });
  }

  if (options.taskId) {
    commands.unshift({
      name: "verify-allowed-paths",
      cmd: `node scripts/verify/verify-fast.mjs --checks allowed-paths --task ${options.taskId}${options.baseRef ? ` --base ${options.baseRef}` : ""}`,
      cwd: options.repoRoot || process.cwd(),
    });
  }

  return { categories, commands };
}

export function runL0Gate(options = {}) {
  const t0 = performance.now();
  const repoRoot = path.resolve(options.repoRoot || process.cwd());
  const changedFiles = options.changedFiles ?? getChangedFiles(repoRoot, options.baseRef);
  const plan = planL0Checks(changedFiles, {
    repoRoot,
    taskId: options.taskId,
    baseRef: options.baseRef,
  });
  const dryRun = options.dryRun === true;
  const results = [];

  for (const step of plan.commands) {
    if (dryRun) {
      results.push({ name: step.name, cmd: step.cmd, status: "dry-run", exitCode: 0, durationMs: 0 });
      continue;
    }
    const st = performance.now();
    const res = spawnSync(step.cmd, { cwd: step.cwd, shell: true, encoding: "utf8" });
    const durationMs = Number((performance.now() - st).toFixed(2));
    results.push({
      name: step.name,
      cmd: step.cmd,
      status: res.status === 0 ? "passed" : "failed",
      exitCode: res.status ?? 1,
      durationMs,
      stdout: (res.stdout || "").slice(-1500),
      stderr: (res.stderr || "").slice(-1500),
    });
    if (res.status !== 0) {
      return {
        ok: false,
        dryRun,
        totalMs: Number((performance.now() - t0).toFixed(2)),
        changedFiles,
        categories: plan.categories,
        results,
      };
    }
  }

  return {
    ok: true,
    dryRun,
    totalMs: Number((performance.now() - t0).toFixed(2)),
    changedFiles,
    categories: plan.categories,
    results,
  };
}

function parseArgs(argv) {
  const args = { dryRun: false, baseRef: null, taskId: null, json: false, root: process.cwd() };
  for (let i = 0; i < argv.length; i += 1) {
    const a = argv[i];
    if (a === "--dry-run") args.dryRun = true;
    else if (a === "--base" && argv[i + 1]) args.baseRef = argv[++i];
    else if (a === "--task" && argv[i + 1]) args.taskId = argv[++i];
    else if (a === "--root" && argv[i + 1]) args.root = argv[++i];
    else if (a === "--json") args.json = true;
    else if (a === "-h" || a === "--help") args.help = true;
  }
  return args;
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    console.log("Usage: node scripts/verify/l0-gate.mjs [--dry-run] [--base main] [--task E01] [--json]");
    return;
  }
  const report = runL0Gate({
    repoRoot: args.root,
    dryRun: args.dryRun,
    baseRef: args.baseRef,
    taskId: args.taskId,
  });
  if (args.json) {
    console.log(JSON.stringify(report, null, 2));
  } else {
    console.log(
      `[l0-gate] ${report.ok ? "PASS" : "FAIL"} (${report.totalMs}ms, dryRun=${report.dryRun}, categories=${report.categories.join(",") || "none"}, changed=${report.changedFiles.length})`,
    );
    for (const r of report.results) {
      console.log(`  [${r.status.toUpperCase()}] ${r.name} (${r.durationMs}ms): ${r.cmd}`);
    }
  }
  if (!report.ok) process.exit(1);
}

const isEntry =
  process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntry) {
  main();
}
