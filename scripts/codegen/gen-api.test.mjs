import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { generateAll } from "./gen-api.mjs";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "../..");

test("gen-api --check matches repo generated artifacts byte-for-byte with full coverage", () => {
  const res = generateAll(repoRoot, { check: true });
  assert.equal(res.ok, true, JSON.stringify(res.diffs, null, 2));
  assert.equal(res.stats.paths, 41);
  assert.equal(res.stats.operations, 49);
  assert.equal(res.stats.schemas, 98);
  assert.equal(res.stats.files.length, 5);

  const expectedHeader =
    "DO NOT EDIT - generated from docs/openapi.yaml by node scripts/codegen/gen-api.mjs";
  for (const rel of res.stats.files) {
    const content = fs.readFileSync(path.join(repoRoot, rel), "utf8");
    assert.ok(content.includes(expectedHeader), `missing header in ${rel}`);
  }

  const schemaTs = fs.readFileSync(path.join(repoRoot, "web/src/api/generated/schema.ts"), "utf8");
  const exportedTypes = (schemaTs.match(/^export type /gm) || []).length;
  assert.equal(exportedTypes, 98);

  const clientTs = fs.readFileSync(path.join(repoRoot, "web/src/api/generated/client.ts"), "utf8");
  assert.match(clientTs, /export interface OpenApiOperations/);
  assert.match(clientTs, /export function createOpenApiClient/);

  const contractJava = fs.readFileSync(
    path.join(repoRoot, "backend/app/src/main/java/cn/campusbike/generated/OpenApiContract.java"),
    "utf8",
  );
  assert.match(contractJava, /PATH_COUNT = 41;/);
  assert.match(contractJava, /OPERATION_COUNT = 49;/);
  assert.match(contractJava, /SCHEMA_COUNT = 98;/);
});
