import assert from "node:assert/strict";
import path from "node:path";
import { performance } from "node:perf_hooks";
import test from "node:test";
import { fileURLToPath } from "node:url";
import {
  DagEngine,
  STATES,
  buildWorktreePlan,
  runWorktreeLifecycle,
} from "./engine.mjs";
import { renderTasksMarkdown } from "./render-tasks.mjs";
import { analyzeDag, globsOverlap, loadTasks, matchGlob } from "./task-loader.mjs";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "../..");

function makeTask(id, dependsOn = [], allowedPaths = [`mod/${id}/**`], priority = 3) {
  return {
    id,
    title: `Task ${id}`,
    status: "todo",
    ownerRole: "worker",
    priority,
    dependsOn,
    allowedPaths,
    verifyCmd: `echo ok ${id}`,
    docsSlices: {},
  };
}

test("event-driven unlock eliminates Wave Barrier", () => {
  // Fast branch: A -> A1 -> A2; Slow branch: B -> B1
  const tasks = [
    makeTask("A", [], ["a/**"]),
    makeTask("A1", ["A"], ["a1/**"]),
    makeTask("A2", ["A1"], ["a2/**"]),
    makeTask("B", [], ["b/**"]),
    makeTask("B1", ["B"], ["b1/**"]),
  ];
  const engine = new DagEngine(tasks);

  // Dispatch both roots concurrently
  assert.deepEqual(engine.dispatchReady().sort(), ["A", "B"]);
  assert.equal(engine.getState("A"), STATES.DISPATCHED);
  assert.equal(engine.getState("B"), STATES.DISPATCHED);

  // B is STILL running; A completes and MUST immediately unlock A1 without waiting for B
  const unlocked1 = engine.complete("A");
  assert.deepEqual(unlocked1, ["A1"]);
  assert.equal(engine.getState("A1"), STATES.READY);
  assert.equal(engine.getState("B"), STATES.DISPATCHED);
  assert.equal(engine.getState("B1"), STATES.PENDING);

  // A1 dispatches and completes while B is still running -> A2 unlocks immediately!
  assert.deepEqual(engine.dispatchReady(), ["A1"]);
  const unlocked2 = engine.complete("A1");
  assert.deepEqual(unlocked2, ["A2"]);
  assert.equal(engine.getState("A2"), STATES.READY);
  assert.equal(engine.getState("B1"), STATES.PENDING);
});

test("cycle detection and duplicate ID detection", () => {
  const cyclic = [
    makeTask("T1", ["T3"]),
    makeTask("T2", ["T1"]),
    makeTask("T3", ["T2"]),
  ];
  const resCycle = analyzeDag(cyclic);
  assert.equal(resCycle.ok, false);
  assert.equal(resCycle.cycles.length, 1);

  const dup = [makeTask("T1"), makeTask("T1")];
  const resDup = analyzeDag(dup);
  assert.equal(resDup.ok, false);
  assert.deepEqual(resDup.duplicateIds, ["T1"]);

  assert.throws(() => new DagEngine(cyclic), /DAG 依赖环/);
});

test("path conflict mutual exclusion and glob overlap", () => {
  assert.equal(globsOverlap("scripts/dag/**", "scripts/dag/engine.mjs"), true);
  assert.equal(globsOverlap("scripts/dag/**", "scripts/verify/**"), false);
  assert.equal(globsOverlap("tasks/**", "tasks/E01-dag-engine.json"), true);

  const tasks = [
    makeTask("T1", [], ["shared/**"], 1),
    makeTask("T2", [], ["shared/file.js"], 2),
    makeTask("T3", [], ["isolated/**"], 2),
  ];
  const engine = new DagEngine(tasks);
  const batch = engine.dispatchReady();
  assert.deepEqual(batch.sort(), ["T1", "T3"]);
  assert.equal(engine.getState("T2"), STATES.READY);
  assert.throws(() => engine.transition("T2", "DISPATCH"), /路径锁冲突/);

  // Completing T1 releases lock on shared/** so T2 can now dispatch
  engine.complete("T1");
  const nextBatch = engine.dispatchReady();
  assert.deepEqual(nextBatch, ["T2"]);
});

test("deterministic lifecycle transitions and ESCALATE_TO_LLM triggers", () => {
  const tasks = [
    makeTask("T1", [], ["p1/**"]),
    makeTask("T2", [], ["p2/**"]),
    makeTask("T3", [], ["p3/**"]),
  ];
  const engine = new DagEngine(tasks, { maxGateRetries: 2 });
  const escalations = [];
  engine.onEvent((e) => {
    if (e.type === "ESCALATE_TO_LLM") escalations.push(e);
  });

  // Normal full path: PENDING -> READY -> DISPATCHED -> VERIFYING -> REVIEWING -> MERGING -> DONE
  engine.transition("T1", "DISPATCH");
  engine.transition("T1", "SUBMIT_VERIFY");
  engine.transition("T1", "VERIFY_PASS");
  engine.transition("T1", "REVIEW_PASS");
  engine.transition("T1", "MERGE_PASS");
  assert.equal(engine.getState("T1"), STATES.DONE);

  // Merge conflict escalates T2
  engine.transition("T2", "DISPATCH");
  engine.transition("T2", "SUBMIT_VERIFY");
  engine.transition("T2", "VERIFY_PASS");
  engine.transition("T2", "REVIEW_PASS");
  engine.transition("T2", "MERGE_CONFLICT", { detail: "conflict in router" });
  assert.equal(engine.getState("T2"), STATES.ESCALATED_TO_LLM);

  // Consecutive gate failures escalate T3
  engine.transition("T3", "DISPATCH");
  engine.transition("T3", "SUBMIT_VERIFY");
  engine.transition("T3", "VERIFY_RETRY", { detail: "fail 1" });
  engine.transition("T3", "SUBMIT_VERIFY");
  engine.transition("T3", "VERIFY_RETRY", { detail: "fail 2" });
  assert.equal(engine.getState("T3"), STATES.ESCALATED_TO_LLM);
  assert.equal(escalations.length, 2);
});

