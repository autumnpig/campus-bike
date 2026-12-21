import { afterEach, describe, expect, it, vi } from "vitest";
import {
  ApiError,
  ApiTimeoutError,
  WRITE_TIMEOUT_MS,
  createLatestGuard,
  get,
  patch,
  post,
  setSessionExpiredHandler,
  toIfMatch,
} from "./client";

type FetchCall = { url: string; init: RequestInit };

function envelope<T>(data: T) {
  return { code: 0, message: "ok", requestId: "req-test", data };
}

function errorEnvelope(code: number, message: string) {
  return { code, message, requestId: "req-error", data: null };
}

function jsonResponse(body: unknown, status = 200): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: new Headers({ "X-Request-Id": "req-test" }),
    json: async () => body,
  } as unknown as Response;
}

function mockFetch(
  handler: (call: FetchCall) => Response | Promise<Response>,
): FetchCall[] {
  const calls: FetchCall[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const call = { url: String(input), init: init ?? {} };
      calls.push(call);
      return handler(call);
    }),
  );
  return calls;
}

afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
  setSessionExpiredHandler(null);
});

describe("HTTP 客户端", () => {
  it("写请求自动获取 CSRF，并透传 If-Match 与 Idempotency-Key", async () => {
    const calls = mockFetch((call) => {
      if (call.url.endsWith("/auth/csrf")) {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }
      return jsonResponse(envelope({ id: "1" }));
    });

    await patch("/stations/1", {
      body: { name: "西苑站" },
      ifMatch: 6,
      idempotencyKey: "idem-1",
    });

    const write = calls.find((call) => call.url.includes("/stations/1"));
    expect(write).toBeDefined();
    const headers = new Headers(write?.init.headers);
    expect(headers.get("X-CSRF-TOKEN")).toBe("csrf-token");
    expect(headers.get("If-Match")).toBe('"6"');
    expect(headers.get("Idempotency-Key")).toBe("idem-1");
    expect(headers.get("Content-Type")).toBe("application/json");
    expect(write?.init.credentials).toBe("same-origin");
    expect(write?.init.method).toBe("PATCH");
  });

  it("If-Match 已带双引号时保持不变", () => {
    expect(toIfMatch('"6"')).toBe('"6"');
    expect(toIfMatch(12)).toBe('"12"');
  });

  it("受保护接口返回 401 时触发全局会话失效回调", async () => {
    const onExpired = vi.fn();
    setSessionExpiredHandler(onExpired);
    mockFetch(() => jsonResponse(errorEnvelope(1002, "未登录"), 401));

    const error = await get("/stations").catch((reason: unknown) => reason);
    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).status).toBe(401);
    expect((error as ApiError).code).toBe(1002);
    expect(onExpired).toHaveBeenCalledTimes(1);
  });

  it("认证接口的 401 不触发会话失效回调", async () => {
    const onExpired = vi.fn();
    setSessionExpiredHandler(onExpired);
    mockFetch(() => jsonResponse(errorEnvelope(1002, "账号或密码错误"), 401));

    await expect(get("/auth/me")).rejects.toBeInstanceOf(ApiError);
    expect(onExpired).not.toHaveBeenCalled();
  });

  it("错误响应保留 data 字段以支持字段级校验提示", async () => {
    mockFetch(() =>
      jsonResponse(
        {
          code: 1001,
          message: "参数无效",
          requestId: "req-fields",
          data: { fields: { baseTarget: "基础目标不能小于解除量" } },
        },
        400,
      ),
    );

    const error = await get("/stations/1/policy").catch(
      (reason: unknown) => reason,
    );
    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).data).toEqual({
      fields: { baseTarget: "基础目标不能小于解除量" },
    });
  });

  it("写请求响应头超时 5 秒未返回时不编造假 requestId，提示按原幂等键核实且不自动重发", async () => {
    vi.useFakeTimers();
    const calls = mockFetch((call) => {
      if (call.url.endsWith("/auth/csrf")) {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }
      return new Promise<Response>(() => {});
    });

    const pending = post("/tasks", {
      body: { stationId: "1" },
      idempotencyKey: "idem-timeout",
    });
    const assertion = expect(pending).rejects.toBeInstanceOf(ApiTimeoutError);

    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(WRITE_TIMEOUT_MS);
    await assertion;

    const error = (await pending.catch(
      (reason: unknown) => reason,
    )) as ApiTimeoutError;
    expect(error).toBeInstanceOf(ApiTimeoutError);
    expect(error.requestId).toBeNull();
    expect(error.idempotencyKey).toBe("idem-timeout");
    expect(error.message).toContain("idem-timeout");
    expect(error.message).not.toContain("/operations/");
    expect(calls.filter((call) => call.url.endsWith("/tasks"))).toHaveLength(1);
  });

  it("响应头已返回但正文读取超过 5 秒时携带真实 X-Request-Id 报告超时", async () => {
    vi.useFakeTimers();
    mockFetch((call) => {
      if (call.url.endsWith("/auth/csrf")) {
        return jsonResponse(
          envelope({ header: "X-CSRF-TOKEN", token: "csrf-token" }),
        );
      }
      return {
        ok: true,
        status: 200,
        headers: new Headers({ "X-Request-Id": "srv-req-123" }),
        json: () => new Promise(() => {}),
      } as unknown as Response;
    });

    const pending = post("/tasks", {
      body: { stationId: "1" },
      idempotencyKey: "idem-slow-body",
    });
    const assertion = expect(pending).rejects.toBeInstanceOf(ApiTimeoutError);

    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(WRITE_TIMEOUT_MS);
    await assertion;

    const error = (await pending.catch(
      (reason: unknown) => reason,
    )) as ApiTimeoutError;
    expect(error.requestId).toBe("srv-req-123");
    expect(error.message).toContain("/api/v1/operations/srv-req-123");
  });
});

describe("请求序号与轮次守卫", () => {
  it("丢弃乱序到达的旧请求响应", async () => {
    const guard = createLatestGuard();
    const first = guard.begin("1");
    const second = guard.begin("1");

    expect(guard.isCurrent(first)).toBe(false);
    expect(guard.isCurrent(second)).toBe(true);
    expect(await guard.guard(first, Promise.resolve("旧响应"))).toBeUndefined();
    expect(await guard.guard(second, Promise.resolve("新响应"))).toBe("新响应");
  });

  it("轮次切回或 reset 后已过期令牌永不重新生效，且过期失败静默丢弃", async () => {
    const guard = createLatestGuard();
    const roundOne = guard.begin("1");

    guard.setRound("2");
    guard.setRound("1");
    expect(guard.isCurrent(roundOne)).toBe(false);
    expect(
      await guard.guard(roundOne, Promise.resolve("旧轮次响应")),
    ).toBeUndefined();
    expect(
      await guard.guard(roundOne, Promise.reject(new Error("过期失败"))),
    ).toBeUndefined();

    guard.reset();
    const afterReset = guard.begin("1");
    expect(guard.isCurrent(roundOne)).toBe(false);
    expect(guard.isCurrent(afterReset)).toBe(true);
    await expect(
      guard.guard(afterReset, Promise.reject(new Error("当前失败"))),
    ).rejects.toThrow("当前失败");
  });
});
