import { defineConfig } from "@playwright/test";

function requireEnvironment(name: string): string {
  const value = process.env[name];
  if (!value) {
    throw new Error(`缺少浏览器验收环境变量 ${name}`);
  }
  return value;
}

const port = process.env.E2E_PORT ?? "8080";
const baseURL = `http://127.0.0.1:${port}`;

export default defineConfig({
  testDir: "tests",
  outputDir: "test-results/playwright",
  reporter: [["list"], ["html", { open: "never" }]],
  use: { baseURL },
  webServer: {
    command: "java -jar ../backend/app/target/campus-bike.jar",
    url: `${baseURL}/api/v1/health`,
    reuseExistingServer: false,
    env: {
      SERVER_PORT: port,
      DB_URL: requireEnvironment("DB_E2E_URL"),
      DB_USER: requireEnvironment("DB_E2E_USER"),
      DB_PASSWORD: requireEnvironment("DB_E2E_PASSWORD"),
      CAMPUS_ADMIN_PASSWORD: requireEnvironment("CAMPUS_E2E_ADMIN_PASSWORD"),
    },
    gracefulShutdown: { signal: "SIGTERM", timeout: 5_000 },
    timeout: 30_000,
  },
});
