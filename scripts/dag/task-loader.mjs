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
    .replaceAll("\\", "/")
    .replace(/^\.\//, "")
    .replace(/^\/+/, "")
    .replace(/\/+$/, "");
}

/**
 * Convert a glob pattern (*, **, ?) into a RegExp matching normalized relative paths.
 */
export function globToRegExp(glob) {
  const norm = normalizeRelPath(glob);
  let re = "^";
  for (let i = 0; i < norm.length; i += 1) {
    const ch = norm[i];
    if (ch === "*") {
      if (norm[i + 1] === "*") {
        if (norm[i + 2] === "/") {
          re += "(?:.*/)?";
          i += 2;
        } else {
          re += ".*";
          i += 1;
        }
      } else {
        re += "[^/]*";
      }
    } else if (ch === "?") {
      re += "[^/]";
    } else if (/[.+^${}()|[\]\\]/.test(ch)) {
      re += `\\${ch}`;
    } else {
      re += ch;
    }
  }
  re += "$";
  return new RegExp(re);
}

export function matchGlob(filePath, glob) {
  const rel = normalizeRelPath(filePath);
  const g = normalizeRelPath(glob);
  if (!g) return false;
  if (g === "**") return true;
  if (globToRegExp(g).test(rel)) return true;
  // Treat trailing /** as matching the directory itself if passed
  if (g.endsWith("/**")) {
    const dir = g.slice(0, -3);
    return rel === dir || rel.startsWith(`${dir}/`);
  }
  return false;
}

export function matchesAnyGlob(filePath, globs) {
  return (globs || []).some((g) => matchGlob(filePath, g));
}

function splitStaticPrefix(glob) {
  const norm = normalizeRelPath(glob);
  const wildcardIdx = norm.search(/[*?]/);
  if (wildcardIdx === -1) {
    return { isExact: true, prefix: norm, raw: norm };
  }
  const before = norm.slice(0, wildcardIdx);
  const lastSlash = before.lastIndexOf("/");
  const prefix = lastSlash === -1 ? "" : before.slice(0, lastSlash);
  return { isExact: false, prefix, raw: norm };
}

function getExtensionHint(glob) {
  const norm = normalizeRelPath(glob);
  const base = norm.slice(norm.lastIndexOf("/") + 1);
  if (!base || base === "*" || base === "**") return null;
  const dot = base.lastIndexOf(".");
  if (dot <= 0) return null;
  const ext = base.slice(dot + 1);
  if (/[*?]/.test(ext)) return null;
  return ext;
}

function segmentsCanMatch(segA, segB) {
  if (segA === segB) return true;
  if (segA === "**" || segB === "**") return true;
  // Conservative wildcard segment intersection using memoized DP over characters
  const m = segA.length;
  const n = segB.length;
  const memo = new Uint8Array((m + 1) * (n + 1));
  const seen = new Uint8Array((m + 1) * (n + 1));
  function match(i, j) {
    if (i === m && j === n) return true;
    const key = i * (n + 1) + j;
    if (seen[key]) return memo[key] === 1;
    seen[key] = 1;
    let ok = false;
    if (i < m && segA[i] === "*") {
      ok = match(i + 1, j) || (j < n && match(i, j + 1));
    } else if (j < n && segB[j] === "*") {
      ok = match(i, j + 1) || (i < m && match(i + 1, j));
    } else if (i < m && j < n && (segA[i] === "?" || segB[j] === "?" || segA[i] === segB[j])) {
      ok = match(i + 1, j + 1);
    }
    memo[key] = ok ? 1 : 0;
    return ok;
  }
  return match(0, 0);
}

/**
 * Conservative static overlap check between two glob patterns.
 * Returns true if there exists a plausible path matching both globs.
 * Zero false negatives for segment/wildcard patterns such as:
 *   scripts/<star>/engine.mjs vs scripts/dag/<star>.mjs
 *   a/<globstar>/c.js vs a/b/c.js
 */
export function globsOverlap(globA, globB) {
  const a = normalizeRelPath(globA);
  const b = normalizeRelPath(globB);
  if (!a || !b) return false;
  if (a === b) return true;
  if (a === "**" || b === "**") return true;

  const infoA = splitStaticPrefix(a);
  const infoB = splitStaticPrefix(b);

  if (infoA.isExact && infoB.isExact) return infoA.raw === infoB.raw;
  if (infoA.isExact) return matchGlob(infoA.raw, b);
  if (infoB.isExact) return matchGlob(infoB.raw, a);

  const extA = getExtensionHint(a);
  const extB = getExtensionHint(b);
  if (extA && extB && extA !== extB) return false;

  const segsA = a.split("/");
  const segsB = b.split("/");
  const m = segsA.length;
  const n = segsB.length;
  const memo = new Uint8Array((m + 1) * (n + 1));
  const seen = new Uint8Array((m + 1) * (n + 1));

  function dp(i, j) {
    if (i === m && j === n) return true;
    const key = i * (n + 1) + j;
    if (seen[key]) return memo[key] === 1;
    seen[key] = 1;
    let ok = false;
    if (i < m && segsA[i] === "**") {
      ok = dp(i + 1, j) || (j < n && dp(i, j + 1));
    } else if (j < n && segsB[j] === "**") {
      ok = dp(i, j + 1) || (i < m && dp(i + 1, j));
    } else if (i < m && j < n && segmentsCanMatch(segsA[i], segsB[j])) {
      ok = dp(i + 1, j + 1);
    }
    memo[key] = ok ? 1 : 0;
    return ok;
  }

  return dp(0, 0);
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
