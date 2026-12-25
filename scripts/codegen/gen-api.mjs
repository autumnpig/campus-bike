#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";

const HEADER_COMMENT =
  "DO NOT EDIT - generated from docs/openapi.yaml by node scripts/codegen/gen-api.mjs";
const TEMURIN_21_HOME = "/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home";
const HTTP_METHODS = ["get", "post", "put", "patch", "delete", "head", "options"];

function compareVersions(a, b) {
  const pa = a.split(/[.-]/).map((x) => (/^\d+$/.test(x) ? Number(x) : x));
  const pb = b.split(/[.-]/).map((x) => (/^\d+$/.test(x) ? Number(x) : x));
  for (let i = 0; i < Math.max(pa.length, pb.length); i += 1) {
    const va = pa[i] ?? 0;
    const vb = pb[i] ?? 0;
    if (typeof va === "number" && typeof vb === "number" && va !== vb) return va - vb;
    const cmp = String(va).localeCompare(String(vb));
    if (cmp !== 0) return cmp;
  }
  return 0;
}

function findLatestJar(m2Root, relGroupArtifact, artifactName, preferredPrefixes = []) {
  const base = path.join(m2Root, relGroupArtifact);
  if (!fs.existsSync(base)) return null;
  const versions = fs
    .readdirSync(base, { withFileTypes: true })
    .filter((d) => d.isDirectory())
    .map((d) => d.name)
    .filter((v) => fs.existsSync(path.join(base, v, `${artifactName}-${v}.jar`)));
  if (versions.length === 0) return null;
  for (const pref of preferredPrefixes) {
    const matched = versions.filter((v) => v.startsWith(pref)).sort(compareVersions);
    if (matched.length > 0) {
      const v = matched[matched.length - 1];
      return path.join(base, v, `${artifactName}-${v}.jar`);
    }
  }
  versions.sort(compareVersions);
  const v = versions[versions.length - 1];
  return path.join(base, v, `${artifactName}-${v}.jar`);
}

function resolveJavaBin() {
  const candidates = [];
  if (process.env.JAVA_HOME) candidates.push(path.join(process.env.JAVA_HOME, "bin", "java"));
  if (fs.existsSync(TEMURIN_21_HOME)) candidates.push(path.join(TEMURIN_21_HOME, "bin", "java"));
  candidates.push("java");
  for (const bin of candidates) {
    const res = spawnSync(bin, ["-version"], { encoding: "utf8" });
    if (res.status === 0) return bin;
  }
  throw new Error("未找到可用的 Java 21 运行时，请设置 JAVA_HOME 或安装 Temurin 21。");
}

const REQUIRED_IR_JARS = [
  { groupPath: "com/fasterxml/jackson/dataformat/jackson-dataformat-yaml", artifact: "jackson-dataformat-yaml", prefs: ["2.2", "2.1"] },
  { groupPath: "com/fasterxml/jackson/core/jackson-databind", artifact: "jackson-databind", prefs: ["2.2", "2.1"] },
  { groupPath: "com/fasterxml/jackson/core/jackson-core", artifact: "jackson-core", prefs: ["2.2", "2.1"] },
  { groupPath: "com/fasterxml/jackson/core/jackson-annotations", artifact: "jackson-annotations", prefs: ["2.2", "2.1"] },
  { groupPath: "org/yaml/snakeyaml", artifact: "snakeyaml", prefs: ["2."] },
];

export function checkIrDependencies(m2Root = process.env.M2_REPO || path.join(os.homedir(), ".m2", "repository")) {
  const found = [];
  const missing = [];
  for (const spec of REQUIRED_IR_JARS) {
    const jar = findLatestJar(m2Root, spec.groupPath, spec.artifact, spec.prefs);
    if (jar && fs.existsSync(jar)) {
      found.push(jar);
    } else {
      missing.push(`${spec.groupPath}/${spec.artifact}`);
    }
  }
  return { ok: missing.length === 0, m2Root, found, missing };
}

