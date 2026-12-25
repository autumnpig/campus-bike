#!/usr/bin/env node
/**
 * 前端 L0 秒级变更门禁（Node 24 ESM，零外部依赖）。
 *
 * 用法：
 *   node scripts/web-l0.mjs
 *   node scripts/web-l0.mjs --base origin/main
 *   node scripts/web-l0.mjs --files web/src/router/registry.ts,web/src/AdminLayout.vue
 *   node scripts/web-l0.mjs --with-typecheck
 */

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";

const REPO_ROOT = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  "..",
);
const WEB_DIR = path.join(REPO_ROOT, "web");
const BIN_DIR = path.join(WEB_DIR, "node_modules", ".bin");

const CHECK_EXT_RE = /\.(?:ts|vue|js|css)$/i;
const LINT_EXT_RE = /\.(?:ts|vue|js)$/i;
const IGNORED_SEGMENTS = [
  "web/node_modules/",
  "web/dist/",
  "web/coverage/",
  "web/playwright-report/",
  "web/test-results/",
];

function formatMs(ms) {
  return `${ms.toFixed(1)} ms`;
}

function parseArgs(argv) {
  const options = {
    base: null,
    files: null,
    withTypecheck: false,
    help: false,
  };

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--help" || arg === "-h") {
      options.help = true;
    } else if (arg === "--with-typecheck") {
      options.withTypecheck = true;
    } else if (arg === "--base") {
      const value = argv[++i];
      if (!value) {
        throw new Error("参数 --base 缺少 <ref> 值");
      }
      options.base = value;
    } else if (arg.startsWith("--base=")) {
      const value = arg.slice("--base=".length);
      if (!value) {
        throw new Error("参数 --base 缺少 <ref> 值");
      }
      options.base = value;
    } else if (arg === "--files") {
      const value = argv[++i];
      if (!value) {
        throw new Error("参数 --files 缺少文件列表");
      }
      options.files = [
        ...(options.files ?? []),
        ...value
          .split(",")
          .map((item) => item.trim())
          .filter(Boolean),
      ];
    } else if (arg.startsWith("--files=")) {
      const value = arg.slice("--files=".length);
      options.files = [
        ...(options.files ?? []),
        ...value
          .split(",")
          .map((item) => item.trim())
          .filter(Boolean),
      ];
    } else {
      throw new Error(`未知参数：${arg}（使用 --help 查看用法）`);
    }
  }

  return options;
}

function runGit(args) {
  const result = spawnSync("git", args, {
    cwd: REPO_ROOT,
    encoding: "utf8",
  });
  if (result.status !== 0) {
    const detail = (result.stderr || result.stdout || "").trim();
    throw new Error(`git ${args.join(" ")} 失败：${detail}`);
  }
  return result.stdout
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);
}

function collectCandidateFiles(options) {
  if (options.files !== null) {
    return options.files;
  }

  const collected = new Set();
  if (options.base) {
    for (const file of runGit(["diff", "--name-only", options.base])) {
      collected.add(file);
    }
  } else {
    for (const file of runGit(["diff", "--name-only"])) {
      collected.add(file);
    }
    for (const file of runGit(["diff", "--cached", "--name-only"])) {
      collected.add(file);
    }
  }
  for (const file of runGit(["ls-files", "--others", "--exclude-standard"])) {
    collected.add(file);
  }
  return [...collected];
}

