import { defineConfig } from "@playwright/test";

function requireEnvironment(name: string): string {
  const value = process.env[name];
  if (!value) {
    throw new Error(`缺少浏览器验收环境变量 ${name}`);
  }
  return value;
}

function withE2eLockWaitTimeout(url: string): string {
  if (url.includes("sessionVariables=")) {
    return url;
  }
  const separator = url.includes("?") ? "&" : "?";
  return `${url}${separator}sessionVariables=innodb_lock_wait_timeout=1`;
}

const port = process.env.E2E_PORT ?? "8080";
const baseURL = `http://127.0.0.1:${port}`;

export default defineConfig({
  testDir: "tests",
  outputDir: "test-results/playwright",
  reporter: [["list"], ["html", { open: "never" }]],
  // 所有 spec 共享同一个真实 campus-bike.jar 与 MySQL 8，必须串行执行，
  // 避免并发重建轮次、切换模式或推进仿真时钟导致状态互相覆盖。
  fullyParallel: false,
  workers: 1,
  timeout: 180_000,
  expect: { timeout: 15_000 },
  use: { baseURL },
  webServer: {
    command: "java -jar ../backend/app/target/campus-bike.jar",
    url: `${baseURL}/api/v1/health`,
    reuseExistingServer: false,
    env: {
      SERVER_PORT: port,
      DB_URL: withE2eLockWaitTimeout(requireEnvironment("DB_E2E_URL")),
      DB_USER: requireEnvironment("DB_E2E_USER"),
      DB_PASSWORD: requireEnvironment("DB_E2E_PASSWORD"),
      CAMPUS_ADMIN_PASSWORD: requireEnvironment("CAMPUS_E2E_ADMIN_PASSWORD"),
    },
    gracefulShutdown: { signal: "SIGTERM", timeout: 5_000 },
    timeout: 30_000,
  },
});
