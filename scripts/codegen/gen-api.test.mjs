import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { checkIrDependencies, exportOpenApiIr, generateAll } from "./gen-api.mjs";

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
  assert.match(clientTs, /OpenApiCallTuple/);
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

test("regression: checkIrDependencies detects missing JARs in empty m2 directory", () => {
  const emptyM2 = path.join(repoRoot, ".work", "empty-m2-test");
  fs.rmSync(emptyM2, { recursive: true, force: true });
  fs.mkdirSync(emptyM2, { recursive: true });
  try {
    const res = checkIrDependencies(emptyM2);
    assert.equal(res.ok, false);
    assert.equal(res.missing.length, 5);
  } finally {
    fs.rmSync(emptyM2, { recursive: true, force: true });
  }
  const real = checkIrDependencies();
  assert.equal(real.ok, true);
  assert.equal(real.found.length, 5);
});

test("regression: generated client enforces required body and CSRF token at runtime", async () => {
  const clientPath = path.join(repoRoot, "web/src/api/generated/client.ts");
  const mod = await import(`file://${clientPath}`);
  let called = false;
  const fetcher = async () => {
    called = true;
    return { code: 0 };
  };
  const client = mod.createOpenApiClient(fetcher);
  await assert.rejects(() => client.call("login"), /Missing required request body/);
  await assert.rejects(
    () => client.call("login", { body: { username: "admin", password: "x" } }),
    /Missing X-CSRF-TOKEN/,
  );
  assert.equal(called, false);

  const clientWithToken = mod.createOpenApiClient(fetcher, {
    csrfTokenProvider: () => "tok-123",
  });
  await clientWithToken.call("login", { body: { username: "admin", password: "x" } });
  assert.equal(called, true);

  let fetcherModeCalled = false;
  const fetcherModeClient = mod.createOpenApiClient(
    async () => {
      fetcherModeCalled = true;
      return { code: 0 };
    },
    { csrfHandling: "fetcher" },
  );
  await fetcherModeClient.call("login", { body: { username: "admin", password: "x" } });
  assert.equal(fetcherModeCalled, true);
});
