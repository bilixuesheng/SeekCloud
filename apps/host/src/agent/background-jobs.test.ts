import { execFile } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { backgroundJobs } from "./background-jobs";
import type { SandboxExec } from "./turn-end";

const DSH = "/usr/local/bin/dsh";

/** 在本机用真的 node 跑那段脚本（沙箱里也是 node 跑），/proc 和会话日志都是假的。 */
const localExec: SandboxExec = (argv) =>
  new Promise((resolve) => {
    execFile(argv[0] as string, argv.slice(1), (error, stdout, stderr) => {
      resolve({ exitCode: error ? 1 : 0, stdout, stderr, timedOut: false });
    });
  });

describe("沙箱里还在跑的后台命令（#32）", () => {
  let root: string;
  let proc: string;
  let sessions: string;
  const count = () =>
    backgroundJobs(localExec, { node: process.execPath, dsh: DSH, sessions, proc });

  /**
   * 假的进程：/proc/<pid>/cmdline 是 \0 分隔的命令行，/proc/<pid>/stat 的第 22 项是开机以后第几个时钟滴答起来的
   * （一秒 100 个）。startedAt 是进程起来的时间（毫秒）。
   */
  const processRunning = (pid: number, args: string[], startedAt = now - 60_000) => {
    mkdirSync(join(proc, String(pid)), { recursive: true });
    writeFileSync(join(proc, String(pid), "cmdline"), `${args.join("\0")}\0`);
    const ticks = Math.round((startedAt - BOOT * 1000) / 10);
    // 状态（S）是第 3 项，后面第 19 个数是第 22 项 starttime
    const rest = Array.from({ length: 40 }, (_, i) => (i === 18 ? ticks : 0)).join(" ");
    writeFileSync(join(proc, String(pid), "stat"), `${pid} (node (dsh)) S ${rest}`);
  };
  const log = (file: string, lines: object[]) => {
    mkdirSync(join(sessions, "a"), { recursive: true });
    writeFileSync(join(sessions, "a", file), `${lines.map((l) => JSON.stringify(l)).join("\n")}\n`);
  };
  const now = Date.now();
  /** 假的开机时间（秒）。 */
  const BOOT = Math.floor(now / 1000) - 86_400;

  beforeEach(() => {
    root = mkdtempSync(join(tmpdir(), "jobs-"));
    proc = join(root, "proc");
    sessions = join(root, "sessions");
    mkdirSync(proc);
    mkdirSync(join(proc, "self"));
    writeFileSync(join(proc, "stat"), `cpu  1 2 3 4\nbtime ${BOOT}\nprocesses 100\n`);
  });
  afterEach(() => rmSync(root, { recursive: true, force: true }));

  it("dsh 没在跑时算没有：后台命令跟着它停了", async () => {
    processRunning(10, [
      "/opt/seekcloud/node/bin/node",
      "/usr/local/lib/seekcloud/seekcloud-runner.mjs",
    ]);
    log("s.jsonl", [{ type: "job/registered", seq: 1, time: now, data: { jobId: "j1" } }]);
    expect(await count()).toBe(0);
  });

  it("数登记了、还没结束的", async () => {
    processRunning(42, ["/opt/seekcloud/node/bin/node", DSH, "--profile", "sdk"]);
    log("s.jsonl", [
      { type: "session", id: "s", createdAt: now, version: 1, delegationDepth: 0, isSeeded: false },
      { type: "job/registered", seq: 1, time: now, data: { jobId: "j1", kind: "bash" } },
      { type: "job/registered", seq: 2, time: now, data: { jobId: "j2", kind: "bash" } },
      { type: "job/settled", seq: 3, time: now, data: { jobId: "j1", kind: "bash" } },
      { type: "message", seq: 4, text: "提到 job/ 的普通消息" },
    ]);
    expect(await count()).toBe(1);
  });

  it("dsh 换过进程：前一个进程留下的、没结束的不算", async () => {
    // 这个 dsh 进程是一分钟前起来的；一小时前登记的任务属于上一个进程
    processRunning(42, ["/opt/seekcloud/node/bin/node", DSH], now - 60_000);
    log("s.jsonl", [
      { type: "job/registered", seq: 1, time: now - 3600_000, data: { jobId: "old" } },
    ]);
    expect(await count()).toBe(0);
  });

  it("子 Agent 的会话日志也算，坏掉的行跳过", async () => {
    processRunning(42, [DSH]);
    log("main.jsonl", [{ type: "job/registered", seq: 1, time: now, data: { jobId: "j1" } }]);
    mkdirSync(join(sessions, "a", "sub"), { recursive: true });
    writeFileSync(
      join(sessions, "a", "sub", "child.jsonl"),
      `{"type":"job/registered","seq":1,"time":${now},"data":{"jobId":"j9"}}\n{"type":"job/regis`,
    );
    expect(await count()).toBe(2);
  });

  it("还没有会话日志时算没有", async () => {
    processRunning(42, [DSH]);
    expect(await count()).toBe(0);
  });
});
