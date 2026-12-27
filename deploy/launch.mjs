import { spawn } from "node:child_process";
import { openSync, writeFileSync } from "node:fs";

const log = openSync(".work/native/service.log", "a", 0o600);
const child = spawn(process.execPath, ["web/native.mjs"], {
  detached: true,
  windowsHide: true,
  stdio: ["ignore", log, log],
});
child.once("spawn", () => {
  writeFileSync(".work/native/supervisor.pid", String(child.pid));
  child.unref();
});
