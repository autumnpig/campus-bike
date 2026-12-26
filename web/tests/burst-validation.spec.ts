import { expect, type Page, test } from "@playwright/test";

function adminPassword(): string {
  const password = process.env.CAMPUS_E2E_ADMIN_PASSWORD;
  if (!password) {
    throw new Error("缺少 CAMPUS_E2E_ADMIN_PASSWORD");
  }
  return password;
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

test("突发缺车额外缺口辆数表单校验：空值、越界与小数无效，合法值有效且不写入", async ({
  page,
}) => {
  await login(page);

  const stationMarker = page
    .locator('g.station[data-station-code="S01"]')
    .first();
  await stationMarker.locator("circle.station-hit").click({ force: true });
  const drawer = page.getByTestId("station-drawer");
  await expect(drawer).toBeVisible();

  const extraInput = drawer.getByTestId("burst-extra-demand-input");
  const submitBtn = drawer.getByTestId("burst-submit-btn");
  const burstForm = drawer.locator("form.burst-form");

  await expect(extraInput).toHaveAttribute("required", "");
  await expect(extraInput).toHaveAttribute("min", "1");
  await expect(extraInput).toHaveAttribute("max", "120");
  await expect(extraInput).toHaveAttribute("step", "1");

  const reportRequests: string[] = [];
  page.on("request", (request) => {
    if (
      request.method() === "POST" &&
      new URL(request.url()).pathname === "/api/v1/reports"
    ) {
      reportRequests.push(request.url());
    }
  });

  const cases: Array<{
    raw: string;
    validity: Exclude<keyof ValidityState, "valid">;
  }> = [
    { raw: "", validity: "valueMissing" },
    { raw: "0", validity: "rangeUnderflow" },
    { raw: "121", validity: "rangeOverflow" },
    { raw: "1.5", validity: "stepMismatch" },
  ];

  // 浏览器原生约束校验：非法值无法通过表单有效性检查。
  for (const item of cases) {
    await extraInput.fill(item.raw);
    const state = await extraInput.evaluate((element) => {
      const input = element as HTMLInputElement;
      return {
        valid: input.validity.valid,
        flags: {
          valueMissing: input.validity.valueMissing,
          rangeUnderflow: input.validity.rangeUnderflow,
          rangeOverflow: input.validity.rangeOverflow,
          stepMismatch: input.validity.stepMismatch,
          badInput: input.validity.badInput,
          typeMismatch: input.validity.typeMismatch,
          patternMismatch: input.validity.patternMismatch,
          tooLong: input.validity.tooLong,
          tooShort: input.validity.tooShort,
          customError: input.validity.customError,
        },
      };
    });
    expect(state.valid).toBe(false);
    expect(state.flags[item.validity]).toBe(true);
  }

  // 绕过原生校验后仍应被组件严格校验拦截，不发起上报写入请求。
  await burstForm.evaluate((element) => {
    (element as HTMLFormElement).noValidate = true;
  });
  for (const item of cases) {
    await extraInput.fill(item.raw);
    await submitBtn.click();
    await expect(
      drawer.locator(".notice--error").filter({
        hasText: "额外缺口辆数必须是 1 至 120 的整数，未提交请求。",
      }),
    ).toBeVisible();
  }
  expect(reportRequests).toEqual([]);

  await burstForm.evaluate((element) => {
    (element as HTMLFormElement).noValidate = false;
  });

  // 合法边界值通过表单有效性检查；仅校验，不点击提交，不产生写入。
  for (const raw of ["1", "120"]) {
    await extraInput.fill(raw);
    const state = await extraInput.evaluate((element) => {
      const input = element as HTMLInputElement;
      return {
        valid: input.validity.valid,
        formValid: input.form?.checkValidity() ?? false,
        valueAsNumber: input.valueAsNumber,
      };
    });
    expect(state.valid).toBe(true);
    expect(state.formValid).toBe(true);
    expect(state.valueAsNumber).toBe(Number(raw));
  }

  expect(reportRequests).toEqual([]);
});
