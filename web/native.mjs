import { spawn, spawnSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { join, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { preview } from "vite";

const host = "127.0.0.1";
const work = resolve(".work/native");
const data = join(work, "data");
const secrets = join(work, "credentials.json");
const init = join(work, "init.sql");
const marker = join(work, "imported");
const ready = join(work, "ready.json");
const stop = join(work, "stop");
const options = { cwd: work, windowsHide: true };
const serverArgs = [
  "--no-defaults", "--bind-address=" + host, "--datadir=" + data,
  "--mysqlx=0", "--skip-log-bin", "--secure-file-priv=NULL",
  "--log-error=" + join(work, "mysql.log"), "--pid-file=" + join(work, "mysql.pid"),
];
if (process.platform !== "win32") serverArgs.push("--socket=" + join(work, "db.sock"));
const children = [];

async function freePort() {
  const socket = createServer().listen(0, host);
  await once(socket, "listening");
  const { port } = socket.address();
  socket.close();
  await once(socket, "close");
  return port;
}

function run(command, args, extra = {}) {
  const result = spawnSync(command, args, { ...options, encoding: "utf8", ...extra });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error(command + " 执行失败，请检查服务日志");
  return result.stdout;
}

function launch(command, args, env = process.env) {
  const child = spawn(command, args, { ...options, env, stdio: "inherit" });
  children.push(child);
  return child;
}

function running(child) {
  return child.exitCode === null && child.signalCode === null;
}

async function waitFor(check, label) {
  const deadline = Date.now() + 120000;
  while (true) {
    if (children.some(child => !running(child))) throw new Error(label + " 进程退出");
    if (existsSync(stop)) throw new Error("收到停止请求");
    if (await check()) return;
    if (Date.now() > deadline) throw new Error(label + " 启动超时");
    await delay(500);
  }
}

const dbPort = await freePort();
const client = ["--no-defaults", "--protocol=TCP", "--host=" + host, "--port=" + dbPort, "--user=root"];
const fresh = !existsSync(marker);
if (fresh) {
  if (existsSync(data) || existsSync(secrets)) {
    throw new Error("检测到未完成的数据库初始化，请先保留并检查 .work/native，禁止覆盖原数据。");
  }
  const password = () => randomBytes(32).toString("hex");
  const credentials = { root: password(), app: password() };
  writeFileSync(secrets, JSON.stringify(credentials), { mode: 0o600, flag: "wx" });
  mkdirSync(data, { mode: 0o700 });
  run("mysqld", [...serverArgs, "--initialize-insecure"], { stdio: "inherit" });
  // 在 MySQL 接受连接前设置专用实例的密码。
  writeFileSync(init, "ALTER USER 'root'@'localhost' IDENTIFIED BY '" + credentials.root + "';\n",
    { mode: 0o600, flag: "wx" });
  serverArgs.push("--init-file=" + init);
}
const credentials = JSON.parse(readFileSync(secrets, "utf8"));
const dbEnv = { ...process.env, MYSQL_PWD: credentials.root };
const sql = input => run("mysql", [...client, "--default-character-set=utf8mb4", "-N", "-B"],
  { env: dbEnv, input, stdio: ["pipe", "pipe", "inherit"] }).trim();
let frontend;
let backend;
let authenticated = false;
const db = launch("mysqld", [...serverArgs, "--port=" + dbPort]);
try {
  await waitFor(() => spawnSync("mysql", [...client, "--connect-timeout=2", "-e", "SELECT 1"],
    { ...options, env: dbEnv }).status === 0, "MySQL");
  authenticated = true;
  if (fresh) {
    rmSync(init);
    sql(readFileSync("campus_bike.sql"));
    sql("CREATE USER 'campus_app'@'localhost' IDENTIFIED BY '" + credentials.app +
      "'; GRANT SELECT, INSERT, UPDATE, DELETE, CREATE ON campus_bike.* TO 'campus_app'@'localhost';");
    const counts = sql("SELECT (SELECT COUNT(*) FROM campus_bike.station), " +
      "(SELECT COUNT(*) FROM campus_bike.dispatch_truck), (SELECT COUNT(*) FROM campus_bike.campus_event), " +
      "(SELECT COUNT(*) FROM campus_bike.ride_record), clock, sim_at FROM campus_bike.simulation_state WHERE id=1;");
    if (counts !== "24\t3\t6\t9\tPAUSED\t2026-12-21 07:42:00") throw new Error("快照校验失败");
    writeFileSync(marker, counts);
    console.log("已导入 campus_bike.sql", counts);
  }
  const apiPort = await freePort();
  const target = "http://" + host + ":" + apiPort;
  backend = launch("java", ["-jar", resolve("backend/target/campus-bike-1.0.0.jar")], {
    ...process.env, DB_URL: "jdbc:mysql://" + host + ":" + dbPort + "/campus_bike?serverTimezone=Asia/Shanghai",
    DB_USER: "campus_app", DB_PASSWORD: credentials.app, SERVER_ADDRESS: host, SERVER_PORT: String(apiPort),
  });
  await waitFor(async () => {
    const response = await fetch(target + "/api/health", { signal: AbortSignal.timeout(3000) })
      .then(result => result, error => {
        if (error.cause?.code === "ECONNREFUSED") return null;
        throw error;
      });
    return response?.ok && (await response.json()).data.ready;
  }, "Spring Boot");
  const port = await freePort();
  frontend = await preview({
    root: resolve("web"), configFile: false, envDir: false,
    preview: { host, port, strictPort: true, proxy: { "/api": { target, changeOrigin: true } } },
  });
  writeFileSync(ready + ".new", JSON.stringify({ port, pid: process.pid }));
  renameSync(ready + ".new", ready);
  while (!existsSync(stop)) {
    if (children.some(child => !running(child))) throw new Error("服务意外退出");
    await delay(500);
  }
} finally {
  rmSync(ready, { force: true });
  if (frontend) await frontend.close();
  if (backend && running(backend)) {
    backend.kill();
    await once(backend, "exit");
  }
  if (running(db)) {
    if (authenticated) run("mysqladmin", [...client, "shutdown"], { env: dbEnv });
    else db.kill();
  }
}
