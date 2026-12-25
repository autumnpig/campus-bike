import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { findTaskById } from "../dag/task-loader.mjs";
import {
  buildContextPack,
  readSourceSnippet,
  sliceDatabaseMd,
  sliceOpenApi,
} from "./build.mjs";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "../..");

test("sliceOpenApi extracts only matching paths and recursive $ref closure", () => {
  const sample = `openapi: 3.0.3
paths:
  /api/v1/alpha:
    get:
      responses:
        "200":
          $ref: "#/components/responses/AlphaOk"
  /api/v1/beta:
    get:
      responses:
        "200":
          $ref: "#/components/responses/BetaOk"
components:
  responses:
    AlphaOk:
      description: ok
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/AlphaItem"
    BetaOk:
      description: should NOT be included
  schemas:
    AlphaItem:
      type: object
      properties:
        meta:
          $ref: "#/components/schemas/SharedMeta"
    SharedMeta:
      type: object
      properties:
        id:
          type: string
    UnrelatedSchema:
      type: object
`;
  const res = sliceOpenApi(sample, ["/api/v1/alpha"]);
  assert.deepEqual(res.matchedPaths, ["/api/v1/alpha"]);
  assert.deepEqual(res.missingRefs, []);
  assert.ok(res.componentKeys.includes("responses/AlphaOk"));
  assert.ok(res.componentKeys.includes("schemas/AlphaItem"));
  assert.ok(res.componentKeys.includes("schemas/SharedMeta"));
  assert.ok(!res.componentKeys.includes("responses/BetaOk"));
  assert.ok(!res.componentKeys.includes("schemas/UnrelatedSchema"));
  assert.ok(!res.yaml.includes("UnrelatedSchema"));
});

test("sliceDatabaseMd extracts only requested table sections", () => {
  const dbPath = path.join(repoRoot, "docs", "DATABASE.md");
  const dbText = fs.readFileSync(dbPath, "utf8");
  const res = sliceDatabaseMd(dbText, ["dispatch_task", "station_inventory"]);
  assert.equal(res.matchedTables.length, 2);
  assert.match(res.markdown, /dispatch_task/);
  assert.match(res.markdown, /station_inventory/);
  assert.ok(!res.markdown.includes("### 4.1 admin_account"));
});

test("readSourceSnippet truncates oversized files with line numbers and signatures", () => {
  const snippet = readSourceSnippet(repoRoot, "scripts/context-pack/build.mjs", {
    maxLines: 60,
    maxChars: 1500,
  });
  assert.equal(snippet.exists, true);
  assert.equal(snippet.truncated, true);
  assert.match(snippet.content, /TRUNCATED/);
  assert.match(snippet.content, /Signatures/);
  assert.ok(snippet.signatures.length > 0);
});

test("buildContextPack on real E01 achieves significant compression ratio", () => {
  const task = findTaskById(path.join(repoRoot, "tasks"), "E01");
  const { pack, markdown } = buildContextPack(task, { repoRoot });
  assert.equal(pack.task.id, "E01");
  assert.ok(pack.openapi.matchedPaths.length >= 2);
  assert.ok(pack.openapi.componentCount > 0);
  assert.equal(pack.database.matchedTables.length, 2);
  assert.ok(pack.metrics.compressionRatio < 0.6, `expected compression < 60%, got ${pack.metrics.compressionRatio}`);
  assert.match(markdown, /allowedPaths/);
  assert.match(markdown, /verifyCmd/);
  // Local artifact absolute path recorded when present
  const report = pack.localArtifacts.find((a) => a.path === ".work/acceptance-report.md");
  assert.ok(report);
  assert.ok(path.isAbsolute(report.absPath));
  console.log(
    `[bench] Context Pack E01: ${pack.metrics.outputBytes}B / ${pack.metrics.outputLines}L vs ${pack.metrics.baselineDocsBytes}B / ${pack.metrics.baselineDocsLines}L (saved ${pack.metrics.bytesSavedPct}%, ${pack.metrics.durationMs}ms)`,
  );
});

test("regression: sliceOpenApi supports quoted keys and explicitly reports missingPaths/missingTables", () => {
  const yaml = `openapi: 3.0.3
paths:
  "/api/v1/quoted":
    get:
      responses:
        "200":
          description: ok
components:
  schemas: {}
`;
  const api = sliceOpenApi(yaml, ["/api/v1/quoted", "/api/v1/does-not-exist"]);
  assert.deepEqual(api.matchedPaths, ["/api/v1/quoted"]);
  assert.deepEqual(api.missingPaths, ["/api/v1/does-not-exist"]);

  const db = sliceDatabaseMd("### 4.1 real_table\n| c | t |\n", ["real_table", "ghost_table"]);
  assert.equal(db.matchedTables.length, 1);
  assert.deepEqual(db.missingTables, ["ghost_table"]);
});
