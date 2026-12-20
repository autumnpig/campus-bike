type Envelope<T> = {
  code: number;
  message: string;
  requestId: string;
  data: T;
};

export type Administrator = { id: string; username: string; role: "ADMIN" };

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly requestId: string,
    message: string,
  ) {
    super(message);
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`/api/v1${path}`, {
    ...init,
    cache: "no-store",
    credentials: "same-origin",
  });
  const body: Envelope<T> = await response.json();
  if (!response.ok || body.code !== 0) {
    throw new ApiError(response.status, body.requestId, body.message);
  }
  return body.data;
}

type Csrf = { header: "X-CSRF-TOKEN"; token: string };

export function readHealth() {
  return request<{ ready: boolean }>("/health");
}

export function readAdministrator() {
  return request<Administrator>("/auth/me");
}

async function write<T>(path: string, data?: object): Promise<T> {
  const csrf = await request<Csrf>("/auth/csrf");
  const headers = new Headers({ [csrf.header]: csrf.token });
  if (data) {
    headers.set("Content-Type", "application/json");
  }
  return request<T>(path, {
    method: "POST",
    headers,
    body: data ? JSON.stringify(data) : undefined,
  });
}

export async function login(username: string, password: string) {
  await write<Pick<Administrator, "id" | "role">>("/auth/login", {
    username,
    password,
  });
  await request<Csrf>("/auth/csrf");
  return readAdministrator();
}

export function logout() {
  return write<{ loggedOut: boolean }>("/auth/logout");
}
