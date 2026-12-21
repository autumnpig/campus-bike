import { expect, type Page, test } from "@playwright/test";

function adminPassword(): string {
  const password = process.env.CAMPUS_E2E_ADMIN_PASSWORD;
  if (!password) {
    throw new Error("缺少 CAMPUS_E2E_ADMIN_PASSWORD");
  }
  return password;
}

function runtimeValue(page: Page, label: string) {
  return page
    .locator('dl[aria-label="仿真运行状态"] div')
    .filter({ has: page.locator("dt", { hasText: label }) })
    .locator("dd");
}

async function login(page: Page) {
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "校骑潮汐" })).toBeVisible();
  const loginButton = page.getByRole("button", {
    name: "登录",
    exact: true,
  });
  await expect(loginButton).toBeEnabled();
  await page.getByLabel("账号").fill("admin");
  await page.getByLabel("密码").fill(adminPassword());
  await loginButton.click();
  await expect(page).toHaveURL("/");
  await expect(page.getByRole("heading", { name: "调度首页" })).toBeVisible();
}

async function openControls(page: Page) {
  const panel = page.getByRole("group", { name: "仿真控制操作" });
  if (!(await panel.isVisible())) {
    await page.locator("summary").filter({ hasText: "仿真控制" }).click();
  }
  await expect(panel).toBeVisible();
  return panel;
}

async function closeControls(page: Page) {
  const panel = page.getByRole("group", { name: "仿真控制操作" });
  if (await panel.isVisible()) {
    await page.locator("summary").filter({ hasText: "仿真控制" }).click();
  }
  await expect(panel).toBeHidden();
}

async function rebuildToSevenTwentyNine(page: Page) {
  await openControls(page);
  await page.getByRole("button", { name: "场景重建…" }).click();
  const dialog = page.getByRole("dialog", { name: "重建场景轮次" });
  await expect(dialog).toBeVisible();
  await expect(dialog.locator('dl[aria-label="在途摘要"]')).toBeVisible();
  const quickStart = dialog.getByRole("button", { name: "早课起点 07:29" });
  await quickStart.click();
  await expect(quickStart).toHaveAttribute("aria-pressed", "true");
  const confirm = dialog.getByRole("button", { name: "确认重建轮次" });
  await expect(confirm).toBeDisabled();
  await dialog.getByRole("checkbox", { name: /我已核对在途/ }).check();
  await expect(confirm).toBeEnabled();
  await confirm.click();
  await expect(dialog).toBeHidden();
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:29:00");
}

async function stepMinutes(page: Page, minutes: number) {
  const controls = await openControls(page);
  const step = controls.getByRole("button", { name: "单步 60 秒" });
  for (let index = 0; index < minutes; index += 1) {
    const before = await runtimeValue(page, "仿真时刻").innerText();
    await expect(step).toBeEnabled();
    await step.click();
    await expect
      .poll(() => runtimeValue(page, "仿真时刻").innerText())
      .not.toBe(before);
  }
  await closeControls(page);
}

async function expectLayoutAndFocus(page: Page, title: string) {
  await expect(
    page.getByRole("heading", { name: title, level: 1 }),
  ).toBeVisible();
  const main = page.locator("main.admin-page");
  await expect(main).toBeVisible();
  const headerBox = await page.locator("header.topbar").boundingBox();
  const mainBox = await main.boundingBox();
  expect(headerBox).not.toBeNull();
  expect(mainBox).not.toBeNull();
  expect(mainBox!.y).toBeGreaterThanOrEqual(
    headerBox!.y + headerBox!.height - 1,
  );
  const widths = await page.evaluate(() => ({
    document:
      document.documentElement.scrollWidth -
      document.documentElement.clientWidth,
    body: document.body.scrollWidth - document.body.clientWidth,
  }));
  expect(widths.document).toBeLessThanOrEqual(1);
  expect(widths.body).toBeLessThanOrEqual(1);
  const focusable = main
    .locator(
      "a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), summary, [tabindex]:not([tabindex='-1'])",
    )
    .first();
  await focusable.focus();
  const activeTag = await page.evaluate(
    () => document.activeElement?.tagName ?? "",
  );
  expect(activeTag).not.toBe("BODY");
  const outline = await page.evaluate(() => {
    const style = getComputedStyle(document.activeElement as Element);
    return { width: style.outlineWidth, style: style.outlineStyle };
  });
  expect(outline.style).not.toBe("none");
}

