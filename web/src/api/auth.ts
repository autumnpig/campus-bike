import { get, post, type ReadOptions } from "./client";
import type {
  Administrator,
  CsrfCredentials,
  HealthData,
  LoginRequest,
  LoginResult,
} from "./types";

/** GET /api/v1/health（免登录） */
export function readHealth(options: ReadOptions = {}) {
  return get<HealthData>("/health", options);
}

/** GET /api/v1/auth/csrf */
export function readCsrf(options: ReadOptions = {}) {
  return get<CsrfCredentials>("/auth/csrf", options);
}

/** GET /api/v1/auth/me */
export function readAdministrator(options: ReadOptions = {}) {
  return get<Administrator>("/auth/me", options);
}

/** POST /api/v1/auth/login：仅建立会话，返回 id 与 role。 */
export function submitLogin(credentials: LoginRequest) {
  return post<LoginResult>("/auth/login", {
    body: { username: credentials.username, password: credentials.password },
  });
}

/** POST /api/v1/auth/logout */
export function logout() {
  return post<{ loggedOut: true }>("/auth/logout");
}

/**
 * 登录并刷新写入凭据、读取管理员身份。
 * 保持与旧 web/src/api.ts 中 login() 的返回语义一致。
 */
export async function login(
  username: string,
  password: string,
): Promise<Administrator> {
  await submitLogin({ username, password });
  await readCsrf();
  return readAdministrator();
}
