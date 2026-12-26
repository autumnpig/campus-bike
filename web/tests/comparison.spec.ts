import { expect, test } from "@playwright/test";

test("对照实验使用校园时间，修改参数后清除旧结果并校验时段", async ({
  page,
}) => {
  const password = process.env.CAMPUS_E2E_ADMIN_PASSWORD;
  if (!password) throw new Error("缺少验收账号配置");
  await page.goto("/");
  await page.getByLabel("账号").fill("admin");
  await page.getByLabel("密码").fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.getByTestId("open-comparison-btn").click();
  const run = page.getByTestId("run-comparison-btn");
  const params = page.getByTestId("comparison-params");
  await run.click();
  await expect(params).toContainText("07:30–08:30");
  await expect(page.locator("[data-group]")).toHaveCount(3);
  await page.getByLabel("实验结束时刻").fill("07:30");
  await expect(params).toHaveCount(0);
  await run.click();
  await expect(page.locator(".compare-error")).toContainText("结束时刻须晚于");
});
