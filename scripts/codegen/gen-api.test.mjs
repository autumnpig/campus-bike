import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { exportOpenApiIr, generateAll } from "./gen-api.mjs";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "../..");

test("gen-api --check matches live OpenAPI IR and repo generated artifacts byte-for-byte", () => {
  const irPath = path.join(repoRoot, ".work", "openapi-ir-test.json");
  const ir = exportOpenApiIr(repoRoot, irPath);
  const expectedPaths = Object.keys(ir.paths || {}).sort();
  const expectedSchemas = Object.keys(ir.components?.schemas || {}).sort();
  const expectedOps = [];
  for (const p of expectedPaths) {
    for (const method of ["get", "post", "put", "patch", "delete", "head", "options"]) {
      if (ir.paths[p]?.[method]?.operationId) {
        expectedOps.push(ir.paths[p][method].operationId);
      }
    }
  }
  expectedOps.sort();

  const res = generateAll(repoRoot, { check: true });
  assert.equal(res.ok, true, JSON.stringify(res.diffs, null, 2));
  assert.equal(res.stats.paths, expectedPaths.length);
  assert.equal(res.stats.operations, expectedOps.length);
  assert.equal(res.stats.schemas, expectedSchemas.length);

  const expectedHeader =
    "DO NOT EDIT - generated from docs/openapi.yaml by node scripts/codegen/gen-api.mjs";
  for (const rel of res.stats.files) {
    const content = fs.readFileSync(path.join(repoRoot, rel), "utf8");
    assert.ok(content.includes(expectedHeader), `missing header in ${rel}`);
  }

  const schemaTs = fs.readFileSync(path.join(repoRoot, "web/src/api/generated/schema.ts"), "utf8");
  for (const sName of expectedSchemas) {
    assert.match(schemaTs, new RegExp(`^export type ${sName} =`, "m"));
  }

  const clientTs = fs.readFileSync(path.join(repoRoot, "web/src/api/generated/client.ts"), "utf8");
  for (const opId of expectedOps) {
    assert.match(clientTs, new RegExp(`\\b${opId}:\\s*\\{`));
  }
  assert.match(clientTs, /csrfTokenProvider/);
  assert.match(clientTs, /OpenApiCallArgs/);
  // login requires body
  assert.match(clientTs, /login:[\s\S]*?body:\s*\{/);

  const pathsJava = fs.readFileSync(
    path.join(repoRoot, "backend/app/src/main/java/cn/campusbike/generated/OpenApiPaths.java"),
    "utf8",
  );
  for (const p of expectedPaths) {
    assert.ok(pathsJava.includes(`"${p}"`), `missing path ${p} in OpenApiPaths.java`);
  }

  const contractJava = fs.readFileSync(
    path.join(repoRoot, "backend/app/src/main/java/cn/campusbike/generated/OpenApiContract.java"),
    "utf8",
  );
  assert.match(contractJava, new RegExp(`PATH_COUNT = ${expectedPaths.length};`));
  assert.match(contractJava, new RegExp(`OPERATION_COUNT = ${expectedOps.length};`));
  assert.match(contractJava, new RegExp(`SCHEMA_COUNT = ${expectedSchemas.length};`));
});