function normalizeToWebRelative(rawPath) {
  const posix = rawPath.replace(/\\/g, "/").replace(/^\.\//, "");
  if (!posix.startsWith("web/")) {
    return null;
  }
  if (IGNORED_SEGMENTS.some((prefix) => posix.startsWith(prefix))) {
    return null;
  }
  if (!CHECK_EXT_RE.test(posix)) {
    return null;
  }
  const absPath = path.join(REPO_ROOT, posix);
  if (!fs.existsSync(absPath) || !fs.statSync(absPath).isFile()) {
    return null;
  }
  return posix.slice("web/".length);
}

function resolveBin(name) {
  const binPath = path.join(BIN_DIR, name);
  if (!fs.existsSync(binPath)) {
    throw new Error(`未找到本地可执行文件：${binPath}（请先准备 web/node_modules）`);
  }
  return binPath;
}

function runStep(label, binName, args) {
  const t0 = performance.now();
  const result = spawnSync(resolveBin(binName), args, {
    cwd: WEB_DIR,
    stdio: "inherit",
  });
  const elapsed = performance.now() - t0;
  const ok = result.status === 0;
  console.log(`[web-l0] ${ok ? "PASS" : "FAIL"} ${label} (${formatMs(elapsed)})`);
  return { label, ok, elapsed, status: result.status ?? 1 };
}

function printHelp() {
  console.log(
    [
      "前端 L0 秒级变更门禁（web-l0）",
      "",
      "用法：",
      "  node scripts/web-l0.mjs [--base <ref>] [--files <f1,f2>] [--with-typecheck]",
      "",
      "选项：",
      "  --base <ref>       相对指定 git 引用筛选 web/ 变更（含工作区未追踪文件）",
      "  --files <f1,f2>    显式指定逗号分隔的仓库相对路径",
      "  --with-typecheck   额外执行 vue-tsc --noEmit 全量类型检查",
      "  --help, -h         显示帮助",
    ].join("\n"),
  );
}

function main() {
  const totalStart = performance.now();
  const options = parseArgs(process.argv.slice(2));
  if (options.help) {
    printHelp();
    return;
  }

  const scanStart = performance.now();
  const rawFiles = collectCandidateFiles(options);
  const webFiles = [
    ...new Set(rawFiles.map(normalizeToWebRelative).filter(Boolean)),
  ].sort();
  const scanMs = performance.now() - scanStart;

  if (webFiles.length === 0) {
    const totalMs = performance.now() - totalStart;
    console.log(
      `[web-l0] SKIP 无 web/ 目标文件变更（.ts/.vue/.js/.css），扫描 ${formatMs(scanMs)}，总计 ${formatMs(totalMs)}`,
    );
    return;
  }

  const lintFiles = webFiles.filter((file) => LINT_EXT_RE.test(file));
  const testTargetFiles = lintFiles.filter((file) => file.startsWith("src/"));

  console.log(
    `[web-l0] 检测到 ${webFiles.length} 个变更文件（扫描 ${formatMs(scanMs)}）：${webFiles.join(", ")}`,
  );

  const results = [];
  if (lintFiles.length > 0) {
    results.push(runStep("eslint", "eslint", lintFiles));
  } else {
    console.log("[web-l0] SKIP eslint (0.0 ms) — 无 .ts/.vue/.js 变更");
  }

  results.push(runStep("prettier", "prettier", ["--check", ...webFiles]));

  if (testTargetFiles.length > 0) {
    results.push(
      runStep("vitest related", "vitest", [
        "related",
        ...testTargetFiles,
        "--run",
        "--passWithNoTests",
      ]),
    );
  } else {
    console.log("[web-l0] SKIP vitest related (0.0 ms) — 无 src/ 代码变更");
  }

  if (options.withTypecheck) {
    results.push(runStep("typecheck", "vue-tsc", ["--noEmit"]));
  }

  const totalMs = performance.now() - totalStart;
  const failed = results.filter((item) => !item.ok);
  console.log(
    `[web-l0] 总结：${results.length - failed.length}/${results.length} 通过，总耗时 ${formatMs(totalMs)}`,
  );
  if (failed.length > 0) {
    process.exitCode = 1;
  }
}

try {
  main();
} catch (error) {
  console.error(
    `[web-l0] ERROR ${error instanceof Error ? error.message : String(error)}`,
  );
  process.exitCode = 1;
}
