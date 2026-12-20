import { expect, test } from "@playwright/test";

test("管理员登录、访问管理页面并退出", async ({ page }) => {
  const password = process.env.CAMPUS_E2E_ADMIN_PASSWORD;
  if (!password) {
    throw new Error("缺少 CAMPUS_E2E_ADMIN_PASSWORD");
  }

  await page.goto("/stations");
  await expect(page.getByRole("heading", { name: "校骑潮汐" })).toBeVisible();
  await expect(page.getByRole("navigation")).toHaveCount(0);
  const login = page.getByRole("button", { name: "登录", exact: true });
  await expect(login).toBeEnabled();
  await login.click();
  await expect(page.getByRole("alert")).toContainText("请输入账号和密码");
  await page.getByLabel("账号").fill("admin");
  const passwordField = page.getByLabel("密码");
  await expect(passwordField).toHaveAttribute("type", "password");
  await passwordField.fill(password + "!");
  await login.click();
  await expect(page.getByRole("alert")).toContainText("账号或密码错误");
  await passwordField.fill(password);
  await login.click();
  await expect(page).toHaveURL("/");
  await expect(page.getByRole("heading", { name: "调度首页" })).toBeVisible();
  for (const [width, height, mapWidth, mapHeight] of [
    [1366, 768, 970, 440],
    [1920, 1080, 1412, 620],
  ]) {
    await page.setViewportSize({ width, height });
    const map = page.locator("section").filter({
      has: page.getByRole("heading", { name: "校园地图" }),
    });
    const bounds = await map.boundingBox();
    expect(bounds?.width).toBe(mapWidth);
    expect(bounds?.height).toBeGreaterThanOrEqual(mapHeight);
  }

  for (const [name, path] of [
    ["站点管理", "/stations"],
    ["调度记录", "/dispatch-records"],
  ]) {
    await page.getByRole("link", { name }).click();
    await expect(page).toHaveURL(path);
    await expect(page.getByRole("heading", { name })).toBeVisible();
    await expect(page.getByRole("link", { name })).toHaveAttribute(
      "aria-current",
      "page",
    );
  }
  await page.reload();
  await expect(page.getByRole("heading", { name: "调度记录" })).toBeVisible();
  const otherTab = await page.context().newPage();
  await otherTab.goto("/stations");
  await expect(
    otherTab.getByRole("heading", { name: "站点管理" }),
  ).toBeVisible();
  await page.getByRole("button", { name: "退出登录" }).click();
  await expect(login).toBeVisible();
  await otherTab.bringToFront();
  await expect(
    otherTab.getByRole("button", { name: "登录", exact: true }),
  ).toBeVisible();
  await page.goto("/");
  await expect(login).toBeVisible();
  await expect(page.getByRole("navigation")).toHaveCount(0);
});
