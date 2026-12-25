import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { planL0Checks, runL0Gate } from "./l0-gate.mjs";
import {
  checkAllowedPaths,
  checkArchSlot,
  checkMarkdownQuality,
  checkOfflineWeb,
  checkOpenApiCoverage,
  checkSecrets,
  checkSqlInjection,
  getChangedFiles,
  runVerifyFast,
} from "./verify-fast.mjs";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "../..");
const fixtureRoot = path.join(repoRoot, ".work", "verify-fast-test-fixtures");

function withTempFixture(name, setupFn, runFn) {
  const dir = path.join(fixtureRoot, name);
  fs.rmSync(dir, { recursive: true, force: true });
  fs.mkdirSync(dir, { recursive: true });
  try {
    setupFn(dir);
    runFn(dir);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

test("checkAllowedPaths passes in-scope files and blocks out-of-scope edits", () => {
  const ok = checkAllowedPaths(repoRoot, ["scripts/dag/**", "tasks/**"], {
    changedFiles: ["scripts/dag/engine.mjs", "tasks/E01-dag-engine.json"],
  });
  assert.equal(ok.ok, true);

  const bad = checkAllowedPaths(repoRoot, ["scripts/dag/**"], {
    changedFiles: ["scripts/dag/engine.mjs", "backend/app/Foo.java"],
  });
  assert.equal(bad.ok, false);
  assert.equal(bad.issues.length, 1);
  assert.match(bad.issues[0].message, /越界修改/);

  // Literal backslash in POSIX filename MUST NOT be folded to '/'
  const backslash = checkAllowedPaths(repoRoot, ["scripts/dag/**"], {
    changedFiles: ["scripts/dag\\engine.mjs"],
  });
  assert.equal(backslash.ok, false);
  assert.equal(backslash.issues.length, 1);
});

test("checkSqlInjection flags MyBatis ${...} and ignores @Value placeholders", () => {
  withTempFixture(
    "sql",
    (dir) => {
      fs.writeFileSync(
        path.join(dir, "BadMapper.xml"),
        `<select id="find">SELECT * FROM station WHERE name = '\${name}'</select>\n`,
        "utf8",
      );
      fs.writeFileSync(
        path.join(dir, "GoodService.java"),
        `public class GoodService {\n  @Value("\${campus.max}") int max;\n}\n`,
        "utf8",
      );
      fs.mkdirSync(path.join(dir, "persistence"), { recursive: true });
      fs.writeFileSync(
        path.join(dir, "persistence", "BadRepo.java"),
        `public class BadRepo { @Select("SELECT * FROM t ORDER BY \${col}") String q(); }\n`,
        "utf8",
      );
    },
    (dir) => {
      const res = checkSqlInjection(dir, {
        files: ["BadMapper.xml", "GoodService.java", "persistence/BadRepo.java"],
      });
      assert.equal(res.ok, false);
      assert.equal(res.issues.length, 2);
    },
  );
});

test("checkMarkdownQuality catches broken relative links, mismatched tables, and bad Mermaid", () => {
  withTempFixture(
    "md",
    (dir) => {
      fs.writeFileSync(
        path.join(dir, "bad.md"),
        [
          "# Title",
          "",
          "Broken [link](missing-file.md)",
          "",
          "| A | B |",
          "|---|---|",
          "| 1 | 2 | 3 |",
          "",
          "```mermaid",
          "unsupportedChart",
          "  A --> B",
          "```",
          "",
        ].join("\n"),
        "utf8",
      );
      fs.writeFileSync(path.join(dir, "target.md"), "# OK Heading\n", "utf8");
      fs.writeFileSync(
        path.join(dir, "good.md"),
        [
          "# Good",
          "",
          "Valid [link](target.md#ok-heading)",
          "",
          "| A | B |",
          "|---|---|",
          "| 1 | 2 |",
          "",
          "```mermaid",
          "flowchart LR",
          "  A --> B",
          "```",
          "",
        ].join("\n"),
        "utf8",
      );
    },
    (dir) => {
      const bad = checkMarkdownQuality(dir, { files: ["bad.md"] });
      assert.equal(bad.ok, false);
      assert.equal(bad.issues.filter((i) => i.severity === "error").length, 3);

      const good = checkMarkdownQuality(dir, { files: ["good.md"] });
      assert.equal(good.ok, true);
    },
  );
});

test("checkSecrets detects private keys, tokens, and hardcoded CAMPUS_ADMIN_PASSWORD", () => {
  const diffWithLeak = [
    "+const token = 'ghp_123456789012345678901234567890123456';",
    "+CAMPUS_ADMIN_PASSWORD=super_secret_plain_value",
    "-CAMPUS_ADMIN_PASSWORD=old_deleted_value",
  ].join("\n");
  const bad = checkSecrets(repoRoot, { diffText: diffWithLeak, changedFiles: [] });
  assert.equal(bad.ok, false);
  assert.equal(bad.issues.length, 2);

  const clean = checkSecrets(repoRoot, {
    diffText: "+CAMPUS_ADMIN_PASSWORD=${CAMPUS_ADMIN_PASSWORD}\n+const ok = 1;",
    changedFiles: [],
  });
  assert.equal(clean.ok, true);
});

test("checkOfflineWeb allows localhost and SVG namespaces, blocks external CDNs", () => {
  withTempFixture(
    "offline",
    (dir) => {
      fs.writeFileSync(
        path.join(dir, "index.html"),
        `<link href="https://fonts.googleapis.com/css2?family=Inter" rel="stylesheet" />\n`,
        "utf8",
      );
      fs.writeFileSync(
        path.join(dir, "ok.ts"),
        `const api = "http://127.0.0.1:8080/api/v1";\nconst ns = "http://www.w3.org/2000/svg";\n`,
        "utf8",
      );
    },
    (dir) => {
      const bad = checkOfflineWeb(dir, { files: ["index.html"] });
      assert.equal(bad.ok, false);
      assert.equal(bad.issues.length, 1);

      const ok = checkOfflineWeb(dir, { files: ["ok.ts"] });
      assert.equal(ok.ok, true);
    },
  );
});

test("checkOpenApiCoverage passes on real campus-bike repo", () => {
  const res = checkOpenApiCoverage(repoRoot);
  assert.equal(res.stats.specPaths, 41);
  assert.equal(res.ok, true, JSON.stringify(res.issues, null, 2));
});

test("planL0Checks routes docs, web, and backend changes accurately", () => {
  const docsPlan = planL0Checks(["README.md", "docs/PRD.md"]);
  assert.deepEqual(docsPlan.categories, ["docs"]);
  assert.equal(docsPlan.commands.length, 1);

  const webPlan = planL0Checks(["web/src/CampusBikeApp.vue"], { repoRoot });
  assert.deepEqual(webPlan.categories, ["web"]);
  assert.ok(webPlan.commands.some((c) => c.name === "web-l0" && c.cmd.includes("scripts/web-l0.mjs")));

  const backendPlan = planL0Checks(["backend/planner/src/main/java/Foo.java"]);
  assert.deepEqual(backendPlan.categories, ["backend"]);
  assert.ok(backendPlan.commands.some((c) => c.cmd.includes("-pl planner")));

  const dry = runL0Gate({ repoRoot, changedFiles: ["README.md"], dryRun: true });
  assert.equal(dry.ok, true);
  assert.equal(dry.dryRun, true);
});

test("checkArchSlot passes on real repo and blocks Controller->persistence and planner->Spring", () => {
  const real = checkArchSlot(repoRoot, { changedFiles: [] });
  assert.equal(real.ok, true, JSON.stringify(real.issues, null, 2));
  assert.ok(real.stats.controllerCount >= 16);
  assert.ok(real.stats.plannerFileCount >= 10);

  withTempFixture(
    "arch",
    (dir) => {
      fs.writeFileSync(
        path.join(dir, "BadController.java"),
        [
          "package cn.campusbike.demo.api;",
          "import cn.campusbike.demo.persistence.DemoMapper;",
          "public class BadController {",
          "  private final DemoMapper mapper;",
          "}",
        ].join("\n"),
        "utf8",
      );
      fs.writeFileSync(
        path.join(dir, "BadPlanner.java"),
        [
          "package cn.campusbike.planner.schedule;",
          "import org.springframework.stereotype.Component;",
          "import cn.campusbike.inventory.InventoryService;",
          "public class BadPlanner {",
          "  long now() { return System.currentTimeMillis(); }",
          "}",
        ].join("\n"),
        "utf8",
      );
    },
    (dir) => {
      const bad = checkArchSlot(dir, {
        controllerFiles: ["BadController.java"],
        plannerFiles: ["BadPlanner.java"],
        changedFiles: ["web/src/api/generated/schema.ts"],
      });
      assert.equal(bad.ok, false);
      const errors = bad.issues.filter((i) => i.severity === "error");
      const warnings = bad.issues.filter((i) => i.severity === "warning");
      assert.ok(errors.length >= 4, `expected >=4 arch errors, got ${JSON.stringify(errors)}`);
      assert.equal(warnings.length, 1);
      assert.match(warnings[0].message, /gen-api\.mjs --check/);
    },
  );
});

test("runVerifyFast includes default-on arch-check and returns timing metrics", () => {
  const report = runVerifyFast({
    repoRoot,
    checks: ["sql-injection", "offline-check"],
    withArch: true,
    changedFiles: [],
  });
  assert.equal(report.ok, true);
  assert.equal(report.results.length, 3);
  assert.equal(report.results[2].name, "arch-check");
  assert.equal(typeof report.totalMs, "number");
});

test("regression: getChangedFiles reports both rename paths and throws on bad baseRef", () => {
  withTempFixture(
    "git-rename",
    (dir) => {
      spawnSync("git", ["init"], { cwd: dir });
      spawnSync("git", ["config", "user.email", "test@example.com"], { cwd: dir });
      spawnSync("git", ["config", "user.name", "Test"], { cwd: dir });
      fs.writeFileSync(path.join(dir, "old.txt"), "hello world\n", "utf8");
      spawnSync("git", ["add", "old.txt"], { cwd: dir });
      spawnSync("git", ["commit", "-m", "init"], { cwd: dir });
      spawnSync("git", ["mv", "old.txt", "new.txt"], { cwd: dir });
      spawnSync("git", ["commit", "-m", "rename"], { cwd: dir });
    },
    (dir) => {
      const files = getChangedFiles(dir, "HEAD~1");
      assert.deepEqual(files.sort(), ["new.txt", "old.txt"]);
      assert.throws(() => getChangedFiles(dir, "nonexistent_ref_xyz"), /git diff/);
    },
  );
});

test("regression: checkSqlInjection catches multi-line text blocks and checkArchSlot flags java.net", () => {
  withTempFixture(
    "sql-multiline-arch",
    (dir) => {
      fs.writeFileSync(
        path.join(dir, "MultiSql.java"),
        [
          "class MultiSql {",
          '  String q = """',
          "    SELECT * FROM station",
          "    WHERE code = '${code}'",
          '  """;',
          "}",
        ].join("\n"),
        "utf8",
      );
      fs.writeFileSync(
        path.join(dir, "NetPlanner.java"),
        [
          "package cn.campusbike.planner.schedule;",
          "import java.net.http.HttpClient;",
          "public class NetPlanner {}",
        ].join("\n"),
        "utf8",
      );
    },
    (dir) => {
      const sql = checkSqlInjection(dir, { files: ["MultiSql.java"] });
      assert.equal(sql.ok, false);
      assert.equal(sql.issues.length, 1);

      const arch = checkArchSlot(dir, { controllerFiles: [], plannerFiles: ["NetPlanner.java"] });
      assert.equal(arch.ok, false);
      assert.ok(arch.issues.some((i) => i.message.includes("java.net")));
    },
  );
});