test("双分辨率布局、键盘焦点与离线无外网请求", async ({ page }) => {
  const requests: string[] = [];
  const failures: string[] = [];
  const pageErrors: string[] = [];
  const consoleErrors: string[] = [];
  const unauthorizedResponses: string[] = [];
  page.on("request", (request) => requests.push(request.url()));
  page.on("requestfailed", (request) =>
    failures.push(`${request.url()} ${request.failure()?.errorText ?? ""}`),
  );
  page.on("pageerror", (error) => pageErrors.push(error.message));
  page.on("response", (response) => {
    if (response.status() === 401) {
      unauthorizedResponses.push(new URL(response.url()).pathname);
    }
  });
  page.on("console", (message) => {
    if (message.type() === "error") {
      consoleErrors.push(message.text());
    }
  });

  await login(page);
  await rebuildToSevenTwentyNine(page);
  await stepMinutes(page, 14);
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:43:00");

  for (const [width, height, mapWidth, minMapHeight] of [
    [1366, 768, 970, 440],
    [1920, 1080, 1412, 620],
  ] as const) {
    await page.setViewportSize({ width, height });
    await page.goto("/");
    await expect(page.getByRole("heading", { name: "调度首页" })).toBeVisible();
    const map = page.locator("section").filter({
      has: page.getByRole("heading", { name: "校园地图" }),
    });
    const bounds = await map.boundingBox();
    expect(bounds?.width).toBe(mapWidth);
    expect(bounds?.height).toBeGreaterThanOrEqual(minMapHeight);
    await expect(page.getByRole("navigation")).toBeVisible();
    await expect(
      page.getByRole("group", { name: "仿真控制操作" }),
    ).toBeHidden();
    await expectLayoutAndFocus(page, "调度首页");

    await page.goto("/stations");
    await expect(page.getByRole("heading", { name: "站点管理" })).toBeVisible();
    await expect(
      page.locator('section[aria-label="站点筛选面板"]'),
    ).toBeVisible();
    await expectLayoutAndFocus(page, "站点管理");

    await page.goto("/dispatch-records");
    await expect(page.getByRole("heading", { name: "调度记录" })).toBeVisible();
    await expect(
      page.locator('section[aria-label="调度记录筛选"]'),
    ).toBeVisible();
    await expectLayoutAndFocus(page, "调度记录");
  }

  await page.goto("/");
  await expect(page.getByRole("heading", { name: "调度首页" })).toBeVisible();
  await expect(page.locator("g.station[data-station-id]")).toHaveCount(24);

  await page.goto("/stations");
  await expect(page.getByRole("heading", { name: "站点管理" })).toBeVisible();
  const stationRows = page.locator("table.station-table tbody tr");
  await expect(stationRows).toHaveCount(24);
  await stationRows
    .filter({ hasText: "S02" })
    .first()
    .getByRole("button", { name: "文园东" })
    .click();
  const rides = page.locator('section[aria-label="当天模拟借还曲线"]');
  await expect(rides).toBeVisible();
  await expect(
    rides.locator('[data-testid="rides-chart-host"] svg'),
  ).toBeVisible();

  await page.goto("/dispatch-records");
  await expect(page.getByRole("heading", { name: "调度记录" })).toBeVisible();
  await page.locator('select[name="state"]').selectOption("SUCCESS");
  await page
    .locator('form[aria-label="调度记录筛选"]')
    .getByRole("button", { name: "筛选" })
    .click();
  const settledRow = page
    .locator("tr[data-plan-id]")
    .filter({ has: page.locator('span[data-plan-state="SUCCESS"]') })
    .first();
  await expect(settledRow).toBeVisible();
  const planId = (await settledRow.getAttribute("data-plan-id")) ?? "";
  expect(planId).not.toBe("");
  await settledRow.getByRole("button", { name: "展开" }).click();
  const detail = page.locator(`[data-plan-detail="${planId}"]`);
  const effects = detail.locator('section[aria-label="方案效果归因对比"]');
  await expect(effects).toBeVisible();
  const trip = detail.locator("article.trip-card").first();
  await expect(trip).toBeVisible();
  await trip.getByRole("button", { name: "查看路线" }).click();
  await expect(page.getByTestId("route-layer")).toBeVisible();

  const external = requests.filter((url) => {
    if (url.startsWith("data:") || url.startsWith("blob:")) {
      return false;
    }
    const hostname = new URL(url).hostname;
    return hostname !== "127.0.0.1" && hostname !== "localhost";
  });
  expect(requests.length).toBeGreaterThan(0);
  expect(external).toEqual([]);
  expect(failures).toEqual([]);
  expect(pageErrors).toEqual([]);
  // 登录页匿名会话探测按契约返回 401（AUTH-01/02），浏览器会把该响应记为资源加载 console error；
  // 仅放行这条与 /auth/me 对应的预期 401，其余 console error 必须为 0。
  const expected401ConsoleErrors = consoleErrors.filter((message) =>
    message.includes("status of 401"),
  );
  expect(
    consoleErrors.filter((message) => !message.includes("status of 401")),
  ).toEqual([]);
  expect(expected401ConsoleErrors.length).toBeGreaterThan(0);
  expect(unauthorizedResponses.length).toBeGreaterThan(0);
  for (const path of unauthorizedResponses) {
    expect(path).toMatch(/^\/api\/v1\/auth\//);
  }
});
