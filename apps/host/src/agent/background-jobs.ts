import type { SandboxExec } from "./turn-end";

/**
 * 沙箱里有没有还在跑的后台命令（#32：有的话不休眠）。
 *
 * dsh 的后台命令（bash 的 run_in_background、终端的后台发送）都登记在它的任务表里，会话日志里每登记一个写一行
 * `{"type":"job/registered","data":{"jobId":…},"time":…}`，结束时写 `job/settled`（dsh 的 persistence-catalog）。
 * 宿主机在沙箱里跑下面这段脚本：
 * - dsh 没在跑：后台命令跟着它的进程组一起停了，算没有；
 * - dsh 在跑：数这个 dsh 进程起来以后登记、还没结束的任务（dsh 换过进程时，前一个进程留下的没结束的不算）。
 * 参数依次是 /proc 的位置、dsh 的路径、dsh 会话日志的目录（测试里换成假的）。输出一个数字。
 */
export const BACKGROUND_JOBS_SCRIPT = String.raw`
const fs = require("fs");
const path = require("path");
const [procRoot, dshPath, sessionsDir] = process.argv.slice(1);
const pids = [];
for (const name of fs.readdirSync(procRoot)) {
  if (!/^\d+$/.test(name)) continue;
  try {
    const args = fs.readFileSync(path.join(procRoot, name, "cmdline"), "utf8").split("\0");
    if (args.includes(dshPath)) pids.push(name);
  } catch {}
}
if (pids.length === 0) {
  console.log(0);
  process.exit(0);
}
// 进程起来的时间：开机时间（/proc/stat 的 btime，秒）加上进程的 starttime（/proc/<pid>/stat 的第 22 项，
// 单位是时钟滴答，Linux 上一秒 100 个）。早 5 秒算，免得细微的误差把刚登记的漏掉
const btime = Number((fs.readFileSync(path.join(procRoot, "stat"), "utf8").match(/^btime (\d+)$/m) || [])[1]);
const startOf = (pid) => {
  const stat = fs.readFileSync(path.join(procRoot, pid, "stat"), "utf8");
  const fields = stat.slice(stat.lastIndexOf(")") + 2).split(" ");
  return btime * 1000 + Number(fields[19]) * 10;
};
let since = Math.min(...pids.map(startOf)) - 5000;
if (!Number.isFinite(since)) since = -Infinity;
const open = new Set();
const walk = (dir) => {
  let entries = [];
  try {
    entries = fs.readdirSync(dir, { withFileTypes: true });
  } catch {
    return;
  }
  for (const entry of entries) {
    const file = path.join(dir, entry.name);
    if (entry.isDirectory()) walk(file);
    else if (entry.name.endsWith(".jsonl")) {
      for (const line of fs.readFileSync(file, "utf8").split("\n")) {
        if (!line.includes('"job/')) continue;
        let event;
        try {
          event = JSON.parse(line);
        } catch {
          continue;
        }
        const id = event && event.data && event.data.jobId;
        if (typeof id !== "string") continue;
        if (event.type === "job/registered" && !(typeof event.time === "number" && event.time < since)) open.add(id);
        if (event.type === "job/settled") open.delete(id);
      }
    }
  }
};
walk(sessionsDir);
console.log(open.size);
`;

/** 沙箱里还在跑的后台命令有几个。读不出来时当作有（宁可不休眠，也不把正在跑的命令停掉）。 */
export async function backgroundJobs(
  exec: SandboxExec,
  paths: { node: string; dsh: string; sessions: string; proc?: string },
): Promise<number> {
  const result = await exec(
    [paths.node, "-e", BACKGROUND_JOBS_SCRIPT, paths.proc ?? "/proc", paths.dsh, paths.sessions],
    { timeoutMs: 30_000 },
  );
  const count = Number.parseInt(result.stdout.trim(), 10);
  if (result.exitCode !== 0 || !Number.isFinite(count)) {
    throw new Error(result.stderr.trim() || `退出码 ${result.exitCode}`);
  }
  return count;
}
