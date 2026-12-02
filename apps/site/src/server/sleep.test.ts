import type { HostCommand, Session } from "@seekcloud/protocol";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { createTestApp, type TestApp } from "../testing/test-app";
import type { TestBrowser } from "../testing/test-browser";
import { SLEEP_ANSWER_MS } from "./sessions/sessions";

const MINUTE = 60_000;

/** 会话闲置以后让沙箱休眠（#32）：等待回复满设置里的时长（默认 5 分钟）发"休眠沙箱"，宿主机停好记成休眠。 */
describe("沙箱的闲置休眠", () => {
  let t: TestApp;
  let browser: TestBrowser;

  beforeAll(async () => {
    t = await createTestApp();
    ({ browser } = await t.adminWithGitHub("sleepy", "sleepy/app"));
    t.host.manual = true;
  });
  afterAll(() => t.close());

  const view = async (shortId: string) =>
    (await (await browser.get(`/api/sessions/${shortId}`)).json()) as Session;

  /** 发起一个会话，跑完第一个回合，等它判断完"等你输入"还是"已完成"（附加说明写好）。 */
  async function waiting() {
    const res = await browser.post("/api/sessions", {
      repo: "sleepy/app",
      baseBranch: "main",
      text: "看看测试",
    });
    const { shortId } = (await res.json()) as { shortId: string };
    const sessionId = t.host.last("prepare_sandbox").sessionId;
    await t.host.emit({ type: "sandbox.ready", sessionId });
    const turnId = t.host.last("start_turn").turnId;
    await t.host.emit({
      type: "agent",
      sessionId,
      turnId,
      event: { type: "message", text: "都过了。" },
    });
    await t.host.emit({
      type: "agent",
      sessionId,
      turnId,
      event: { type: "turn.ended", reason: "completed" },
    });
    for (let i = 0; i < 100 && (await view(shortId)).detail === null; i++) {
      await new Promise((resolve) => setTimeout(resolve, 10));
    }
    expect(await view(shortId)).toMatchObject({ status: "waiting", detail: "done" });
    return { shortId, sessionId };
  }

  const putIdle = (minutes: number) =>
    browser.request("/api/settings/sandbox-idle", {
      method: "PUT",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ minutes }),
    });

  const sleeps = (sessionId: string) =>
    t.host.commands.filter((c) => c.type === "sleep_sandbox" && c.sessionId === sessionId).length;
  const commandsFor = (sessionId: string, type: HostCommand["type"]) =>
    t.host.commands.filter((c) => c.type === type && c.sessionId === sessionId).length;

  it("等待回复满 5 分钟才发休眠；宿主机停好以后记成休眠，附加说明照旧", async () => {
    const { shortId, sessionId } = await waiting();
    t.clock.advance(4 * MINUTE);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(0);

    t.clock.advance(MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);
    // 宿主机还没回话：不重复发
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);

    await t.host.emit({ type: "sandbox.slept", sessionId });
    expect(await view(shortId)).toMatchObject({ status: "dormant", detail: "done" });
    // 休眠以后不再发
    t.clock.advance(10 * MINUTE);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);
  });

  it("休眠以后发消息：先准备沙箱（宿主机启动原来的），好了再开始回合", async () => {
    const { shortId, sessionId } = await waiting();
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    await t.host.emit({ type: "sandbox.slept", sessionId });

    const prepares = commandsFor(sessionId, "prepare_sandbox");
    const res = await browser.post(`/api/sessions/${shortId}/messages`, { text: "再跑一遍" });
    expect(res.status).toBe(202);
    expect(commandsFor(sessionId, "prepare_sandbox")).toBe(prepares + 1);
    expect(await view(shortId)).toMatchObject({ status: "running", detail: "preparing_sandbox" });

    await t.host.emit({ type: "sandbox.ready", sessionId });
    expect(t.host.last("start_turn")).toMatchObject({ sessionId, text: "再跑一遍" });
  });

  it("还有后台命令在跑：不休眠，界面上不变，过一个闲置时长再试", async () => {
    const { shortId, sessionId } = await waiting();
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);

    await t.host.emit({ type: "sandbox.busy", sessionId, jobs: 2 });
    expect(await view(shortId)).toMatchObject({ status: "waiting", detail: "done" });
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);

    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(2);
  });

  it("发出休眠、宿主机还没回话时发消息：照唤醒走；晚到的 slept 不把会话改成休眠", async () => {
    const { shortId, sessionId } = await waiting();
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    const starts = commandsFor(sessionId, "start_turn");

    const res = await browser.post(`/api/sessions/${shortId}/messages`, {
      text: "等一下，还有一件事",
    });
    expect(res.status).toBe(202);
    // 不直接开始回合（宿主机可能正在停沙箱）：先准备沙箱
    expect(commandsFor(sessionId, "start_turn")).toBe(starts);
    expect(t.host.last("prepare_sandbox").sessionId).toBe(sessionId);

    // 宿主机先停后启：slept 先到，ready 后到
    await t.host.emit({ type: "sandbox.slept", sessionId });
    expect((await view(shortId)).status).toBe("running");
    await t.host.emit({ type: "sandbox.ready", sessionId });
    expect(t.host.last("start_turn")).toMatchObject({ sessionId, text: "等一下，还有一件事" });
  });

  it("宿主机一直不回话（断线了、版本太旧）：过一阵当作这次没停，重新计时", async () => {
    const { sessionId } = await waiting();
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);

    t.clock.advance(SLEEP_ANSWER_MS + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(2);
  });

  it("闲置时长在设置里改，只收几个固定的值", async () => {
    expect(await (await browser.get("/api/settings/sandbox-idle")).json()).toEqual({ minutes: 5 });
    expect((await putIdle(7)).status).toBe(400);
    const res = await putIdle(30);
    expect(await res.json()).toEqual({ minutes: 30 });

    const { sessionId } = await waiting();
    t.clock.advance(10 * MINUTE);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(0);
    t.clock.advance(20 * MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);
    await putIdle(5);
  });
});
