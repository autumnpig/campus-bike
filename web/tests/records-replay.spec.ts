import { type ChildProcessWithoutNullStreams, spawn } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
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

function findMysqlConnectorJar(): string {
  const baseDir = path.join(
    os.homedir(),
    ".m2",
    "repository",
    "com",
    "mysql",
    "mysql-connector-j",
  );
  if (!fs.existsSync(baseDir)) {
    throw new Error(`未找到 mysql-connector-j 本地仓库目录：${baseDir}`);
  }
  const versions = fs.readdirSync(baseDir).sort().reverse();
  for (const version of versions) {
    const candidate = path.join(
      baseDir,
      version,
      `mysql-connector-j-${version}.jar`,
    );
    if (fs.existsSync(candidate)) {
      return candidate;
    }
  }
  throw new Error(`未在 ${baseDir} 找到 mysql-connector-j JAR`);
}

interface RowLockHandle {
  release: () => Promise<void>;
}

async function acquireStationInventoryRowLockUntilFailure(
  runId: string,
  stationId: string,
  batchId: string,
): Promise<RowLockHandle> {
  const workDir = path.resolve(process.cwd(), "../.work/e2e-lock");
  fs.mkdirSync(workDir, { recursive: true });
  const sourcePath = path.join(workDir, "LockHolder.java");
  fs.writeFileSync(
    sourcePath,
    `import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

public class LockHolder {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("DB_E2E_URL");
    String user = System.getenv("DB_E2E_USER");
    String password = System.getenv("DB_E2E_PASSWORD");
    long runId = Long.parseLong(args[0]);
    long stationId = Long.parseLong(args[1]);
    long batchId = Long.parseLong(args[2]);
    try (Connection conn = DriverManager.getConnection(url, user, password);
        Connection observer = DriverManager.getConnection(url, user, password)) {
      conn.setAutoCommit(false);
      try (PreparedStatement ps = conn.prepareStatement(
          "SELECT id FROM station_inventory WHERE run_id = ? AND station_id = ? FOR UPDATE")) {
        ps.setLong(1, runId);
        ps.setLong(2, stationId);
        try (ResultSet rs = ps.executeQuery()) {
          if (!rs.next()) {
            throw new IllegalStateException("未找到 station_inventory 行");
          }
        }
      }
      System.out.println("LOCKED");
      System.out.flush();
      long deadline = System.currentTimeMillis() + 6_000L;
      while (System.currentTimeMillis() < deadline) {
        try (PreparedStatement check = observer.prepareStatement(
            "SELECT COUNT(*) FROM batch_failure WHERE batch_id = ?")) {
          check.setLong(1, batchId);
          try (ResultSet rs = check.executeQuery()) {
            if (rs.next() && rs.getLong(1) > 0) {
              break;
            }
          }
        }
        Thread.sleep(100);
      }
      conn.rollback();
    }
  }
}
`,
    "utf8",
  );

  const javaBin = process.env.JAVA_HOME
    ? path.join(process.env.JAVA_HOME, "bin", "java")
    : "java";
  const mysqlJar = findMysqlConnectorJar();
  const child: ChildProcessWithoutNullStreams = spawn(
    javaBin,
    ["-cp", mysqlJar, sourcePath, runId, stationId, batchId],
    { env: process.env },
  );

  await new Promise<void>((resolve, reject) => {
    let stdout = "";
    let stderr = "";
    const timer = setTimeout(() => {
      child.kill("SIGTERM");
      reject(
        new Error(`等待 MySQL 行锁超时：stdout=${stdout} stderr=${stderr}`),
      );
    }, 15_000);
    child.stdout.on("data", (chunk: Buffer) => {
      stdout += chunk.toString("utf8");
      if (stdout.includes("LOCKED")) {
        clearTimeout(timer);
        resolve();
      }
    });
    child.stderr.on("data", (chunk: Buffer) => {
      stderr += chunk.toString("utf8");
    });
    child.once("exit", (code) => {
      clearTimeout(timer);
      if (!stdout.includes("LOCKED")) {
        reject(new Error(`LockHolder 提前退出 code=${code} stderr=${stderr}`));
      }
    });
  });

  return {
    release: async () => {
      await new Promise<void>((resolve) => {
        child.once("exit", () => resolve());
        child.stdin.end("\n");
        setTimeout(() => {
          if (!child.killed) {
            child.kill("SIGTERM");
          }
          resolve();
        }, 5_000);
      });
      fs.rmSync(workDir, { recursive: true, force: true });
    },
  };
}

