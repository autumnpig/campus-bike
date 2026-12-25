import fs from "node:fs";
import path from "node:path";

export const VALID_STATUSES = new Set([
  "todo",
  "in_progress",
  "review",
  "done",
  "blocked",
]);

export function normalizeRelPath(p) {
  return String(p || "")
    .replace(/^\.\//, "")
    .replace(/^\/+/, "")
    .replace(/\/+$/, "");
}

/**
 * Exact glob NFA compiler shared by matchGlob and globsOverlap.
 * Semantics:
 *   - literal char c: matches c (preserving literal backslashes on POSIX!)
 *   - '?': matches any single char except '/'
 *   - '*': matches zero or more chars except '/'
 *   - '**' (with optional trailing '/' when followed by more pattern): matches any char sequence
 */
function compileGlobNfa(glob) {
  const g = normalizeRelPath(glob);
  const states = [];
  const newState = () => {
    const id = states.length;
    states.push({ eps: [], trans: [] });
    return id;
  };
  const start = newState();
  let cur = start;
  const literals = new Set();

  for (let i = 0; i < g.length; i += 1) {
    const ch = g[i];
    if (ch === "/" && g[i + 1] === "*" && g[i + 2] === "*" && i + 3 === g.length) {
      // Trailing '/**' matches either the directory itself (epsilon) or '/<any>'
      const slashDone = newState();
      const accept = newState();
      states[cur].eps.push(accept);
      states[cur].trans.push({ kind: "lit", ch: "/", to: slashDone });
      states[slashDone].trans.push({ kind: "any", to: slashDone });
      states[slashDone].eps.push(accept);
      cur = accept;
      i += 2;
    } else if (ch === "*") {
      if (g[i + 1] === "*") {
        const next = newState();
        if (g[i + 2] === "/") {
          // '**/' matches zero directories OR any prefix ending with '/'
          const loop = newState();
          states[cur].eps.push(loop, next);
          states[loop].trans.push({ kind: "any", to: loop });
          states[loop].trans.push({ kind: "lit", ch: "/", to: next });
          i += 2;
        } else {
          states[cur].trans.push({ kind: "any", to: cur });
          states[cur].eps.push(next);
          i += 1;
        }
        cur = next;
      } else {
        const next = newState();
        states[cur].trans.push({ kind: "nonSlash", to: cur });
        states[cur].eps.push(next);
        cur = next;
      }
    } else if (ch === "?") {
      const next = newState();
      states[cur].trans.push({ kind: "nonSlash", to: next });
      cur = next;
    } else {
      const next = newState();
      states[cur].trans.push({ kind: "lit", ch, to: next });
      if (ch !== "/") literals.add(ch);
      cur = next;
    }
  }
  return { states, start, accept: cur, literals };
}

function epsilonClosure(nfa, seed) {
  const seen = new Set(seed);
  const stack = [...seed];
  while (stack.length > 0) {
    const s = stack.pop();
    for (const e of nfa.states[s].eps) {
      if (!seen.has(e)) {
        seen.add(e);
        stack.push(e);
      }
    }
  }
  return seen;
}

function stepNfa(nfa, activeSet, ch) {
  const next = [];
  for (const s of activeSet) {
    for (const tr of nfa.states[s].trans) {
      if (
        tr.kind === "any" ||
        (tr.kind === "nonSlash" && ch !== "/") ||
        (tr.kind === "lit" && tr.ch === ch)
      ) {
        next.push(tr.to);
      }
    }
  }
  return epsilonClosure(nfa, next);
}

export function matchGlob(filePath, glob) {
  const rel = normalizeRelPath(filePath);
  const g = normalizeRelPath(glob);
  if (!g) return false;
  const nfa = compileGlobNfa(g);
  let active = epsilonClosure(nfa, [nfa.start]);
  for (let i = 0; i < rel.length; i += 1) {
    active = stepNfa(nfa, active, rel[i]);
    if (active.size === 0) break;
  }
  return active.has(nfa.accept);
}

export function matchesAnyGlob(filePath, globs) {
  return (globs || []).some((g) => matchGlob(filePath, g));
}

function nfaTransitionSingle(nfa, state, ch) {
  const out = [];
  for (const tr of nfa.states[state].trans) {
    if (
      tr.kind === "any" ||
      (tr.kind === "nonSlash" && ch !== "/") ||
      (tr.kind === "lit" && tr.ch === ch)
    ) {
      out.push(tr.to);
    }
  }
  return out;
}

/**
 * Exact NFA product-state BFS intersection check.
 * Sound and complete for literal chars, '?', '*', and '**' — zero heuristic misses.
 */
export function globsOverlap(globA, globB) {
  const a = normalizeRelPath(globA);
  const b = normalizeRelPath(globB);
  if (!a || !b) return false;
  if (a === b) return true;

  const nfaA = compileGlobNfa(a);
  const nfaB = compileGlobNfa(b);
  const alphabet = new Set(["/", "\uE000"]);
  for (const c of nfaA.literals) alphabet.add(c);
  for (const c of nfaB.literals) alphabet.add(c);

  const startA = epsilonClosure(nfaA, [nfaA.start]);
  const startB = epsilonClosure(nfaB, [nfaB.start]);
  const visited = new Set();
  const queue = [];

  for (const sa of startA) {
    for (const sb of startB) {
      if (sa === nfaA.accept && sb === nfaB.accept) return true;
      const key = `${sa},${sb}`;
      if (!visited.has(key)) {
        visited.add(key);
        queue.push([sa, sb]);
      }
    }
  }

  while (queue.length > 0) {
    const [sa, sb] = queue.shift();
    for (const ch of alphabet) {
      const nextA = nfaTransitionSingle(nfaA, sa, ch);
      if (nextA.length === 0) continue;
      const nextB = nfaTransitionSingle(nfaB, sb, ch);
      if (nextB.length === 0) continue;
      const clA = epsilonClosure(nfaA, nextA);
      const clB = epsilonClosure(nfaB, nextB);
      for (const na of clA) {
        for (const nb of clB) {
          if (na === nfaA.accept && nb === nfaB.accept) return true;
          const key = `${na},${nb}`;
          if (!visited.has(key)) {
            visited.add(key);
            queue.push([na, nb]);
          }
        }
      }
    }
  }
  return false;
}

export function findPathConflicts(pathsA, pathsB) {
  const conflicts = [];
  for (const a of pathsA || []) {
    for (const b of pathsB || []) {
      if (globsOverlap(a, b)) {
        conflicts.push([a, b]);
      }
    }
  }
  return conflicts;
}

export function validateTaskObject(task, sourceFile = "<memory>") {
  const errors = [];
  if (!task || typeof task !== "object" || Array.isArray(task)) {
    return [`${sourceFile}: 任务定义必须为 JSON 对象`];
  }
  const required = [
    "id",
    "title",
    "status",
    "ownerRole",
    "dependsOn",
    "allowedPaths",
    "verifyCmd",
    "docsSlices",
  ];
  for (const field of required) {
    if (!(field in task)) {
      errors.push(`${sourceFile}: 缺少必填字段 "${field}"`);
    }
  }
  if (typeof task.id !== "string" || !task.id.trim()) {
    errors.push(`${sourceFile}: id 必须为非空字符串`);
  }
  if (typeof task.title !== "string" || !task.title.trim()) {
    errors.push(`${sourceFile}: title 必须为非空字符串`);
  }
  if (!VALID_STATUSES.has(task.status)) {
    errors.push(
      `${sourceFile}: status "${task.status}" 非法，允许值: ${[...VALID_STATUSES].join("|")}`,
    );
  }
  if (typeof task.ownerRole !== "string" || !task.ownerRole.trim()) {
    errors.push(`${sourceFile}: ownerRole 必须为非空字符串`);
  }
  if (!Array.isArray(task.dependsOn) || !task.dependsOn.every((d) => typeof d === "string")) {
    errors.push(`${sourceFile}: dependsOn 必须为字符串数组`);
  } else if (new Set(task.dependsOn).size !== task.dependsOn.length) {
    errors.push(`${sourceFile}: dependsOn 包含重复依赖`);
  }
  if (
    !Array.isArray(task.allowedPaths) ||
    task.allowedPaths.length === 0 ||
    !task.allowedPaths.every((p) => typeof p === "string" && p.trim())
  ) {
    errors.push(`${sourceFile}: allowedPaths 必须为非空字符串数组`);
  }
  if (typeof task.verifyCmd !== "string" || !task.verifyCmd.trim()) {
    errors.push(`${sourceFile}: verifyCmd 必须为非空字符串`);
  }
  if (!task.docsSlices || typeof task.docsSlices !== "object" || Array.isArray(task.docsSlices)) {
    errors.push(`${sourceFile}: docsSlices 必须为对象`);
  }
  return errors;
}

export function loadTasks(tasksDir) {
  const absDir = path.resolve(tasksDir);
  if (!fs.existsSync(absDir)) {
    return { tasks: [], errors: [`任务目录不存在: ${absDir}`] };
  }
  const files = fs
    .readdirSync(absDir)
    .filter((f) => f.endsWith(".json") && f !== "schema.json")
    .sort();

  const tasks = [];
  const errors = [];
  for (const file of files) {
    const fullPath = path.join(absDir, file);
    let parsed;
    try {
      parsed = JSON.parse(fs.readFileSync(fullPath, "utf8"));
    } catch (err) {
      errors.push(`${file}: JSON 解析失败 (${err.message})`);
      continue;
    }
    const fieldErrors = validateTaskObject(parsed, file);
    if (fieldErrors.length > 0) {
      errors.push(...fieldErrors);
      continue;
    }
    tasks.push({ ...parsed, _file: file, _path: fullPath });
  }
  tasks.sort((a, b) => a.id.localeCompare(b.id));
  return { tasks, errors };
}

export function findTaskById(tasksDir, taskId) {
  const { tasks, errors } = loadTasks(tasksDir);
  if (errors.length > 0) {
    throw new Error(`任务文件校验失败:\n- ${errors.join("\n- ")}`);
  }
  const task = tasks.find((t) => t.id === taskId);
  if (!task) {
    throw new Error(`未找到任务 "${taskId}"（目录: ${path.resolve(tasksDir)}）`);
  }
  return task;
}

/**
 * Analyze DAG validity, cycles, topological layers, and static same-layer path conflicts.
 */
export function analyzeDag(tasks) {
  const errors = [];
  const byId = new Map();
  const duplicateIds = [];

  for (const task of tasks) {
    if (byId.has(task.id)) {
      duplicateIds.push(task.id);
      errors.push(`重复任务 ID: "${task.id}"`);
    } else {
      byId.set(task.id, task);
    }
  }

  const missingDeps = [];
  for (const task of tasks) {
    for (const dep of task.dependsOn || []) {
      if (dep === task.id) {
        errors.push(`任务 "${task.id}" 存在自依赖环: ${task.id} -> ${task.id}`);
      } else if (!byId.has(dep)) {
        missingDeps.push({ taskId: task.id, missing: dep });
        errors.push(`任务 "${task.id}" 依赖不存在的前置任务: "${dep}"`);
      }
    }
  }

  // DFS cycle detection returning an explicit cycle path
  const state = new Map(); // 0=unvisited, 1=visiting, 2=done
  const stack = [];
  const cycles = [];

  function dfs(id) {
    state.set(id, 1);
    stack.push(id);
    const task = byId.get(id);
    if (task) {
      for (const dep of task.dependsOn || []) {
        if (!byId.has(dep)) continue;
        const st = state.get(dep) || 0;
        if (st === 1) {
          const start = stack.indexOf(dep);
          cycles.push([...stack.slice(start), dep]);
        } else if (st === 0) {
          dfs(dep);
        }
      }
    }
    stack.pop();
    state.set(id, 2);
  }

  for (const id of byId.keys()) {
    if ((state.get(id) || 0) === 0) {
      dfs(id);
    }
  }
  for (const cycle of cycles) {
    errors.push(`检测到 DAG 依赖环: ${cycle.join(" -> ")}`);
  }

  // Topological layer computation (longest path from root)
  const layers = new Map();
  if (cycles.length === 0) {
    const computeLayer = (id) => {
      if (layers.has(id)) return layers.get(id);
      const task = byId.get(id);
      let maxDepLayer = -1;
      for (const dep of task?.dependsOn || []) {
        if (!byId.has(dep)) continue;
        const depLayer = computeLayer(dep);
        if (depLayer > maxDepLayer) maxDepLayer = depLayer;
      }
      const layer = maxDepLayer + 1;
      layers.set(id, layer);
      return layer;
    };
    for (const id of byId.keys()) {
      computeLayer(id);
    }
  }

  // Group tasks by topological layer & detect same-layer allowedPaths conflicts
  const layerGroups = [];
  for (const [id, layer] of layers.entries()) {
    if (!layerGroups[layer]) layerGroups[layer] = [];
    layerGroups[layer].push(byId.get(id));
  }
  for (const group of layerGroups) {
    if (group) group.sort((a, b) => a.id.localeCompare(b.id));
  }

  const sameLayerConflicts = [];
  for (let i = 0; i < layerGroups.length; i += 1) {
    const group = layerGroups[i] || [];
    for (let a = 0; a < group.length; a += 1) {
      for (let b = a + 1; b < group.length; b += 1) {
        const pairs = findPathConflicts(group[a].allowedPaths, group[b].allowedPaths);
        if (pairs.length > 0) {
          sameLayerConflicts.push({
            layer: i,
            taskA: group[a].id,
            taskB: group[b].id,
            pairs,
          });
        }
      }
    }
  }

  return {
    ok: errors.length === 0,
    errors,
    duplicateIds,
    missingDeps,
    cycles,
    layers,
    layerGroups,
    sameLayerConflicts,
    byId,
  };
}