test("worktree lifecycle dry-run plan contains required steps", () => {
  const task = makeTask("E99", [], ["scripts/dag/**"]);
  const plan = buildWorktreePlan(task, { repoRoot });
  assert.deepEqual(
    plan.steps.map((s) => s.name),
    [
      "worktree_add",
      "context_pack",
      "dispatch",
      "verify_cmd",
      "verify_allowed_paths",
      "worktree_cleanup",
    ],
  );
  const run = runWorktreeLifecycle(task, { repoRoot, dryRun: true });
  assert.equal(run.ok, true);
  assert.equal(run.dryRun, true);
  assert.ok(run.results.every((r) => r.status === "dry-run"));
});

test("throughput benchmark: 30 independent conflict-free tasks schedule in ms", () => {
  const count = 30;
  const tasks = Array.from({ length: count }, (_, i) =>
    makeTask(`P${String(i + 1).padStart(2, "0")}`, [], [`pkg/p${i + 1}/**`]),
  );
  const t0 = performance.now();
  const engine = new DagEngine(tasks);
  const dispatched = engine.dispatchReady();
  assert.equal(dispatched.length, count);
  for (const id of dispatched) {
    engine.complete(id);
  }
  const elapsedMs = performance.now() - t0;
  assert.equal(engine.snapshot().byState.DONE.length, count);
  assert.ok(elapsedMs < 500, `expected < 500ms, got ${elapsedMs.toFixed(2)}ms`);
  console.log(`[bench] 30 independent tasks scheduled & completed in ${elapsedMs.toFixed(2)}ms`);
});

test("real tasks/ directory loads cleanly without cycles or missing deps", () => {
  const { tasks, errors } = loadTasks(path.join(repoRoot, "tasks"));
  assert.deepEqual(errors, []);
  assert.ok(tasks.length >= 6);
  const analysis = analyzeDag(tasks);
  assert.equal(analysis.ok, true, analysis.errors.join("; "));
  const md = renderTasksMarkdown(tasks, analysis);
  assert.match(md, /E01/);
  assert.match(md, /E06/);
});

test("regression: globsOverlap catches distinct wildcards matching the same file", () => {
  assert.equal(globsOverlap("scripts/*/engine.mjs", "scripts/dag/*.mjs"), true);
  assert.equal(globsOverlap("a/**/c.js", "a/b/c.js"), true);
  assert.equal(globsOverlap("a/**/c.js", "a/c.js"), true);
  assert.equal(globsOverlap("web/src/a**/*.ts", "web/src/a/b/*.ts"), true);
  assert.equal(globsOverlap("scripts/dag/**", "scripts/dag"), true);
  assert.equal(matchGlob("scripts/dag", "scripts/dag/**"), true);
  assert.equal(globsOverlap("scripts/dag/*.mjs", "scripts/verify/*.mjs"), false);
});

test("regression: manual DISPATCH enforces maxConcurrency and ESCALATED_TO_LLM releases lock", () => {
  const tasks = [
    makeTask("T1", [], ["shared/**"], 1),
    makeTask("T2", [], ["other/**"], 2),
    makeTask("T3", ["T1"], ["shared/**"], 3),
  ];
  const engine = new DagEngine(tasks, { maxConcurrency: 1 });
  engine.transition("T1", "DISPATCH");
  assert.throws(() => engine.transition("T2", "DISPATCH"), /并发上限已满/);
  // Escalating T1 releases its lock and immediately re-evaluates ready tasks
  engine.escalate("T1", "manual_review", "blocked");
  assert.equal(engine.getState("T1"), STATES.ESCALATED_TO_LLM);
  assert.equal(engine.snapshot().activeLocks.length, 0);
  // T2 can now dispatch
  engine.transition("T2", "DISPATCH");
  assert.equal(engine.getState("T2"), STATES.DISPATCHED);
});

test("regression: failed worktree_add MUST NOT execute worktree_cleanup", () => {
  const task = makeTask("E77", [], ["scripts/dag/**"]);
  const calledSteps = [];
  const res = runWorktreeLifecycle(task, {
    repoRoot,
    dryRun: false,
    baseSha: "deadbeef",
    execStep: (step) => {
      calledSteps.push(step.name);
      return { exitCode: step.name === "worktree_add" ? 128 : 0, stdout: "", stderr: "already exists" };
    },
  });
  assert.equal(res.ok, false);
  assert.equal(res.createdWorktree, false);
  assert.equal(res.failedStep, "worktree_add");
  assert.deepEqual(calledSteps, ["worktree_add"]);
  assert.equal(res.plan.baseRef, "deadbeef");
});
