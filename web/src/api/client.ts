/**
 * 统一 HTTP 客户端。
 * - 同源携带 Cookie；写请求自动获取并附加 X-CSRF-TOKEN。
 * - 可透传 If-Match（自动补双引号）与 Idempotency-Key。
 * - 401 触发全局会话失效回调，由根组件退回登录页。
 * - 写请求超过 5 秒未返回时抛出 ApiTimeoutError，提示先核实原操作，禁止自动重发。
 */

import type { CsrfCredentials } from "./types";

const API_PREFIX = "/api/v1";

/** 写请求等待上限（真实秒）。超时只提示核实，不自动重发。 */
export const WRITE_TIMEOUT_MS = 5_000;

export type HttpMethod = "GET" | "POST" | "PATCH";

export interface Envelope<T> {
  code: number;
  message: string;
  requestId: string;
  data: T;
}

export type QueryValue = string | number | boolean | null | undefined;
export type QueryParams = Record<string, QueryValue>;

export interface RequestOptions {
  query?: QueryParams;
  body?: unknown;
  /** 最近读取的版本号；字符串或整数均可，发送时会补上双引号。 */
  ifMatch?: string | number;
  /** 高风险写入幂等键（推荐 UUID）。 */
  idempotencyKey?: string;
  signal?: AbortSignal;
}

export interface ReadOptions {
  signal?: AbortSignal;
}

/** 普通配置更新：契约要求携带 If-Match。 */
export interface MatchOptions {
  ifMatch: string | number;
  signal?: AbortSignal;
}

/** 高风险写入：契约要求携带 Idempotency-Key。 */
export interface IdempotencyOptions {
  idempotencyKey: string;
  signal?: AbortSignal;
}

export interface MatchAndIdempotencyOptions extends MatchOptions {
  idempotencyKey: string;
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly requestId: string,
    message: string,
    readonly code = -1,
    readonly data: unknown = null,
  ) {
    super(message);
    this.name = "ApiError";
  }
}

/**
 * 写请求 5 秒未返回。
 * - 若响应头已到达并携带服务端 X-Request-Id，则可直接查询 GET /api/v1/operations/{requestId} 核实。
 * - 若响应头尚未到达，不编造假的 requestId；携带 idempotencyKey 时引导按原幂等键或审计日志核实，禁止用新键重发。
 */
export class ApiTimeoutError extends Error {
  constructor(
    readonly method: HttpMethod,
    readonly path: string,
    readonly options: {
      readonly requestId?: string | null;
      readonly idempotencyKey?: string;
      readonly timeoutMs?: number;
    } = {},
  ) {
    const timeoutMs = options.timeoutMs ?? WRITE_TIMEOUT_MS;
    const seconds = timeoutMs / 1000;
    const detail = options.requestId
      ? `请先查询 GET ${API_PREFIX}/operations/${options.requestId} 核实结果，禁止自动重发。`
      : options.idempotencyKey
        ? `请使用原 Idempotency-Key（${options.idempotencyKey}）重发或查看审计日志核实，禁止更换新键重复提交。`
        : "请先查看审计日志核实原操作状态，禁止自动重发。";
    super(`写请求超过 ${seconds} 秒未返回，结果待核实：${detail}`);
    this.name = "ApiTimeoutError";
    this.requestId = options.requestId ?? null;
    this.idempotencyKey = options.idempotencyKey;
    this.timeoutMs = timeoutMs;
  }

  readonly requestId: string | null;
  readonly idempotencyKey: string | undefined;
  readonly timeoutMs: number;
}

let sessionExpiredHandler: (() => void) | null = null;

/** 注册全局 401 回调（传 null 取消）。 */
export function setSessionExpiredHandler(handler: (() => void) | null) {
  sessionExpiredHandler = handler;
}

function notifySessionExpired() {
  sessionExpiredHandler?.();
}

function isAuthPath(path: string) {
  return path.startsWith("/auth/");
}

/** 将版本号转换为 If-Match 要求的带双引号形式。 */
export function toIfMatch(value: string | number): string {
  const text = String(value).trim();
  if (text.startsWith('"') && text.endsWith('"')) {
    return text;
  }
  return `"${text}"`;
}

function buildQuery(query?: QueryParams): string {
  if (!query) {
    return "";
  }
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value === undefined || value === null || value === "") {
      continue;
    }
    params.set(key, String(value));
  }
  const serialized = params.toString();
  return serialized ? `?${serialized}` : "";
}

async function parseEnvelope<T>(response: Response, path: string): Promise<T> {
  let body: Envelope<T> | null = null;
  try {
    body = (await response.json()) as Envelope<T>;
  } catch {
    body = null;
  }

  if ((response.status === 401 || body?.code === 1002) && !isAuthPath(path)) {
    notifySessionExpired();
  }

  if (!response.ok || !body || body.code !== 0) {
    if (body) {
      throw new ApiError(
        response.status,
        body.requestId,
        body.message,
        body.code,
        body.data,
      );
    }
    throw new ApiError(
      response.status,
      response.headers.get("X-Request-Id") ?? "",
      `请求失败（HTTP ${response.status}）`,
    );
  }
  return body.data;
}

