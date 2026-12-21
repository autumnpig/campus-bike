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

test("调度记录筛选、归因、撤销审计与历史只读回放", async ({ page }) => {
  await login(page);

  await rebuildToSevenTwentyNine(page);
  const archivedRoundId = (await runtimeValue(page, "轮次").innerText()).trim();
  await stepMinutes(page, 7);
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:36:00");

  // 先归档一个确实含方案执行的轮次，再在当前活动轮次重放同样步骤，保证本 spec 自洽。
  await rebuildToSevenTwentyNine(page);
  const activeRoundId = (await runtimeValue(page, "轮次").innerText()).trim();
  expect(activeRoundId).not.toBe(archivedRoundId);
  await stepMinutes(page, 7);
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:36:00");

  await page.getByRole("link", { name: "调度记录" }).click();
  await expect(page).toHaveURL("/dispatch-records");
  await expect(page.getByRole("heading", { name: "调度记录" })).toBeVisible();

  const planRows = page.locator("tr[data-plan-id]");
  await expect(planRows.first()).toBeVisible();
  const initialPlanCount = await planRows.count();
  expect(initialPlanCount).toBeGreaterThan(0);

  const filterForm = page.locator('form[aria-label="调度记录筛选"]');
  await page.locator('input[name="fromDate"]').fill("2026-12-21");
  await page.locator('input[name="toDate"]').fill("2026-12-21");
  await page.locator('select[name="source"]').selectOption("EVENT");
  await page.locator('select[name="state"]').selectOption("SUCCESS");
  await filterForm.getByRole("button", { name: "筛选" }).click();
  await expect
    .poll(async () => {
      const texts = await page
        .locator("tr[data-plan-id] span[data-plan-state]")
        .allInnerTexts();
      return texts.length > 0 && texts.every((text) => text.includes("成功"));
    })
    .toBe(true);
  const filteredStates = await page
    .locator("tr[data-plan-id] span[data-plan-state]")
    .allInnerTexts();
  expect(filteredStates.length).toBeGreaterThan(0);
  for (const text of filteredStates) {
    expect(text).toContain("成功");
  }
  for (const text of await page
    .locator("tr[data-plan-id] td:nth-child(4)")
    .allInnerTexts()) {
    expect(text).toContain("作息事件");
  }

  await page.locator('input[name="fromDate"]').fill("2026-12-22");
  await page.locator('input[name="toDate"]').fill("2026-12-22");
  await page.locator('select[name="source"]').selectOption("");
  await page.locator('select[name="state"]').selectOption("");
  await filterForm.getByRole("button", { name: "筛选" }).click();
  await expect(
    page.getByText("筛选无结果：当前筛选条件下暂无调度记录。"),
  ).toBeVisible();
  await filterForm.getByRole("button", { name: "重置" }).click();
  await expect(planRows.first()).toBeVisible();

  const settledRow = planRows
    .filter({ has: page.locator('span[data-plan-state="SUCCESS"]') })
    .first();
  await expect(settledRow).toBeVisible();
  const settledPlanId = (await settledRow.getAttribute("data-plan-id")) ?? "";
  expect(settledPlanId).not.toBe("");
  await settledRow.getByRole("button", { name: "展开" }).click();
  const settledDetail = page.locator(`[data-plan-detail="${settledPlanId}"]`);
  await expect(settledDetail).toBeVisible();
  await expect(settledDetail.getByText("受理状态与实际送达量")).toBeVisible();
  await expect(settledDetail).toContainText("已认领（受理量，辆）");
  await expect(settledDetail).toContainText("实际已送达（辆）");
  await expect(settledDetail.locator("[data-progress-state]")).toHaveText(
    "成功",
  );

  const effects = settledDetail.locator(
    'section[aria-label="方案效果归因对比"]',
  );
  await expect(effects).toBeVisible();
  await expect(
    effects.getByText("需求生成基线时刻", { exact: false }),
  ).toBeVisible();
  await expect(
    effects.getByText("结算终态时刻", { exact: false }),
  ).toBeVisible();
  await expect(effects.locator("[data-metric]")).toHaveCount(4);
  await expect(
    effects.locator('[data-metric="completion-rate"]'),
  ).toContainText("%");
  await expect(effects.locator('[data-metric="traveled-m"]')).toContainText(
    " m",
  );
  await expect(
    effects.locator("table.station-effects-table tbody tr").first(),
  ).toBeVisible();
  await expect(effects.locator("table.station-effects-table")).toContainText(
    "仅本方案归因终态缺口（辆）",
  );

  const tripCards = settledDetail.locator("article.trip-card");
  await expect(tripCards.first()).toBeVisible();
  const firstTrip = tripCards.first();
  const allocationRows = firstTrip.locator(
    'table.inner-table caption:text-is("任务分配")',
  );
  await expect(allocationRows).toBeVisible();
  const allocationCount = await firstTrip
    .locator("table.inner-table tbody tr")
    .count();
  expect(allocationCount).toBeGreaterThan(0);
  const batches = firstTrip.locator(".batch");
  await expect(batches.first()).toBeVisible();
  await expect(batches.first()).toContainText(/重试额度 \d+\/3/);

  await firstTrip.getByRole("button", { name: "查看路线" }).click();
  await expect(page.getByTestId("route-layer")).toBeVisible();
  await expect(
    page.getByText("当前路线：趟次", { exact: false }),
  ).toBeVisible();
  expect(await page.locator("[data-route-leg]").count()).toBeGreaterThan(0);
  await expect(page.locator("[data-route-arrow]").first()).toBeVisible();
  await expect(page.locator("[data-stop-badge]")).toHaveCount(allocationCount);

  const pendingRow = planRows
    .filter({ has: page.locator('span[data-plan-state="PENDING"]') })
    .first();
  await expect(pendingRow).toBeVisible();
  const pendingPlanId = (await pendingRow.getAttribute("data-plan-id")) ?? "";
  expect(pendingPlanId).not.toBe("");
  await pendingRow.getByRole("button", { name: "展开" }).click();
  const pendingDetail = page.locator(`[data-plan-detail="${pendingPlanId}"]`);
  await expect(pendingDetail).toBeVisible();
  await pendingDetail
    .locator('input[name="revokeReason"]')
    .fill("T35 验收撤销待执行方案");
  await pendingDetail.getByRole("button", { name: "撤销方案" }).click();
  await expect(pendingDetail.locator(".success")).toContainText(
    "撤销请求已受理",
  );
  await expect(
    pendingDetail.getByText("已请求撤销，未发车余量将停止", {
      exact: true,
    }),
  ).toBeVisible();
  await expect(
    pendingDetail.locator('div[aria-label="撤销补偿进度"]'),
  ).toBeVisible();

  await page.reload();
  await expect(page.getByRole("heading", { name: "调度记录" })).toBeVisible();
  await expect(
    page.locator(`tr[data-plan-id="${pendingPlanId}"] span[data-plan-state]`),
  ).toContainText("已请求撤销");

  await page.locator('input[name="auditPlanId"]').fill(pendingPlanId);
  await page.getByRole("button", { name: "查询审计流水" }).click();
  const auditTable = page.locator("table.audit-table");
  await expect(auditTable).toBeVisible();
  await expect(auditTable).toContainText("PLAN_REVOKE");
  await expect(auditTable).toContainText(pendingPlanId);
  const auditRequestId = (
    await auditTable
      .locator("tbody tr")
      .first()
      .locator("td")
      .nth(5)
      .innerText()
  ).trim();
  expect(auditRequestId.length).toBeGreaterThan(0);

  await page.locator('input[name="operationRequestId"]').fill(auditRequestId);
  await page.getByRole("button", { name: "核实结果" }).click();
  const operationResult = page.locator('dl[aria-label="操作核实结果"]');
  await expect(operationResult).toBeVisible();
  await expect(operationResult).toContainText(auditRequestId);
  await expect(operationResult).toContainText("已成功");

  const replaySelect = page.locator('select[name="replayRound"]');
  await expect(
    replaySelect.locator(`option[value="${archivedRoundId}"]`),
  ).toHaveCount(1);
  await replaySelect.selectOption(archivedRoundId);
  const banner = page.locator('section[aria-label="历史回放状态"]');
  await expect(banner).toBeVisible();
  await expect(banner).toContainText("历史回放（只读）");
  await expect(banner).toContainText(archivedRoundId);
  await expect(
    page.getByText("（历史回放轮次", { exact: false }),
  ).toBeVisible();

  const replayControls = page.getByRole("group", { name: "历史回放控制" });
  await expect(
    replayControls.getByRole("button", { name: "播放" }),
  ).toBeEnabled();
  await expect(
    replayControls.getByRole("button", { name: "上一步" }),
  ).toBeDisabled();
  await expect(
    replayControls.getByRole("button", { name: "下一步" }),
  ).toBeEnabled();
  const replayTime = banner
    .locator(".replay-item")
    .filter({ hasText: "当前步进时刻" });
  const beforeNext = await replayTime.innerText();
  await replayControls.getByRole("button", { name: "下一步" }).click();
  await expect.poll(() => replayTime.innerText()).not.toBe(beforeNext);

  await replayControls.getByRole("button", { name: "播放" }).click();
  await expect(
    page.getByText("正在播放历史回放", { exact: false }).first(),
  ).toBeVisible();
  await expect(
    replayControls.getByRole("button", { name: "暂停" }),
  ).toBeEnabled();
  await replayControls.getByRole("button", { name: "暂停" }).click();
  await expect(
    replayControls.getByRole("button", { name: "暂停" }),
  ).toBeDisabled();
  const beforePrev = await replayTime.innerText();
  await replayControls.getByRole("button", { name: "上一步" }).click();
  await expect.poll(() => replayTime.innerText()).not.toBe(beforePrev);

  const replayPlanRow = page
    .locator("tr[data-plan-id]")
    .filter({ has: page.locator('span[data-plan-state="SUCCESS"]') })
    .first();
  await expect(replayPlanRow).toBeVisible();
  await replayPlanRow.getByRole("button", { name: "展开" }).click();
  const replayPlanId = (await replayPlanRow.getAttribute("data-plan-id")) ?? "";
  expect(replayPlanId).not.toBe("");
  const replayDetail = page.locator(`[data-plan-detail="${replayPlanId}"]`);
  await expect(replayDetail).toBeVisible();
  await expect(
    replayDetail.getByText("历史回放（只读），禁止撤销方案。").first(),
  ).toBeVisible();
  await expect(
    replayDetail.getByRole("button", { name: "撤销方案" }),
  ).toBeDisabled();
  await expect(
    replayDetail.getByText("历史回放（只读），禁止人工重试。").first(),
  ).toBeVisible();

  await replayControls.getByRole("button", { name: "退出回放" }).click();
  await expect(banner).toBeHidden();
  await expect(replaySelect).toHaveValue(activeRoundId);
  await expect(
    page.getByText("当前为活动轮次；选择历史归档轮次进入只读回放。"),
  ).toBeVisible();
  await expect(page.locator("tr[data-plan-id]").first()).toBeVisible();
  const activeSettledRow = page
    .locator("tr[data-plan-id]")
    .filter({ has: page.locator('span[data-plan-state="SUCCESS"]') })
    .first();
  await activeSettledRow.getByRole("button", { name: "展开" }).click();
  const activePlanId =
    (await activeSettledRow.getAttribute("data-plan-id")) ?? "";
  const activeDetail = page.locator(`[data-plan-detail="${activePlanId}"]`);
  await expect(activeDetail).toBeVisible();
  await expect(
    activeDetail.getByRole("button", { name: "撤销方案" }),
  ).toBeEnabled();
});
