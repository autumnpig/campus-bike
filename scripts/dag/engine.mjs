import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { analyzeDag, findPathConflicts } from "./task-loader.mjs";

export const STATES = Object.freeze({
  PENDING: "PENDING",
  READY: "READY",
  DISPATCHED: "DISPATCHED",
  VERIFYING: "VERIFYING",
  REVIEWING: "REVIEWING",
  MERGING: "MERGING",
  DONE: "DONE",
  FAILED: "FAILED",
  ESCALATED_TO_LLM: "ESCALATED_TO_LLM",
});

export const ACTIVE_STATES = new Set([
  STATES.DISPATCHED,
  STATES.VERIFYING,
  STATES.REVIEWING,
  STATES.MERGING,
]);

export const TRANSITIONS = Object.freeze({
  [STATES.PENDING]: {
    UNLOCK: STATES.READY,
    FAIL: STATES.FAILED,
  },
  [STATES.READY]: {
    DISPATCH: STATES.DISPATCHED,
    LOCK_CONFLICT: STATES.READY,
    FAIL: STATES.FAILED,
    ESCALATE: STATES.ESCALATED_TO_LLM,
  },
  [STATES.DISPATCHED]: {
    SUBMIT_VERIFY: STATES.VERIFYING,
    COMPLETE: STATES.DONE,
    FAIL: STATES.FAILED,
    ESCALATE: STATES.ESCALATED_TO_LLM,
  },
  [STATES.VERIFYING]: {
    VERIFY_PASS: STATES.REVIEWING,
    VERIFY_RETRY: STATES.DISPATCHED,
    VERIFY_FAIL: STATES.FAILED,
    COMPLETE: STATES.DONE,
    ESCALATE: STATES.ESCALATED_TO_LLM,
  },
  [STATES.REVIEWING]: {
    REVIEW_PASS: STATES.MERGING,
    REVIEW_CHANGES: STATES.DISPATCHED,
    REVIEW_DISAGREE: STATES.ESCALATED_TO_LLM,
    COMPLETE: STATES.DONE,
    FAIL: STATES.FAILED,
  },
  [STATES.MERGING]: {
    MERGE_PASS: STATES.DONE,
    COMPLETE: STATES.DONE,
    MERGE_CONFLICT: STATES.ESCALATED_TO_LLM,
    FAIL: STATES.FAILED,
  },
  [STATES.FAILED]: {
    RETRY: STATES.READY,
    ESCALATE: STATES.ESCALATED_TO_LLM,
  },
  [STATES.ESCALATED_TO_LLM]: {
    RESOLVE_READY: STATES.READY,
    RESOLVE_DONE: STATES.DONE,
    FAIL: STATES.FAILED,
  },
  [STATES.DONE]: {},
});

/**
 * Event-driven DAG workflow engine eliminating Wave Barriers.
 * As soon as an upstream task completes, downstream tasks whose dependencies
 * are satisfied and whose allowedPaths do not conflict with active locks are
 * unlocked immediately in sub-millisecond time.
 */
export class DagEngine {
  constructor(tasks, options = {}) {
    this.analysis = analyzeDag(tasks);
    if (!this.analysis.ok) {
      throw new Error(`DAG 校验失败:\n- ${this.analysis.errors.join("\n- ")}`);
    }

    this.maxGateRetries = options.maxGateRetries ?? 2;
    this.maxConcurrency = options.maxConcurrency ?? Infinity;
    this.autoDispatch = options.autoDispatch ?? false;
    this.tasks = new Map();
    this.dependents = new Map(); // depId -> Set<downstreamTaskId>
    this.states = new Map();
    this.activeLocks = new Map(); // taskId -> allowedPaths[]
    this.gateFailures = new Map(); // taskId -> count
    this.events = [];
    this.listeners = new Set();

    for (const task of tasks) {
      this.tasks.set(task.id, task);
      this.dependents.set(task.id, new Set());
      this.states.set(task.id, STATES.PENDING);
      this.gateFailures.set(task.id, 0);
    }
    for (const task of tasks) {
      for (const dep of task.dependsOn || []) {
        this.dependents.get(dep)?.add(task.id);
      }
    }

    this.recomputeReady();
  }