async function requestCsrf(): Promise<CsrfCredentials> {
  return send<CsrfCredentials>("GET", "/auth/csrf");
}

async function send<T>(
  method: HttpMethod,
  path: string,
  options: RequestOptions = {},
): Promise<T> {
  const isWrite = method !== "GET";
  const headers = new Headers({ Accept: "application/json" });

  if (options.body !== undefined) {
    headers.set("Content-Type", "application/json");
  }
  if (options.ifMatch !== undefined) {
    headers.set("If-Match", toIfMatch(options.ifMatch));
  }
  if (options.idempotencyKey !== undefined) {
    headers.set("Idempotency-Key", options.idempotencyKey);
  }
  if (isWrite) {
    const csrf = await requestCsrf();
    headers.set(csrf.header, csrf.token);
  }

  const responsePromise = fetch(
    `${API_PREFIX}${path}${buildQuery(options.query)}`,
    {
      method,
      headers,
      cache: "no-store",
      credentials: "same-origin",
      body:
        options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: options.signal,
    },
  );

  if (!isWrite) {
    return parseEnvelope<T>(await responsePromise, path);
  }

  let serverRequestId: string | null = null;
  const completedPromise = responsePromise.then((response) => {
    serverRequestId = response.headers.get("X-Request-Id");
    return parseEnvelope<T>(response, path);
  });

  let timer: ReturnType<typeof setTimeout> | undefined;
  const timeoutPromise = new Promise<never>((_, reject) => {
    timer = setTimeout(() => {
      reject(
        new ApiTimeoutError(method, path, {
          requestId: serverRequestId,
          idempotencyKey: options.idempotencyKey,
          timeoutMs: WRITE_TIMEOUT_MS,
        }),
      );
    }, WRITE_TIMEOUT_MS);
  });

  try {
    return await Promise.race([completedPromise, timeoutPromise]);
  } finally {
    if (timer !== undefined) {
      clearTimeout(timer);
    }
  }
}

export function get<T>(
  path: string,
  options: Omit<RequestOptions, "body"> = {},
): Promise<T> {
  return send<T>("GET", path, options);
}

export function post<T>(
  path: string,
  options: RequestOptions = {},
): Promise<T> {
  return send<T>("POST", path, options);
}

export function patch<T>(
  path: string,
  options: RequestOptions = {},
): Promise<T> {
  return send<T>("PATCH", path, options);
}

/* -------------------------------------------------------------------------- */
/* 请求序号 / 轮次守卫                                                        */
/* -------------------------------------------------------------------------- */

export type GuardRoundId = string | number | null | undefined;

export interface LatestGuardToken {
  readonly sequence: number;
  readonly roundId: string | null;
}

export interface LatestGuard {
  /** 开启一次最新请求；省略轮次时沿用当前轮次。 */
  begin(roundId?: GuardRoundId): LatestGuardToken;
  /** 切换当前轮次，此前发出的旧轮次请求全部作废。 */
  setRound(roundId: GuardRoundId): void;
  /** 令牌是否仍是当前轮次的最新请求。 */
  isCurrent(token: LatestGuardToken): boolean;
  /** 等待响应；过时或旧轮次的响应返回 undefined，由调用方直接忽略。 */
  guard<T>(
    token: LatestGuardToken,
    pending: Promise<T>,
  ): Promise<T | undefined>;
  reset(): void;
}

function normalizeRound(roundId: GuardRoundId): string | null {
  return roundId === undefined || roundId === null ? null : String(roundId);
}

/**
 * 创建“最新请求胜出”的守卫。
 * 同一守卫内先发后至的响应、或轮次切换/重置后返回的响应（含失败）都会被彻底丢弃，
 * 已过期令牌永不重新生效。
 */
export function createLatestGuard(): LatestGuard {
  let sequence = 0;
  let roundId: string | null = null;

  const isCurrent = (token: LatestGuardToken) =>
    token.sequence === sequence && token.roundId === roundId;

  return {
    begin(currentRound) {
      sequence += 1;
      if (currentRound !== undefined && currentRound !== null) {
        roundId = normalizeRound(currentRound);
      }
      return { sequence, roundId };
    },
    setRound(nextRound) {
      sequence += 1;
      roundId = normalizeRound(nextRound);
    },
    isCurrent,
    async guard(token, pending) {
      try {
        const value = await pending;
        return isCurrent(token) ? value : undefined;
      } catch (error) {
        if (!isCurrent(token)) {
          return undefined;
        }
        throw error;
      }
    },
    reset() {
      sequence += 1;
      roundId = null;
    },
  };
}