export function exportOpenApiIr(repoRoot, irPath) {
  const deps = checkIrDependencies();
  if (!deps.ok) {
    throw new Error(
      `~/.m2/repository 缺少离线 OpenAPI 解析所需 JAR: ${deps.missing.join(", ")}。请先离线预热或运行 backend 构建。`,
    );
  }
  const javaBin = resolveJavaBin();
  const exporter = path.join(repoRoot, "scripts", "codegen", "OpenApiIrExporter.java");
  const specPath = path.join(repoRoot, "docs", "openapi.yaml");
  const cp = deps.found.join(path.delimiter);
  fs.mkdirSync(path.dirname(irPath), { recursive: true });
  const res = spawnSync(javaBin, ["-cp", cp, exporter, specPath, irPath], {
    cwd: repoRoot,
    encoding: "utf8",
  });
  if (res.status !== 0) {
    throw new Error(`OpenApiIrExporter 执行失败 (exit=${res.status}):\n${res.stderr || res.stdout}`);
  }
  return JSON.parse(fs.readFileSync(irPath, "utf8"));
}

function refToTypeName(ref) {
  const m = String(ref || "").match(/^#\/components\/schemas\/(.+)$/);
  return m ? m[1] : "unknown";
}

function escapeTsProp(name) {
  return /^[A-Za-z_$][A-Za-z0-9_$]*$/.test(name) ? name : JSON.stringify(name);
}

function toTsLiteral(val) {
  if (typeof val === "string") return JSON.stringify(val);
  if (typeof val === "number" || typeof val === "boolean") return String(val);
  if (val === null) return "null";
  return JSON.stringify(val);
}

function resolveRef(ir, ref) {
  const m = String(ref || "").match(/^#\/components\/([^/]+)\/(.+)$/);
  if (!m) return null;
  return ir.components?.[m[1]]?.[m[2]] ?? null;
}

function formatTsUnion(members, prefixLen, itemIndent) {
  const inline = members.join(" | ");
  if (prefixLen + inline.length + 1 <= 80) {
    return inline;
  }
  const pad = " ".repeat(itemIndent);
  if (itemIndent + inline.length + 1 <= 80) {
    return `\n${pad}${inline}`;
  }
  return `\n${members.map((m) => `${pad}| ${m}`).join("\n")}`;
}

function schemaToTs(schema, indent = 0, depth = 0, prefixLen = 0) {
  if (!schema || typeof schema !== "object") return "unknown";
  if (depth > 8) return "unknown";
  if (schema.$ref) {
    return refToTypeName(schema.$ref);
  }

  let base;
  if (Array.isArray(schema.enum) && schema.enum.length > 0) {
    const members = schema.enum.map(toTsLiteral);
    if (schema.nullable && !members.includes("null")) members.push("null");
    return formatTsUnion(members, prefixLen, indent + 2);
  } else if (Array.isArray(schema.allOf) && schema.allOf.length > 0) {
    base = schema.allOf.map((s) => wrapIntersectionMember(schemaToTs(s, indent, depth + 1))).join(" & ");
  } else if (Array.isArray(schema.oneOf) && schema.oneOf.length > 0) {
    base = schema.oneOf.map((s) => schemaToTs(s, indent, depth + 1)).join(" | ");
  } else if (Array.isArray(schema.anyOf) && schema.anyOf.length > 0) {
    base = schema.anyOf.map((s) => schemaToTs(s, indent, depth + 1)).join(" | ");
  } else if (schema.type === "string") {
    base = "string";
  } else if (schema.type === "integer" || schema.type === "number") {
    base = "number";
  } else if (schema.type === "boolean") {
    base = "boolean";
  } else if (schema.type === "null") {
    base = "null";
  } else if (schema.type === "array") {
    const itemType = schemaToTs(schema.items, indent, depth + 1);
    base = itemType.includes(" ") ? `Array<${itemType}>` : `${itemType}[]`;
  } else if (schema.type === "object" || schema.properties || schema.additionalProperties !== undefined) {
    const props = schema.properties || {};
    const propNames = Object.keys(props);
    const requiredSet = new Set(Array.isArray(schema.required) ? schema.required : []);
    if (propNames.length === 0) {
      if (schema.additionalProperties && typeof schema.additionalProperties === "object") {
        base = `Record<string, ${schemaToTs(schema.additionalProperties, indent, depth + 1)}>`;
      } else if (schema.additionalProperties === true) {
        base = "Record<string, unknown>";
      } else {
        base = "Record<string, never>";
      }
    } else {
      const pad = " ".repeat(indent + 2);
      const closePad = " ".repeat(indent);
      const lines = propNames.map((name) => {
        const opt = requiredSet.has(name) ? "" : "?";
        const propPrefix = `${pad}${escapeTsProp(name)}${opt}:`;
        const tsType = schemaToTs(props[name], indent + 2, depth + 1, propPrefix.length + 1);
        return tsType.startsWith("\n") ? `${propPrefix}${tsType};` : `${propPrefix} ${tsType};`;
      });
      if (schema.additionalProperties && typeof schema.additionalProperties === "object") {
        lines.push(
          `${pad}[key: string]: ${schemaToTs(schema.additionalProperties, indent + 2, depth + 1)};`,
        );
      }
      base = `{\n${lines.join("\n")}\n${closePad}}`;
    }
  } else {
    base = "unknown";
  }

  if (schema.nullable && !/\bnull\b/.test(base)) {
    return `${base} | null`;
  }
  return base;
}

function wrapIntersectionMember(ts) {
  return ts.includes(" | ") ? `(${ts})` : ts;
}

function generateSchemaTs(ir) {
  const schemas = ir.components?.schemas || {};
  const schemaNames = Object.keys(schemas).sort();
  const lines = [
    `// ${HEADER_COMMENT}`,
    "",
  ];

  for (const name of schemaNames) {
    const schema = schemas[name];
    if (schema.description) {
      const desc = String(schema.description).replace(/\s+/g, " ").trim();
      lines.push(`/** ${desc.replaceAll("*/", "* /")} */`);
    }
    const declPrefix = `export type ${name} =`;
    const tsBody = schemaToTs(schema, 0, 0, declPrefix.length + 1);
    lines.push(tsBody.startsWith("\n") ? `${declPrefix}${tsBody};` : `${declPrefix} ${tsBody};`);
    lines.push("");
  }

  return `${lines.join("\n")}`;
}

function collectOperations(ir) {
  const paths = ir.paths || {};
  const operations = [];
  for (const apiPath of Object.keys(paths).sort()) {
    const item = paths[apiPath] || {};
    const pathParams = Array.isArray(item.parameters) ? item.parameters : [];
    for (const method of HTTP_METHODS) {
      const op = item[method];
      if (!op) continue;
      const allParams = [...pathParams, ...(Array.isArray(op.parameters) ? op.parameters : [])].map(
        (p) => (p.$ref ? resolveRef(ir, p.$ref) : p),
      ).filter(Boolean);
      const pathParamDefs = allParams.filter((p) => p.in === "path");
      const queryParamDefs = allParams.filter((p) => p.in === "query");
      const headerParamDefs = allParams.filter((p) => p.in === "header");

      const reqBody = op.requestBody
        ? op.requestBody.$ref
          ? resolveRef(ir, op.requestBody.$ref)
          : op.requestBody
        : null;
      const reqSchema = reqBody?.content?.["application/json"]?.schema ?? null;

      const responses = op.responses || {};
      const okCode = ["200", "201", "202"].find((c) => responses[c]) || Object.keys(responses).sort()[0];
      let resSchema = null;
      if (okCode && responses[okCode]) {
        const resObj = responses[okCode].$ref
          ? resolveRef(ir, responses[okCode].$ref)
          : responses[okCode];
        resSchema = resObj?.content?.["application/json"]?.schema ?? null;
      }

      const effectiveSecurity = Array.isArray(op.security)
        ? op.security
        : Array.isArray(ir.security)
          ? ir.security
          : [];
      const securityRequiresCsrf = effectiveSecurity.some(
        (entry) => entry && typeof entry === "object" && Object.prototype.hasOwnProperty.call(entry, "csrf"),
      );
      const isWriteMethod = ["post", "put", "patch", "delete"].includes(method);
      const requiresCsrf = securityRequiresCsrf || (isWriteMethod && op.security === undefined);

      operations.push({
        operationId: op.operationId,
        method: method.toUpperCase(),
        path: apiPath,
        summary: op.summary || "",
        tag: Array.isArray(op.tags) && op.tags.length > 0 ? op.tags[0] : "Default",
        pathParams: pathParamDefs,
        queryParams: queryParamDefs,
        headerParams: headerParamDefs,
        requestBodyRequired: Boolean(reqBody?.required),
        requiresCsrf,
        requestSchema: reqSchema,
        responseSchema: resSchema,
      });
    }
  }
  operations.sort((a, b) => a.operationId.localeCompare(b.operationId));
  return operations;
}

function buildParamsType(params, indent = 4) {
  if (!params || params.length === 0) return "never";
  const pad = " ".repeat(indent + 2);
  const closePad = " ".repeat(indent);
  const seen = new Set();
  const lines = [];
  for (const p of params) {
    if (seen.has(p.name)) continue;
    seen.add(p.name);
    const opt = p.required ? "" : "?";
    lines.push(`${pad}${escapeTsProp(p.name)}${opt}: ${schemaToTs(p.schema, indent + 2, 0)};`);
  }
  return `{\n${lines.join("\n")}\n${closePad}}`;
}

function buildRequestOptionsType(op, pathTs, queryTs, headerTs, reqTs) {
  const fields = [];
  const hasReqPath = op.pathParams.some((p) => p.required);
  const hasReqQuery = op.queryParams.some((p) => p.required);
  const hasReqHeader = op.headerParams.some((p) => p.required);

  if (pathTs !== "never") {
    fields.push(`      pathParams${hasReqPath ? "" : "?"}: ${pathTs.replaceAll("\n", "\n  ")};`);
  }
  if (queryTs !== "never") {
    fields.push(`      query${hasReqQuery ? "" : "?"}: ${queryTs.replaceAll("\n", "\n  ")};`);
  }
  if (headerTs !== "never") {
    fields.push(`      headers${hasReqHeader ? "" : "?"}: ${headerTs.replaceAll("\n", "\n  ")};`);
  }
  if (reqTs !== "undefined") {
    fields.push(`      body${op.requestBodyRequired ? "" : "?"}: ${reqTs.replaceAll("\n", "\n  ")};`);
  }
  fields.push("      signal?: AbortSignal;");
  return `{\n${fields.join("\n")}\n    }`;
}

function generateClientTs(ir, operations) {
  const schemaNames = Object.keys(ir.components?.schemas || {}).sort();
  const referencedTypes = new Set();

  const opEntries = [];
  for (const op of operations) {
    const reqTs = op.requestSchema ? schemaToTs(op.requestSchema, 4, 0) : "undefined";
    const resTs = op.responseSchema ? schemaToTs(op.responseSchema, 4, 0) : "unknown";
    const pathTs = buildParamsType(op.pathParams, 4);
    const queryTs = buildParamsType(op.queryParams, 4);
    const headerTs = buildParamsType(op.headerParams, 4);
    const requestOptionsTs = buildRequestOptionsType(op, pathTs, queryTs, headerTs, reqTs);
    const blob = `${reqTs}\n${resTs}\n${pathTs}\n${queryTs}\n${headerTs}`;
    for (const sName of schemaNames) {
      if (new RegExp(`\\b${sName}\\b`).test(blob)) {
        referencedTypes.add(sName);
      }
    }
    opEntries.push([
      `  ${escapeTsProp(op.operationId)}: {`,
      `    method: ${JSON.stringify(op.method)};`,
      `    path: ${JSON.stringify(op.path)};`,
      `    requiresCsrf: ${op.requiresCsrf ? "true" : "false"};`,
      `    pathParams: ${pathTs};`,
      `    query: ${queryTs};`,
      `    headers: ${headerTs};`,
      `    body: ${reqTs};`,
      `    request: ${requestOptionsTs};`,
      `    response: ${resTs};`,
      `  };`,
    ].join("\n"));
  }

  const importList = [...referencedTypes].sort();
  const lines = [
    `// ${HEADER_COMMENT}`,
    "",
  ];
  if (importList.length > 0) {
    lines.push("import type {");
    for (const name of importList) {
      lines.push(`  ${name},`);
    }
    lines.push('} from "./schema";');
    lines.push("");
  }

  lines.push("export type HttpMethod =");
  lines.push('  "GET" | "POST" | "PUT" | "PATCH" | "DELETE" | "HEAD" | "OPTIONS";');
  lines.push("");
  lines.push("export interface OpenApiOperations {");
  lines.push(opEntries.join("\n"));
  lines.push("}");
  lines.push("");
  lines.push("export type OpenApiOperationId = keyof OpenApiOperations;");
  lines.push("");
  lines.push("export interface OpenApiOperationMeta {");
  lines.push("  readonly method: HttpMethod;");
  lines.push("  readonly path: string;");
  lines.push("  readonly tag: string;");
  lines.push("  readonly requiresCsrf: boolean;");
  lines.push("  readonly bodyRequired: boolean;");
  lines.push("}");
  lines.push("");
  lines.push("export const OPENAPI_OPERATION_META: Readonly<");
  lines.push("  Record<OpenApiOperationId, OpenApiOperationMeta>");
  lines.push("> = {");
  for (const op of operations) {
    const key = escapeTsProp(op.operationId);
    const csrfVal = op.requiresCsrf ? "true" : "false";
    const bodyReqVal = op.requestBodyRequired ? "true" : "false";
    lines.push(`  ${key}: {`);
    lines.push(`    method: ${JSON.stringify(op.method)},`);
    lines.push(`    path: ${JSON.stringify(op.path)},`);
    lines.push(`    tag: ${JSON.stringify(op.tag)},`);
    lines.push(`    requiresCsrf: ${csrfVal},`);
    lines.push(`    bodyRequired: ${bodyReqVal},`);
    lines.push("  },");
  }
  lines.push("};");
  lines.push("");
  lines.push("export type OpenApiRequestOptions<K extends OpenApiOperationId> =");
  lines.push('  OpenApiOperations[K]["request"];');
  lines.push("");
  lines.push("type HasRequiredKeys<T> = [");
  lines.push("  {");
  lines.push(
    "    [K in keyof T]-?: Record<string, never> extends Pick<T, K> ? never : K;",
  );
  lines.push("  }[keyof T],");
  lines.push("] extends [never]");
  lines.push("  ? false");
  lines.push("  : true;");
  lines.push("");
  lines.push("type OperationNeedsOptions<K extends OpenApiOperationId> = K extends unknown");
  lines.push('  ? HasRequiredKeys<OpenApiOperations[K]["request"]>');
  lines.push("  : never;");
  lines.push("");
  lines.push("export type OpenApiCallTuple<");
  lines.push("  K extends OpenApiOperationId = OpenApiOperationId,");
  lines.push("> = {");
  lines.push("  [P in K]: OperationNeedsOptions<P> extends true");
  lines.push("    ? [operationId: P, options: OpenApiRequestOptions<P>]");
  lines.push("    : [operationId: P, options?: OpenApiRequestOptions<P>];");
  lines.push("}[K];");
  lines.push("");
  lines.push("export interface OpenApiClientConfig {");
  lines.push('  csrfHandling?: "client" | "fetcher";');
  lines.push("  csrfTokenProvider?: () =>");
  lines.push("    string | null | undefined | Promise<string | null | undefined>;");
  lines.push("}");
  lines.push("");
  lines.push("export interface OpenApiRequestInit {");
  lines.push("  method: HttpMethod;");
  lines.push("  url: string;");
  lines.push("  headers: Record<string, string>;");
  lines.push("  body?: unknown;");
  lines.push("  signal?: AbortSignal;");
  lines.push("}");
  lines.push("");
  lines.push("export type OpenApiFetcher = <T>(init: OpenApiRequestInit) => Promise<T>;");
  lines.push("");
  lines.push("function buildUrl(");
  lines.push("  template: string,");
  lines.push("  pathParams?: Record<string, unknown>,");
  lines.push("  query?: Record<string, unknown>,");
  lines.push("): string {");
  lines.push("  const resolved = template.replace(/\\{([^}]+)\\}/g, (_, key: string) => {");
  lines.push("    const value = pathParams?.[key];");
  lines.push("    if (value === undefined || value === null) {");
  lines.push("      throw new Error(`Missing required path parameter: ${key}`);");
  lines.push("    }");
  lines.push("    return encodeURIComponent(String(value));");
  lines.push("  });");
  lines.push("  if (!query) return resolved;");
  lines.push("  const search = new URLSearchParams();");
  lines.push("  for (const [k, v] of Object.entries(query)) {");
  lines.push("    if (v === undefined || v === null) continue;");
  lines.push("    search.set(k, String(v));");
  lines.push("  }");
  lines.push("  const qs = search.toString();");
  lines.push("  return qs ? `${resolved}?${qs}` : resolved;");
  lines.push("}");
  lines.push("");
  lines.push("export function createOpenApiClient(");
  lines.push("  fetcher: OpenApiFetcher,");
  lines.push("  config: OpenApiClientConfig = {},");
  lines.push(") {");
  lines.push("  return {");
  lines.push("    async call<K extends OpenApiOperationId>(");
  lines.push("      ...args: OpenApiCallTuple<K>");
  lines.push('    ): Promise<OpenApiOperations[K]["response"]> {');
  lines.push("      const [operationId, rawOptions] = args;");
  lines.push("      const options = (rawOptions ?? {}) as Record<string, unknown>;");
  lines.push("      const meta = OPENAPI_OPERATION_META[operationId];");
  lines.push("      const url = buildUrl(");
  lines.push("        meta.path,");
  lines.push("        options.pathParams as Record<string, unknown> | undefined,");
  lines.push("        options.query as Record<string, unknown> | undefined,");
  lines.push("      );");
  lines.push("      const headers: Record<string, string> = {};");
  lines.push("      if (options.headers && typeof options.headers === \"object\") {");
  lines.push("        for (const [k, v] of Object.entries(");
  lines.push("          options.headers as Record<string, unknown>,");
  lines.push("        )) {");
  lines.push("          if (v !== undefined && v !== null) headers[k] = String(v);");
  lines.push("        }");
  lines.push("      }");
  lines.push("      if (meta.bodyRequired && options.body === undefined) {");
  lines.push("        throw new Error(");
  lines.push("          `Missing required request body for operation: ${String(operationId)}`,");
  lines.push("        );");
  lines.push("      }");
  lines.push('      const csrfHandling = config.csrfHandling ?? "client";');
  lines.push('      if (meta.requiresCsrf && csrfHandling !== "fetcher") {');
  lines.push('        const providedCsrf = headers["X-CSRF-TOKEN"]?.trim();');
  lines.push("        if (!providedCsrf) {");
  lines.push("          const token = (await config.csrfTokenProvider?.())?.trim();");
  lines.push("          if (!token) {");
  lines.push("            throw new Error(");
  lines.push("              `Missing X-CSRF-TOKEN for CSRF-protected operation: ${String(operationId)}`,");
  lines.push("            );");
  lines.push("          }");
  lines.push('          headers["X-CSRF-TOKEN"] = token;');
  lines.push("        }");
  lines.push("      }");
  lines.push('      return fetcher<OpenApiOperations[K]["response"]>({');
  lines.push("        method: meta.method,");
  lines.push("        url,");
  lines.push("        headers,");
  lines.push("        body: options.body,");
  lines.push("        signal: options.signal as AbortSignal | undefined,");
  lines.push("      });");
  lines.push("    },");
  lines.push("  };");
  lines.push("}");
  lines.push("");
  return lines.join("\n");
}

function toJavaConstName(raw) {
  return String(raw)
    .replace(/^\/api\/v1\//, "")
    .replace(/\{([^}]+)\}/g, "BY_$1")
    .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
    .replace(/[^A-Za-z0-9]+/g, "_")
    .replace(/^_+|_+$/g, "")
    .toUpperCase();
}

function formatJavaStringConst(name, value) {
  const single = `  public static final String ${name} = "${value}";`;
  if (single.length <= 100) return single;
  return `  public static final String ${name} =\n      "${value}";`;
}

function generateJavaFiles(ir, operations) {
  const paths = Object.keys(ir.paths || {}).sort();
  const schemas = Object.keys(ir.components?.schemas || {}).sort();

  const pathConsts = [];
  const usedPathNames = new Set();
  for (const p of paths) {
    let constName = toJavaConstName(p);
    if (!constName) constName = "ROOT";
    if (usedPathNames.has(constName)) {
      constName = `${constName}_${usedPathNames.size}`;
    }
    usedPathNames.add(constName);
    pathConsts.push({ name: constName, value: p });
  }

  const opConsts = operations.map((op) => ({
    name: toJavaConstName(op.operationId),
    value: op.operationId,
  }));

  const pathsJava = [
    `// ${HEADER_COMMENT}`,
    "package cn.campusbike.generated;",
    "",
    'import javax.annotation.processing.Generated;',
    "import java.util.List;",
    "",
    "/** OpenAPI 路径常量（由离线代码生成器同步自 docs/openapi.yaml）。 */",
    '@Generated("scripts/codegen/gen-api.mjs")',
    "public final class OpenApiPaths {",
    ...pathConsts.map((c) => formatJavaStringConst(c.name, c.value)),
    "",
    "  public static final List<String> ALL =",
    "      List.of(",
    ...pathConsts.map((c, idx) => `          ${c.name}${idx < pathConsts.length - 1 ? "," : ");"}`),
    "",
    "  private OpenApiPaths() {}",
    "}",
    "",
  ].join("\n");

  const opsJava = [
    `// ${HEADER_COMMENT}`,
    "package cn.campusbike.generated;",
    "",
    "import java.util.List;",
    "import javax.annotation.processing.Generated;",
    "",
    "/** OpenAPI operationId 常量（由离线代码生成器同步自 docs/openapi.yaml）。 */",
    '@Generated("scripts/codegen/gen-api.mjs")',
    "public final class OpenApiOperationIds {",
    ...opConsts.map((c) => formatJavaStringConst(c.name, c.value)),
    "",
    "  public static final List<String> ALL =",
    "      List.of(",
    ...opConsts.map((c, idx) => `          ${c.name}${idx < opConsts.length - 1 ? "," : ");"}`),
    "",
    "  private OpenApiOperationIds() {}",
    "}",
    "",
  ].join("\n");

  const contractJava = [
    `// ${HEADER_COMMENT}`,
    "package cn.campusbike.generated;",
    "",
    "import java.util.Set;",
    "import javax.annotation.processing.Generated;",
    "",
    "/** OpenAPI 契约摘要与离线核验辅助类。 */",
    '@Generated("scripts/codegen/gen-api.mjs")',
    "public final class OpenApiContract {",
    `  public static final String VERSION = "${ir.info?.version || "1.0.0"}";`,
    `  public static final int PATH_COUNT = ${paths.length};`,
    `  public static final int OPERATION_COUNT = ${operations.length};`,
    `  public static final int SCHEMA_COUNT = ${schemas.length};`,
    "",
    "  private static final Set<String> PATH_SET = Set.copyOf(OpenApiPaths.ALL);",
    "  private static final Set<String> OPERATION_SET = Set.copyOf(OpenApiOperationIds.ALL);",
    "",
    "  private OpenApiContract() {}",
    "",
    "  public static boolean isKnownPath(String path) {",
    "    return PATH_SET.contains(path);",
    "  }",
    "",
    "  public static boolean isKnownOperationId(String operationId) {",
    "    return OPERATION_SET.contains(operationId);",
    "  }",
    "}",
    "",
  ].join("\n");

  // Fix import order in OpenApiPaths.java for googleJavaFormat
  const fixedPathsJava = pathsJava.replace(
    "import javax.annotation.processing.Generated;\nimport java.util.List;",
    "import java.util.List;\nimport javax.annotation.processing.Generated;",
  );

  return {
    "OpenApiPaths.java": fixedPathsJava,
    "OpenApiOperationIds.java": opsJava,
    "OpenApiContract.java": contractJava,
  };
}

export function generateAll(repoRoot, options = {}) {
  const t0 = performance.now();
  const checkMode = Boolean(options.check);
  const irPath = path.join(repoRoot, ".work", "openapi-ir.json");
  const ir = exportOpenApiIr(repoRoot, irPath);
  const operations = collectOperations(ir);

  const schemaTsRaw = generateSchemaTs(ir);
  const clientTsRaw = generateClientTs(ir, operations);
  const javaFiles = generateJavaFiles(ir, operations);

  const outBase = checkMode
    ? path.join(repoRoot, ".work", "codegen-check")
    : repoRoot;

  const targets = [
    {
      rel: "web/src/api/generated/schema.ts",
      content: schemaTsRaw,
    },
    {
      rel: "web/src/api/generated/client.ts",
      content: clientTsRaw,
    },
    ...Object.entries(javaFiles).map(([name, content]) => ({
      rel: `backend/app/src/main/java/cn/campusbike/generated/${name}`,
      content,
    })),
  ];

  const diffs = [];
  for (const t of targets) {
    const destPath = path.join(outBase, t.rel);
    fs.mkdirSync(path.dirname(destPath), { recursive: true });
    fs.writeFileSync(destPath, t.content, "utf8");
    if (checkMode) {
      const repoPath = path.join(repoRoot, t.rel);
      if (!fs.existsSync(repoPath)) {
        diffs.push({ file: t.rel, reason: "missing_in_repo" });
      } else {
        const existing = fs.readFileSync(repoPath, "utf8");
        if (existing !== t.content) {
          diffs.push({ file: t.rel, reason: "content_mismatch" });
        }
      }
    }
  }

  const durationMs = Number((performance.now() - t0).toFixed(2));
  const stats = {
    paths: Object.keys(ir.paths || {}).length,
    operations: operations.length,
    schemas: Object.keys(ir.components?.schemas || {}).length,
    files: targets.map((t) => t.rel),
    durationMs,
  };

  return { ok: diffs.length === 0, checkMode, diffs, stats };
}

function main() {
  const argv = process.argv.slice(2);
  if (argv.includes("--check-deps")) {
    const deps = checkIrDependencies();
    if (deps.ok) {
      console.log(`[gen-api] DEPS OK: ${deps.found.length} JARs present in ${deps.m2Root}`);
      return;
    }
    console.error(`[gen-api] DEPS MISSING in ${deps.m2Root}:`);
    for (const m of deps.missing) console.error(`  - ${m}`);
    process.exit(1);
  }
  const check = argv.includes("--check");
  const json = argv.includes("--json");
  const repoRoot = process.cwd();

  const res = generateAll(repoRoot, { check });
  if (json) {
    console.log(JSON.stringify(res, null, 2));
  } else if (check) {
    if (res.ok) {
      console.log(
        `[gen-api] CHECK PASS (${res.stats.durationMs}ms): paths=${res.stats.paths}, operations=${res.stats.operations}, schemas=${res.stats.schemas}, files=${res.stats.files.length}`,
      );
    } else {
      console.error(`[gen-api] CHECK FAIL (${res.stats.durationMs}ms): 检测到未同步的生成文件:`);
      for (const d of res.diffs) console.error(`  - ${d.file} (${d.reason})`);
    }
  } else {
    console.log(
      `[gen-api] GENERATED (${res.stats.durationMs}ms): paths=${res.stats.paths}, operations=${res.stats.operations}, schemas=${res.stats.schemas}, files=${res.stats.files.length}`,
    );
  }
  if (!res.ok) process.exit(1);
}

const isEntry =
  process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntry) {
  main();
}
