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
  const previousRoundId = (await runtimeValue(page, "轮次").innerText()).trim();
  await openControls(page);
  await page.getByRole("button", { name: "场景重建…" }).click();
  const dialog = page.getByRole("dialog", { name: "重建场景轮次" });
  await expect(dialog).toBeVisible();
  await expect(dialog.locator('dl[aria-label="在途摘要"]')).toBeVisible();

  const quickStart = dialog.getByRole("button", { name: "早课起点 07:29" });
  await quickStart.click();
  await expect(quickStart).toHaveAttribute("aria-pressed", "true");
  await expect(
    dialog.getByText("将提交起点：", { exact: false }),
  ).toContainText("2026-12-21T07:29:00+08:00");

  const confirm = dialog.getByRole("button", { name: "确认重建轮次" });
  await expect(confirm).toBeDisabled();
  await dialog.getByRole("checkbox", { name: /我已核对在途/ }).check();
  await expect(confirm).toBeEnabled();
  const observedDashboardRounds: string[] = [];
  const onResponse = async (response: {
    request: () => { method: () => string };
    url: () => string;
    status: () => number;
    json: () => Promise<unknown>;
  }) => {
    if (
      response.request().method() === "GET" &&
      new URL(response.url()).pathname === "/api/v1/dashboard" &&
      response.status() === 200
    ) {
      try {
        const body = (await response.json()) as {
          data?: { roundId?: string };
        };
        if (typeof body.data?.roundId === "string") {
          observedDashboardRounds.push(body.data.roundId);
        }
      } catch {
        // 忽略非 JSON 响应。
      }
    }
  };
  page.on("response", onResponse);
  try {
    const rebuildResponsePromise = page.waitForResponse(
      (response) =>
        response.request().method() === "POST" &&
        new URL(response.url()).pathname === "/api/v1/simulation/rounds" &&
        response.status() === 201,
    );
    await confirm.click();
    const rebuildJson = (await (await rebuildResponsePromise).json()) as {
      data: { roundId: string };
    };
    const rebuiltRoundId = rebuildJson.data.roundId;
    expect(rebuiltRoundId).not.toBe(previousRoundId);
    await expect(dialog).toBeHidden();
    await expect(runtimeValue(page, "轮次")).toHaveText(rebuiltRoundId);
    await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:29:00");
    // 等待首页自身发出的 GET /api/v1/dashboard 拿到与重建返回值完全一致的新轮次快照。
    await expect
      .poll(() => observedDashboardRounds.includes(rebuiltRoundId))
      .toBe(true);
  } finally {
    page.off("response", onResponse);
  }
}

async function stepOnce(page: Page) {
  const controls = await openControls(page);
  const before = await runtimeValue(page, "仿真时刻").innerText();
  const step = controls.getByRole("button", { name: "单步 60 秒" });
  await expect(step).toBeEnabled();
  await step.click();
  await expect
    .poll(() => runtimeValue(page, "仿真时刻").innerText())
    .not.toBe(before);
}

test("调度首页在 07:30 触发事件预调度并支持上报、模式与暂停单步联动", async ({
  page,
}) => {
  await login(page);
  await rebuildToSevenTwentyNine(page);

  const counts = page.locator('dl[aria-label="全校车辆统计"]');
  await expect(page.locator("g.station[data-station-id]")).toHaveCount(24);
  await expect
    .poll(async () => {
      const texts = await counts.locator("dd").allInnerTexts();
      if (texts.length < 3) {
        return null;
      }
      const values = texts.map((value) => Number(value.trim()));
      return values.every((value) => Number.isFinite(value))
        ? {
            sum: values[0] + values[1],
            total: values[2],
            atStation: values[0],
            inTransit: values[1],
          }
        : null;
    })
    .toEqual({ sum: 720, total: 720, atStation: 720, inTransit: 0 });
  await expect(
    page.getByRole("button", { name: /确认执行|修改库存|盘点/ }),
  ).toHaveCount(0);
  await expect(page.locator("main input[type='number']")).toHaveCount(0);

  await stepOnce(page);
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:30:00");
  await closeControls(page);

  const tasks = page.getByTestId("task-item");
  await expect(tasks.first()).toBeVisible();
  const firstTask = tasks.first();
  await expect(firstTask).toContainText("作息事件");
  await expect(firstTask).toContainText("截止");
  await expect(firstTask).toContainText("需求");
  await expect(firstTask).toContainText("已认领未完成");
  await expect(firstTask).toContainText("已送达");
  await expect(firstTask).toContainText("可认领");
  await expect(firstTask).toContainText("认领车辆");
  await expect(page.locator("g.truck[data-truck-code]")).toHaveCount(3);
  await expect
    .poll(async () => {
      const values = (await counts.locator("dd").allInnerTexts()).map((value) =>
        Number(value.trim()),
      );
      return values[0] + values[1];
    })
    .toBe(720);

  await firstTask.click();
  await expect(firstTask).toHaveAttribute("aria-pressed", "true");
  await expect(page.getByTestId("station-detail")).toContainText("净缺口");

  const stationMarker = page
    .locator('g.station[data-station-code="S01"]')
    .first();
  await stationMarker.locator("circle.station-hit").click({ force: true });
  const drawer = page.getByTestId("station-drawer");
  await expect(drawer).toBeVisible();
  await expect(drawer).toContainText("S01");
  await expect(drawer).toContainText("现存量（只读，辆）");
  await page.getByRole("button", { name: "关闭站点详情" }).click();
  await expect(drawer).toBeHidden();

  const controls = await openControls(page);
  await controls.getByRole("button", { name: "启动/恢复" }).click();
  await expect(runtimeValue(page, "运行状态")).toContainText("运行中");
  const stepButton = controls.getByRole("button", { name: "单步 60 秒" });
  await expect(stepButton).toBeDisabled();
  await expect(
    controls.getByText("仅暂停状态可单步推进，当前为运行中。"),
  ).toBeVisible();
  await closeControls(page);

  await page.getByRole("button", { name: "上报缺口/积压" }).click();
  await page.getByLabel("上报站点").selectOption({ label: "S02 文园东" });
  await page.getByRole("button", { name: "提交上报" }).click();
  const reportNotice = page.locator(".task-pool .notice--success");
  await expect(reportNotice).toContainText("上报结果");
  await expect(reportNotice).toContainText("结果码 0");

  const pausedControls = await openControls(page);
  await pausedControls.getByRole("button", { name: "暂停" }).click();
  await expect(runtimeValue(page, "运行状态")).toContainText("已暂停");
  await expect(
    pausedControls.getByRole("button", { name: "单步 60 秒" }),
  ).toBeEnabled();
  await expect(
    pausedControls.getByText("仅暂停状态可单步推进，当前为已暂停。"),
  ).toBeHidden();

  const modeButton = pausedControls.getByRole("button", {
    name: "切换为手动发起",
  });
  await modeButton.click();
  await expect(
    page.getByText("手动模式：在途趟次继续运输，不再自动生成与发车。"),
  ).toBeVisible();
  await expect(
    pausedControls.getByRole("button", { name: "切换为自动派车" }),
  ).toBeVisible();
  await pausedControls.getByRole("button", { name: "切换为自动派车" }).click();
  await expect(
    page.getByText("手动模式：在途趟次继续运输，不再自动生成与发车。"),
  ).toBeHidden();
  await expect(
    pausedControls.getByRole("button", { name: "切换为手动发起" }),
  ).toBeVisible();
});