  onEvent(fn) {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  _emit(type, payload = {}) {
    const evt = {
      seq: this.events.length + 1,
      type,
      atMs: Number(performance.now().toFixed(3)),
      ...payload,
    };
    this.events.push(evt);
    for (const fn of this.listeners) {
      fn(evt);
    }
    return evt;
  }

  getState(taskId) {
    const state = this.states.get(taskId);
    if (!state) throw new Error(`未知任务 ID: "${taskId}"`);
    return state;
  }

  hasLockConflict(taskId) {
    const task = this.tasks.get(taskId);
    if (!task) return [];
    const conflicts = [];
    for (const [holderId, heldPaths] of this.activeLocks.entries()) {
      if (holderId === taskId) continue;
      const pairs = findPathConflicts(task.allowedPaths, heldPaths);
      if (pairs.length > 0) {
        conflicts.push({ holderId, pairs });
      }
    }
    return conflicts;
  }

  depsSatisfied(taskId) {
    const task = this.tasks.get(taskId);
    if (!task) return false;
    return (task.dependsOn || []).every((dep) => this.states.get(dep) === STATES.DONE);
  }

  _setState(taskId, nextState, reason = "") {
    const prev = this.states.get(taskId);
    if (prev === nextState) return;
    this.states.set(taskId, nextState);
    if (ACTIVE_STATES.has(nextState)) {
      this.activeLocks.set(taskId, this.tasks.get(taskId).allowedPaths);
    } else {
      this.activeLocks.delete(taskId);
    }
    this._emit("STATE_CHANGED", { taskId, from: prev, to: nextState, reason });
  }

  /**
   * Recompute unlockable tasks immediately (no wave barrier).
   * Returns newly unlocked task IDs.
   */
  recomputeReady(candidateIds = null) {
    const ids = candidateIds
      ? [...candidateIds]
      : [...this.tasks.keys()];
    ids.sort((a, b) => {
      const pa = this.tasks.get(a)?.priority ?? 3;
      const pb = this.tasks.get(b)?.priority ?? 3;
      return pa - pb || a.localeCompare(b);
    });

    const unlocked = [];
    for (const id of ids) {
      const st = this.states.get(id);
      if (st !== STATES.PENDING) continue;
      if (!this.depsSatisfied(id)) continue;
      const conflicts = this.hasLockConflict(id);
      if (conflicts.length > 0) {
        this._emit("LOCK_DEFERRED", { taskId: id, conflicts });
        continue;
      }
      this._setState(id, STATES.READY, "dependencies_satisfied");
      this._emit("UNLOCKED", { taskId: id });
      unlocked.push(id);
    }

    if (this.autoDispatch) {
      this.dispatchReady();
    }
    return unlocked;
  }

  /**
   * Compute a maximal conflict-free set of task IDs from READY (or supplied list).
   * Uses priority + fewest-conflicts greedy heuristic for instant O(N^2) scheduling.
   */
  computeConflictFreeSet(candidateIds = null) {
    const pool = (
      candidateIds
        ? [...candidateIds]
        : [...this.tasks.keys()].filter((id) => this.states.get(id) === STATES.READY)
    ).filter((id) => this.hasLockConflict(id).length === 0);

    const degree = new Map();
    for (const a of pool) {
      let deg = 0;
      for (const b of pool) {
        if (a === b) continue;
        if (findPathConflicts(this.tasks.get(a).allowedPaths, this.tasks.get(b).allowedPaths).length > 0) {
          deg += 1;
        }
      }
      degree.set(a, deg);
    }

    pool.sort((a, b) => {
      const pa = this.tasks.get(a)?.priority ?? 3;
      const pb = this.tasks.get(b)?.priority ?? 3;
      return pa - pb || degree.get(a) - degree.get(b) || a.localeCompare(b);
    });

    const chosen = [];
    for (const id of pool) {
      if (chosen.length + this.activeLocks.size >= this.maxConcurrency) break;
      const conflictsWithChosen = chosen.some(
        (c) =>
          findPathConflicts(this.tasks.get(id).allowedPaths, this.tasks.get(c).allowedPaths)
            .length > 0,
      );
      if (!conflictsWithChosen) {
        chosen.push(id);
      }
    }
    return chosen;
  }

  /**
   * Compute theoretical max concurrency across the whole DAG (ignoring current locks)
   * using greedy minimum-degree independent set on dependency-free roots or all tasks.
   */
  getTheoreticalConcurrency(taskIds = null) {
    const pool = taskIds ? [...taskIds] : [...this.tasks.keys()];
    const chosen = [];
    const sorted = [...pool].sort((a, b) => {
      const degA = pool.filter(
        (x) => x !== a && findPathConflicts(this.tasks.get(a).allowedPaths, this.tasks.get(x).allowedPaths).length > 0,
      ).length;
      const degB = pool.filter(
        (x) => x !== b && findPathConflicts(this.tasks.get(b).allowedPaths, this.tasks.get(x).allowedPaths).length > 0,
      ).length;
      return degA - degB || a.localeCompare(b);
    });
    for (const id of sorted) {
      const hasConflict = chosen.some(
        (c) =>
          findPathConflicts(this.tasks.get(id).allowedPaths, this.tasks.get(c).allowedPaths)
            .length > 0,
      );
      if (!hasConflict) chosen.push(id);
    }
    return { count: chosen.length, tasks: chosen };
  }

  dispatchReady() {
    const batch = this.computeConflictFreeSet();
    const dispatched = [];
    for (const id of batch) {
      if (this.states.get(id) !== STATES.READY) continue;
      if (this.hasLockConflict(id).length > 0) continue;
      this._setState(id, STATES.DISPATCHED, "dispatched");
      this._emit("DISPATCHED", { taskId: id, locks: this.tasks.get(id).allowedPaths });
      dispatched.push(id);
    }
    return dispatched;
  }

  transition(taskId, event, meta = {}) {
    const cur = this.getState(taskId);
    const table = TRANSITIONS[cur] || {};
    const next = table[event];
    if (!next) {
      throw new Error(`非法状态转换: 任务 "${taskId}" 在 ${cur} 状态下不支持事件 ${event}`);
    }

    if (event === "DISPATCH") {
      if (this.activeLocks.size >= this.maxConcurrency) {
        this._emit("LOCK_DEFERRED", { taskId, reason: "max_concurrency_reached", maxConcurrency: this.maxConcurrency });
        throw new Error(
          `并发上限已满: 当前活动任务 ${this.activeLocks.size} >= maxConcurrency (${this.maxConcurrency})，拒绝派发 "${taskId}"`,
        );
      }
      const conflicts = this.hasLockConflict(taskId);
      if (conflicts.length > 0) {
        this._emit("LOCK_DEFERRED", { taskId, conflicts });
        throw new Error(`路径锁冲突: 任务 "${taskId}" 与活动任务 ${conflicts.map((c) => c.holderId).join(", ")} 存在 allowedPaths 重叠`);
      }
    }

    if (event === "VERIFY_RETRY" || event === "VERIFY_FAIL") {
      const count = (this.gateFailures.get(taskId) || 0) + 1;
      this.gateFailures.set(taskId, count);
      if (count >= this.maxGateRetries) {
        this._setState(taskId, STATES.ESCALATED_TO_LLM, "gate_retries_exhausted");
        this._emit("ESCALATE_TO_LLM", {
          taskId,
          reason: "gate_retries_exhausted",
          failures: count,
          detail: meta.detail || `门禁连续失败 ${count} 次`,
        });
        this.recomputeReady();
        return STATES.ESCALATED_TO_LLM;
      }
    }

    this._setState(taskId, next, meta.reason || event);

    if (next === STATES.ESCALATED_TO_LLM) {
      this._emit("ESCALATE_TO_LLM", {
        taskId,
        reason: meta.reason || event.toLowerCase(),
        detail: meta.detail || "",
      });
      this.recomputeReady();
    } else if (next === STATES.DONE) {
      this.gateFailures.set(taskId, 0);
      this._emit("COMPLETED", { taskId });
      // Event-driven unlock: immediately unlock downstream dependents AND any lock-deferred READY checks
      this.recomputeReady();
    } else if (next === STATES.FAILED) {
      this._emit("FAILED", { taskId, detail: meta.detail || "" });
      this.recomputeReady();
    } else if (next === STATES.READY) {
      this.recomputeReady();
    }

    return next;
  }

  /**
   * Convenience method to complete a task from any active state and immediately
   * unlock all eligible downstream tasks.
   */
  complete(taskId, meta = {}) {
    const cur = this.getState(taskId);
    if (cur === STATES.READY) {
      this.transition(taskId, "DISPATCH", meta);
    }
    const unlockedBefore = this.events.filter((e) => e.type === "UNLOCKED").length;
    this.transition(taskId, "COMPLETE", meta);
    const newlyUnlocked = this.events
      .slice(0)
      .filter((e) => e.type === "UNLOCKED")
      .slice(unlockedBefore)
      .map((e) => e.taskId);
    return newlyUnlocked;
  }

  escalate(taskId, reason, detail = "") {
    const cur = this.getState(taskId);
    if (cur === STATES.MERGING && reason === "merge_conflict") {
      return this.transition(taskId, "MERGE_CONFLICT", { reason, detail });
    }
    if (cur === STATES.REVIEWING && reason === "review_disagreement") {
      return this.transition(taskId, "REVIEW_DISAGREE", { reason, detail });
    }
    if (TRANSITIONS[cur]?.ESCALATE) {
      return this.transition(taskId, "ESCALATE", { reason, detail });
    }
    throw new Error(`任务 "${taskId}" 在 ${cur} 状态下无法升级为 ESCALATED_TO_LLM`);
  }

  snapshot() {
    const byState = {};
    for (const s of Object.values(STATES)) byState[s] = [];
    for (const [id, st] of this.states.entries()) {
      byState[st].push(id);
    }
    return {
      total: this.tasks.size,
      byState,
      activeLocks: [...this.activeLocks.entries()].map(([taskId, globs]) => ({ taskId, globs })),
      eventCount: this.events.length,
    };
  }
}

export function resolveBaseSha(repoRoot, requestedRef = "HEAD") {
  const res = spawnSync("git", ["rev-parse", requestedRef], {
    cwd: repoRoot,
    encoding: "utf8",
  });
  if (res.status === 0 && res.stdout.trim()) {
    return res.stdout.trim();
  }
  return requestedRef;
}

/**
 * Build deterministic worktree lifecycle steps for a task.
 */
export function buildWorktreePlan(task, options = {}) {
  const repoRoot = path.resolve(options.repoRoot || process.cwd());
  const baseRef = options.baseSha || options.baseRef || "HEAD";
  const branchName = options.branchName || `feature/task-${task.id.toLowerCase()}`;
  const worktreeDir =
    options.worktreeDir || path.join(repoRoot, ".work", "worktrees", task.id.toLowerCase());
  const contextOut = path.join(".work", "context-packs", `${task.id}.md`);
  const allowedArg = (task.allowedPaths || []).join(",");
  const dispatchCmd = options.dispatchCmd || `echo "[dispatch] ${task.id}: ${task.title}"`;

  return {
    taskId: task.id,
    repoRoot,
    baseRef,
    branchName,
    worktreeDir,
    steps: [
      {
        name: "worktree_add",
        cmd: `git worktree add -b ${branchName} ${worktreeDir} ${baseRef}`,
        cwd: repoRoot,
      },
      {
        name: "context_pack",
        cmd: `node scripts/context-pack/build.mjs --task ${task.id} --out ${contextOut}`,
        cwd: worktreeDir,
      },
      {
        name: "dispatch",
        cmd: dispatchCmd,
        cwd: worktreeDir,
      },
      {
        name: "verify_cmd",
        cmd: task.verifyCmd,
        cwd: worktreeDir,
      },
      {
        name: "verify_allowed_paths",
        cmd: `node scripts/verify/verify-fast.mjs --checks allowed-paths --allowed "${allowedArg}" --base ${baseRef}`,
        cwd: worktreeDir,
      },
      {
        name: "worktree_cleanup",
        cmd: `git worktree remove --force ${worktreeDir}`,
        cwd: repoRoot,
      },
    ],
  };
}

/**
 * Execute worktree lifecycle plan. Defaults to dryRun=true for safety.
 * Captures immutable baseSha before worktree creation and ONLY cleans up
 * the worktree if this invocation actually created it (createdWorktree === true).
 */
export function runWorktreeLifecycle(task, options = {}) {
  const dryRun = options.dryRun !== false;
  const repoRoot = path.resolve(options.repoRoot || process.cwd());
  const baseSha = dryRun
    ? options.baseSha || options.baseRef || "HEAD"
    : options.baseSha || resolveBaseSha(repoRoot, options.baseRef || "HEAD");
  const plan = buildWorktreePlan(task, { ...options, repoRoot, baseSha });
  const results = [];
  let createdWorktree = false;

  const execStep =
    options.execStep ||
    ((step) => {
      const res = spawnSync(step.cmd, {
        cwd: step.cwd,
        shell: true,
        encoding: "utf8",
      });
      return {
        exitCode: res.status ?? 1,
        stdout: res.stdout || "",
        stderr: res.stderr || "",
      };
    });

  for (const step of plan.steps) {
    if (dryRun) {
      results.push({ name: step.name, cmd: step.cmd, status: "dry-run", exitCode: 0, durationMs: 0 });
      continue;
    }

    // Refuse to overwrite or delete a pre-existing directory before worktree_add
    if (step.name === "worktree_add" && !options.execStep && fs.existsSync(plan.worktreeDir)) {
      results.push({
        name: step.name,
        cmd: step.cmd,
        status: "failed",
        exitCode: 1,
        durationMs: 0,
        stdout: "",
        stderr: `Worktree 目录已存在，拒绝覆盖或删除: ${plan.worktreeDir}`,
      });
      return {
        ok: false,
        dryRun,
        createdWorktree: false,
        plan,
        failedStep: step.name,
        results,
      };
    }

    if (step.name === "worktree_cleanup" && !createdWorktree) {
      results.push({
        name: step.name,
        cmd: step.cmd,
        status: "skipped",
        exitCode: 0,
        durationMs: 0,
      });
      continue;
    }

    const t0 = performance.now();
    const res = execStep(step);
    const durationMs = Number((performance.now() - t0).toFixed(2));
    const exitCode = res.exitCode ?? 1;
    results.push({
      name: step.name,
      cmd: step.cmd,
      status: exitCode === 0 ? "passed" : "failed",
      exitCode,
      durationMs,
      stdout: (res.stdout || "").slice(0, 2000),
      stderr: (res.stderr || "").slice(0, 2000),
    });

    if (step.name === "worktree_add" && exitCode === 0) {
      createdWorktree = true;
    }

    if (exitCode !== 0 && step.name !== "worktree_cleanup") {
      if (createdWorktree) {
        const cleanup = plan.steps.find((s) => s.name === "worktree_cleanup");
        if (cleanup) {
          execStep(cleanup);
        }
      }
      return {
        ok: false,
        dryRun,
        createdWorktree,
        plan,
        failedStep: step.name,
        results,
      };
    }
  }
  return { ok: true, dryRun, createdWorktree, plan, results };
}
