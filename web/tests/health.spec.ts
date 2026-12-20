import { expect, test } from "@playwright/test";

test("交付包在本机同源提供页面和健康接口", async ({ page }) => {
  const origins = new Set<string>();
  page.on("request", (request) => origins.add(new URL(request.url()).origin));

  const healthRequest = page.waitForResponse((response) =>
    response.url().endsWith("/api/v1/health"),
  );
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "校骑潮汐" })).toBeVisible();
  await expect(page.getByRole("status")).toHaveText("服务已就绪");

  const response = await healthRequest;
  expect(response.status()).toBe(200);
  const body = await response.json();
  expect(body).toMatchObject({ code: 0, data: { ready: true } });
  expect(body.requestId).toBeTruthy();
  expect(response.headers()["x-request-id"]).toBe(body.requestId);
  expect([...origins]).toEqual([new URL(page.url()).origin]);
});
