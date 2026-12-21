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

async function selectStation(page: Page, rowText: string, stationName: string) {
  const policyResponse = page.waitForResponse((response) => {
    const url = new URL(response.url());
    return (
      response.request().method() === "GET" &&
      /\/api\/v1\/stations\/\d+\/policy$/.test(url.pathname)
    );
  });
  await page
    .locator("table.station-table tbody tr")
    .filter({ hasText: rowText })
    .first()
    .getByRole("button", { name: stationName })
    .click();
  await policyResponse;
}

test("站点管理筛选、只读库存、策略校验与恢复、事件与车队配置", async ({
  page,
}) => {
  await login(page);
  await rebuildToSevenTwentyNine(page);
  await stepMinutes(page, 1);
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:30:00");

  await page.getByRole("link", { name: "站点管理" }).click();
  await expect(page).toHaveURL("/stations");
  await expect(page.getByRole("heading", { name: "站点管理" })).toBeVisible();

  const stationRows = page.locator("table.station-table tbody tr");
  await expect(stationRows).toHaveCount(24);

  const areaSelect = page.locator('select[name="area"]');
  await areaSelect.selectOption("EAST");
  await expect(stationRows).toHaveCount(8);
  for (const text of await stationRows.allInnerTexts()) {
    expect(text).toContain("东苑");
  }

  await areaSelect.selectOption("");
  await page.locator('input[name="keyword"]').fill("S01");
  await page
    .locator('form[aria-label="站点筛选"]')
    .getByRole("button", { name: "筛选" })
    .click();
  await expect(stationRows).toHaveCount(1);
  await expect(stationRows.first()).toContainText("S01");
  await page
    .locator('form[aria-label="站点筛选"]')
    .getByRole("button", { name: "重置" })
    .click();
  await expect(stationRows).toHaveCount(24);
  await expect(
    page.locator("table.station-table td.threshold-cell").filter({
      hasText: "—",
    }),
  ).toHaveCount(0);

  const s02Row = stationRows.filter({ hasText: "S02" }).first();
  await selectStation(page, "S02", "文园东");
  const detail = page.locator('section[aria-label="站点详情与编辑"]');
  await expect(detail.locator('dl[aria-label="只读库存快照"]')).toBeVisible();
  await expect(detail.locator('dl[aria-label="只读库存快照"]')).toContainText(
    "S02 · 文园东",
  );
  await expect(detail.locator("input[name='onHand']")).toHaveCount(0);
  await expect(
    detail.locator('dl[aria-label="只读库存快照"] input'),
  ).toHaveCount(0);
  await expect(detail).toContainText(
    "库存与预留仅只读展示，由借还与调度执行更新，此处不可修改。",
  );

  const eventsSection = page.locator(
    'section[aria-label="作息事件与调度车队"]',
  );
  await expect(eventsSection).toBeVisible();
  const eventRows = eventsSection.locator("table.event-table tbody tr");
  await expect(eventRows.filter({ hasText: "上课" }).first()).toContainText(
    "08:00",
  );

  const fleet = eventsSection.locator('section[aria-label="调度车队配置"]');
  const truckRows = fleet.locator("table.truck-table tbody tr");
  await expect(truckRows).toHaveCount(3);
  // 标准场景定义车号 T01–T03，后端启动时归一化前导零为 T1–T3；按标准三车集合校验。
  const truckCodes = (
    await truckRows.locator("td:first-child").allInnerTexts()
  ).map((value) => value.trim());
  expect(truckCodes).toEqual(["T1", "T2", "T3"]);
  const capacityInputs = truckRows.locator("input.capacity-input");
  await expect(capacityInputs).toHaveCount(3);
  for (let index = 0; index < 3; index += 1) {
    await expect(capacityInputs.nth(index)).toHaveValue("20");
    await expect(capacityInputs.nth(index)).toBeDisabled();
  }
  for (let index = 0; index < 3; index += 1) {
    await expect(
      truckRows.nth(index).getByRole("button", { name: "停用" }),
    ).toBeDisabled();
  }
  await expect(fleet.getByRole("note")).toHaveCount(3);
  await expect(fleet.getByRole("note").first()).toContainText(
    "仅空闲空载可改容/停用",
  );

  const policyForm = page.locator('form[aria-label="编辑站点策略"]');
  const baseTargetInput = policyForm.locator('input[name="baseTarget"]');
  await expect(baseTargetInput).toHaveValue("24");
  await baseTargetInput.fill("");
  await policyForm.getByRole("button", { name: "保存策略" }).click();
  await expect(
    policyForm.locator(".field-error").filter({
      hasText: "基础目标必须为不小于 1 的整数。",
    }),
  ).toBeVisible();

  await baseTargetInput.fill("20");
  const invalidResponse = page.waitForResponse(
    (response) =>
      response.url().includes("/policy") &&
      response.request().method() === "PATCH",
  );
  await policyForm.getByRole("button", { name: "保存策略" }).click();
  const badResponse = await invalidResponse;
  expect(badResponse.status()).toBe(400);
  expect((await badResponse.json()).code).toBe(1001);
  await expect(
    policyForm.getByRole("alert").filter({ hasText: "按容量换算后必须满足" }),
  ).toContainText("请求编号");

  await baseTargetInput.fill("26");
  const validResponse = page.waitForResponse(
    (response) =>
      response.url().includes("/policy") &&
      response.request().method() === "PATCH",
  );
  await policyForm.getByRole("button", { name: "保存策略" }).click();
  expect((await validResponse).status()).toBe(200);
  await expect(policyForm.getByRole("status")).toContainText(
    "已保存站点目标与阈值策略。",
  );
  await expect(s02Row.locator("td").nth(8)).toHaveText("26");

  await page.reload();
  await expect(page.getByRole("heading", { name: "站点管理" })).toBeVisible();
  await expect(stationRows).toHaveCount(24);
  await expect(
    page.locator("table.station-table td.threshold-cell").filter({
      hasText: "—",
    }),
  ).toHaveCount(0);
  await selectStation(page, "S02", "文园东");
  await expect(
    page.locator('form[aria-label="编辑站点策略"] input[name="baseTarget"]'),
  ).toHaveValue("26");

  const restoreBaseTarget = page.locator(
    'form[aria-label="编辑站点策略"] input[name="baseTarget"]',
  );
  await restoreBaseTarget.fill("24");
  const restoreResponse = page.waitForResponse(
    (response) =>
      response.url().includes("/policy") &&
      response.request().method() === "PATCH",
  );
  await page
    .locator('form[aria-label="编辑站点策略"]')
    .getByRole("button", { name: "保存策略" })
    .click();
  expect((await restoreResponse).status()).toBe(200);
  await expect(page.locator('form[aria-label="编辑站点策略"]')).toContainText(
    "已保存站点目标与阈值策略。",
  );
  await expect(restoreBaseTarget).toHaveValue("24");

  await page.reload();
  await expect(page.getByRole("heading", { name: "站点管理" })).toBeVisible();
  await expect(stationRows).toHaveCount(24);
  await expect(
    page.locator("table.station-table td.threshold-cell").filter({
      hasText: "—",
    }),
  ).toHaveCount(0);
  await selectStation(page, "S02", "文园东");
  await expect(
    page.locator('form[aria-label="编辑站点策略"] input[name="baseTarget"]'),
  ).toHaveValue("24");

  const refreshedEvents = page.locator(
    'section[aria-label="作息事件与调度车队"]',
  );
  await expect(
    refreshedEvents
      .locator("table.event-table tbody tr")
      .filter({ hasText: "上课" })
      .first(),
  ).toBeVisible();

  const eventName = `T35 作息事件 ${Date.now()}`;
  await refreshedEvents.getByRole("button", { name: "新增作息事件" }).click();
  let dialog = page.getByRole("dialog", { name: "新增作息事件" });
  await expect(dialog).toBeVisible();
  await dialog.locator('input[name="name"]').fill(eventName);
  await dialog.locator('input[name="localTime"]').fill("10:00:00");
  await dialog
    .locator('select[name="target-station-0"]')
    .selectOption({ label: "S02 · 文园东" });
  await dialog.locator('select[name="target-mode-0"]').selectOption("DELTA");
  await dialog.locator('input[name="target-value-0"]').fill("2");
  await dialog
    .locator('input[name="target-rationale-0"]')
    .fill("T35 相对目标实时预览");
  await expect(dialog.locator(".effective-preview")).toContainText(
    "基础目标 24 + 调整量 2 = 26",
  );
  await expect(dialog.locator(".effective-preview")).toContainText(
    "站点容量 60 辆",
  );
  await expect(dialog.getByText(/提前 30 分钟生效/)).toContainText("09:30:00");

  const monday = dialog.locator('input[name="weekday-1"]');
  const sunday = dialog.locator('input[name="weekday-7"]');
  await expect(monday).toBeChecked();
  await expect(sunday).not.toBeChecked();
  await monday.uncheck();
  await sunday.check();

  await dialog.locator('input[name="target-rationale-0"]').fill("");
  await dialog.getByRole("button", { name: "创建事件" }).click();
  await expect(
    dialog.locator(".field-error").filter({
      hasText: "请填写目标依据说明。",
    }),
  ).toBeVisible();
  await dialog
    .locator('input[name="target-rationale-0"]')
    .fill("T35 相对目标实时预览");
  await dialog.getByRole("button", { name: "创建事件" }).click();
  await expect(dialog).toBeHidden();
  await expect(refreshedEvents.locator(".success")).toContainText(
    `已保存作息事件「${eventName}」。`,
  );
  const createdRow = refreshedEvents
    .locator("table.event-table tbody tr")
    .filter({ hasText: eventName });
  await expect(createdRow).toBeVisible();
  await expect(createdRow).toContainText("周二");
  await expect(createdRow).toContainText("周日");
  await expect(createdRow).not.toContainText("周一");

  await createdRow.getByRole("button", { name: "停用" }).click();
  await expect(refreshedEvents.locator(".success")).toContainText(
    `已停用作息事件「${eventName}」。`,
  );
  await expect(createdRow).toContainText("已停用");
  await createdRow.getByRole("button", { name: "启用" }).click();
  await expect(refreshedEvents.locator(".success")).toContainText(
    `已启用作息事件「${eventName}」。`,
  );
  await expect(createdRow).toContainText("已启用");

  await refreshedEvents.getByRole("button", { name: "新增作息事件" }).click();
  dialog = page.getByRole("dialog", { name: "新增作息事件" });
  await expect(dialog).toBeVisible();
  await dialog.locator('input[name="name"]').fill("T35 冲突事件");
  await dialog.locator('input[name="localTime"]').fill("10:00:00");
  await dialog
    .locator('select[name="target-station-0"]')
    .selectOption({ label: "S02 · 文园东" });
  await dialog.locator('select[name="target-mode-0"]').selectOption("DELTA");
  await dialog.locator('input[name="target-value-0"]').fill("2");
  await dialog.locator('input[name="target-rationale-0"]').fill("T35 冲突校验");
  await dialog.getByRole("button", { name: "创建事件" }).click();
  const conflictBanner = dialog
    .locator(".error-banner")
    .filter({ hasText: "同站点同星期同截止时间已存在启用中的作息事件" });
  await expect(conflictBanner).toBeVisible();
  await expect(conflictBanner).toContainText("2004");
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(dialog).toBeHidden();

  await stepMinutes(page, 12);
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:42:00");

  await page.reload();
  await expect(page.getByRole("heading", { name: "站点管理" })).toBeVisible();
  await expect(stationRows).toHaveCount(24);
  await selectStation(page, "S02", "文园东");
  const rides = page.locator('section[aria-label="当天模拟借还曲线"]');
  await expect(rides).toBeVisible();
  await expect(rides.locator(".data-table tbody tr").first()).toBeVisible();
  await expect(
    rides.locator('[data-testid="rides-chart-host"] svg'),
  ).toBeVisible();
  await expect(rides.locator(".summary")).toContainText("借出");
  await expect(rides.locator(".summary")).toContainText("归还");
});