test("真实锁等待超时触发批次失败追踪、操作编号核实与重试恢复", async ({
  page,
}) => {
  await login(page);
  await rebuildToSevenTwentyNine(page);
  const roundId = (await runtimeValue(page, "轮次").innerText()).trim();
  await stepMinutes(page, 1);
  await expect(runtimeValue(page, "仿真时刻")).toHaveText("07:30:00");

  // 通过真实后端接口查询刚刚生成的 PENDING 装车批次信息（零直接改库）。
  const targetBatch = await page.evaluate(async () => {
    const plansRes = await fetch("/api/v1/plans?size=20", {
      credentials: "same-origin",
      cache: "no-store",
    });
    const plansJson = (await plansRes.json()) as {
      data: { items: Array<{ id: string; state: string }> };
    };
    const pendingPlan = plansJson.data.items.find(
      (item) => item.state === "PENDING",
    );
    if (!pendingPlan) {
      return null;
    }
    const progressRes = await fetch(
      `/api/v1/plans/${pendingPlan.id}/progress`,
      {
        credentials: "same-origin",
        cache: "no-store",
      },
    );
    const progressJson = (await progressRes.json()) as {
      data: {
        planId: string;
        trips: Array<{
          id: string;
          truckId: string;
          batches: Array<{
            id: string;
            stage: string;
            state: string;
            stationId: string;
            dueAt: string;
          }>;
        }>;
      };
    };
    for (const trip of progressJson.data.trips) {
      const loadBatch = trip.batches.find(
        (batch) => batch.stage === "LOAD" && batch.state === "PENDING",
      );
      if (loadBatch) {
        return {
          planId: pendingPlan.id,
          tripId: trip.id,
          truckId: trip.truckId,
          batchId: loadBatch.id,
          stationId: loadBatch.stationId,
          dueAt: loadBatch.dueAt,
        };
      }
    }
    return null;
  });
  expect(targetBatch).not.toBeNull();
  const dueMs = Date.parse(targetBatch!.dueAt);

  // 步进至装车批次到期前 1 分钟内，确保下一步会准确触发该批次首次执行。
  for (let guard = 0; guard < 10; guard += 1) {
    const simAtIso = await page.evaluate(async () => {
      const res = await fetch("/api/v1/simulation", {
        credentials: "same-origin",
        cache: "no-store",
      });
      const body = (await res.json()) as { data: { simAt: string } };
      return body.data.simAt;
    });
    if (Date.parse(simAtIso) + 60_000 >= dueMs) {
      break;
    }
    await stepMinutes(page, 1);
  }

  // 在独立只读事务中持有该来源站 station_inventory 行锁，一旦批次锁超时写入 batch_failure 立即回滚释放锁。
  const lock = await acquireStationInventoryRowLockUntilFailure(
    roundId,
    targetBatch!.stationId,
    targetBatch!.batchId,
  );
  try {
    await stepMinutes(page, 1);
  } finally {
    await lock.release();
  }

  await page.getByRole("link", { name: "调度记录" }).click();
  await expect(page).toHaveURL("/dispatch-records");
  await expect(page.getByRole("heading", { name: "调度记录" })).toBeVisible();

  const planRow = page.locator(`tr[data-plan-id="${targetBatch!.planId}"]`);
  await expect(planRow).toBeVisible();
  await planRow.getByRole("button", { name: "展开" }).click();
  const planDetail = page.locator(
    `[data-plan-detail="${targetBatch!.planId}"]`,
  );
  await expect(planDetail).toBeVisible();

  const failedBatch = planDetail
    .locator(".batch")
    .filter({ hasText: `批次 ${targetBatch!.batchId} ·` })
    .first();
  await expect(failedBatch).toBeVisible();
  await expect(failedBatch).toContainText("等待重试");
  await expect(failedBatch).toContainText("重试额度 0/3");
  await expect(failedBatch).toContainText(
    /下次重试 \d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}/,
  );
  await expect(
    failedBatch.getByRole("button", { name: "人工重试" }),
  ).toBeEnabled();
  await expect(failedBatch).not.toContainText(
    "仅等待重试（RETRY_WAIT）的失败批次可人工重试。",
  );
  const nonRetryableBatch = planDetail
    .locator(".batch")
    .filter({ hasText: "待执行" })
    .first();
  await expect(nonRetryableBatch).toContainText(
    "仅等待重试（RETRY_WAIT）的失败批次可人工重试。",
  );
  await expect(
    nonRetryableBatch.getByRole("button", { name: "人工重试" }),
  ).toBeDisabled();
  await failedBatch.getByRole("button", { name: "展开批次详情" }).click();
  await expect(failedBatch).toContainText("脱敏失败尝试历史，共 1 次。");
  const failureRow = failedBatch.locator("table.inner-table tbody tr").first();
  await expect(failureRow).toBeVisible();
  await expect(failureRow.locator("td").nth(0)).toHaveText("0");
  await expect(failureRow.locator("td").nth(1)).toHaveText("5003");
  await expect(failureRow.locator("td").nth(2)).toHaveText("是");
  await expect(failureRow.locator("td").nth(3)).toContainText(/锁|超时|暂时/);
  const failedBatchRequestId = (
    await failureRow.locator("td").nth(4).innerText()
  ).trim();
  expect(failedBatchRequestId).toBe(`batch-${targetBatch!.batchId}-a0`);

  // 暂停状态下发起人工重试被后端明确拒绝，同时核对故障车辆实际载货（装车未提交故为 0）与全校 720 守恒。
  await failedBatch.getByRole("button", { name: "人工重试" }).click();
  await expect(failedBatch).toContainText(/仅运行中允许人工重试|状态冲突/);
  const snapshotDuringFailure = await page.evaluate(async (truckId: string) => {
    const [invRes, truckRes] = await Promise.all([
      fetch("/api/v1/inventory", {
        credentials: "same-origin",
        cache: "no-store",
      }),
      fetch("/api/v1/trucks", {
        credentials: "same-origin",
        cache: "no-store",
      }),
    ]);
    const invBody = (await invRes.json()) as {
      data: { total: number; atStation: number; inTransit: number };
    };
    const truckBody = (await truckRes.json()) as {
      data: { items: Array<{ id: string; code: string; cargo: number }> };
    };
    const truck = truckBody.data.items.find((item) => item.id === truckId);
    return {
      inventory: invBody.data,
      truckCargo: truck?.cargo ?? -1,
      truckCode: truck?.code ?? "",
    };
  }, targetBatch!.truckId);
  expect(snapshotDuringFailure.inventory.total).toBe(720);
  expect(
    snapshotDuringFailure.inventory.atStation +
      snapshotDuringFailure.inventory.inTransit,
  ).toBe(720);
  expect(snapshotDuringFailure.truckCargo).toBe(0);
  await expect(
    page.locator(
      `g.truck[data-truck-code="${snapshotDuringFailure.truckCode}"]`,
    ),
  ).toHaveAttribute("aria-label", /载货 0 辆/);

  // 通过审计表找到真实失败批次的操作编号，在“操作结果核实”中追查到失败记录（NF-03）。
  await page.locator('input[name="auditPlanId"]').fill(targetBatch!.planId);
  await page.getByRole("button", { name: "查询审计流水" }).click();
  const auditTable = page.locator("table.audit-table");
  await expect(auditTable).toBeVisible();
  await expect(auditTable).toContainText(failedBatchRequestId);

  await page
    .locator('input[name="operationRequestId"]')
    .fill(failedBatchRequestId);
  await page.getByRole("button", { name: "核实结果" }).click();
  const opResult = page.locator('dl[aria-label="操作核实结果"]');
  await expect(opResult).toBeVisible();
  await expect(opResult).toContainText(failedBatchRequestId);
  await expect(opResult).toContainText("失败");

  // 启动仿真进入 RUNNING（1 倍速），待退避到期后由自动或人工重试恢复成功且额度递增为 1/3。
  const controls = await openControls(page);
  await controls.getByRole("button", { name: "启动/恢复" }).click();
  await expect(runtimeValue(page, "运行状态")).toContainText("运行中");
  await closeControls(page);

  await expect
    .poll(
      async () => {
        const res = await page.evaluate(async (batchId: string) => {
          const response = await fetch(`/api/v1/batches/${batchId}`, {
            credentials: "same-origin",
            cache: "no-store",
          });
          const body = (await response.json()) as {
            data: { state: string; retryCount: number };
          };
          return {
            state: body.data.state,
            retryCount: body.data.retryCount,
          };
        }, targetBatch!.batchId);
        return res;
      },
      { timeout: 20_000 },
    )
    .toEqual({ state: "SUCCESS", retryCount: 1 });

  // 暂停时钟以保持后续 spec 起点整洁，并复核 720 守恒。
  const controlsAfter = await openControls(page);
  await controlsAfter.getByRole("button", { name: "暂停" }).click();
  await expect(runtimeValue(page, "运行状态")).toContainText("已暂停");
  await closeControls(page);
  const inventoryAfterRetry = await page.evaluate(async () => {
    const res = await fetch("/api/v1/inventory", {
      credentials: "same-origin",
      cache: "no-store",
    });
    const body = (await res.json()) as {
      data: { total: number; atStation: number; inTransit: number };
    };
    return body.data;
  });
  expect(inventoryAfterRetry.total).toBe(720);
  expect(inventoryAfterRetry.atStation + inventoryAfterRetry.inTransit).toBe(
    720,
  );
});
