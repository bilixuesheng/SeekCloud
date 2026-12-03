import { type HostCommand, MAX_PUSH_FOLLOW_UPS, type Session } from "@seekcloud/protocol";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { createTestApp, type TestApp } from "../testing/test-app";
import type { TestBrowser } from "../testing/test-browser";
import { SLEEP_ANSWER_MS } from "./sessions/sessions";

const MINUTE = 60_000;
const DAY = 24 * 60 * MINUTE;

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
    await judged(shortId);
    return { shortId, sessionId };
  }

  /** 回合结束以后，等后台判断完"等你输入"还是"已完成"（它会把闲置的起点改成判断完的时间）。 */
  async function judged(shortId: string) {
    for (let i = 0; i < 100 && (await view(shortId)).detail === null; i++) {
      await new Promise((resolve) => setTimeout(resolve, 10));
    }
    expect(await view(shortId)).toMatchObject({ status: "waiting", detail: "done" });
  }

  const putIdle = (minutes: number) =>
    browser.request("/api/settings/sandbox-idle", {
      method: "PUT",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ minutes }),
    });

  const putReclaim = (days: number) =>
    browser.request("/api/settings/sandbox-reclaim", {
      method: "PUT",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ days }),
    });

  /** 发起一个会话、跑完第一个回合，闲置满 5 分钟让沙箱休眠。 */
  async function slept() {
    const session = await waiting();
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    await t.host.emit({ type: "sandbox.slept", sessionId: session.sessionId });
    expect((await view(session.shortId)).status).toBe("dormant");
    return session;
  }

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

    expect((await view(shortId)).sandbox).toBeNull();
    await t.host.emit({ type: "sandbox.slept", sessionId });
    expect(await view(shortId)).toMatchObject({
      status: "dormant",
      detail: "done",
      sandbox: "asleep",
    });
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

  it("会话失败以后沙箱闲置满时长也休眠：状态照旧是失败，休眠以后不再发", async () => {
    const { shortId, sessionId } = await waiting();
    await t.host.emit({
      type: "sandbox.failed",
      sessionId,
      error: { code: "sandbox_unavailable" },
    });
    expect((await view(shortId)).status).toBe("failed");

    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);
    await t.host.emit({ type: "sandbox.slept", sessionId });
    expect(await view(shortId)).toMatchObject({ status: "failed", sandbox: "asleep" });

    t.clock.advance(10 * MINUTE);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(1);

    // 再发消息照常唤醒：准备沙箱、开始回合
    const res = await browser.post(`/api/sessions/${shortId}/messages`, { text: "再试一次" });
    expect(res.status).toBe(202);
    await t.host.emit({ type: "sandbox.ready", sessionId });
    expect(t.host.last("start_turn")).toMatchObject({ sessionId, text: "再试一次" });
  });

  it("休眠满 7 天回收（删掉沙箱）；再发消息时重建，之后照常休眠", async () => {
    const { shortId, sessionId } = await slept();
    t.clock.advance(6 * DAY);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(0);

    t.clock.advance(DAY + 1000);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(1);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(1);
    expect(await view(shortId)).toMatchObject({
      status: "dormant",
      detail: "done",
      sandbox: "reclaimed",
    });

    const prepares = commandsFor(sessionId, "prepare_sandbox");
    await browser.post(`/api/sessions/${shortId}/messages`, { text: "接着做" });
    expect(commandsFor(sessionId, "prepare_sandbox")).toBe(prepares + 1);
    // 唤醒了：不再写休眠、回收
    expect((await view(shortId)).sandbox).toBeNull();
    await t.host.emit({ type: "sandbox.ready", sessionId });
    const turn = t.host.last("start_turn");
    expect(turn).toMatchObject({ sessionId, text: "接着做" });
    await t.host.emit({
      type: "agent",
      sessionId,
      turnId: turn.turnId,
      event: { type: "turn.ended", reason: "completed" },
    });
    await judged(shortId);

    // 重建以后是新的沙箱：闲置了照常休眠，休眠满 7 天再回收
    const before = sleeps(sessionId);
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    expect(sleeps(sessionId)).toBe(before + 1);
    await t.host.emit({ type: "sandbox.slept", sessionId });
    t.clock.advance(7 * DAY + 1000);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(2);
  });

  it("回收、唤醒同时发生：先删沙箱，再准备沙箱", async () => {
    const { shortId, sessionId } = await slept();
    t.clock.advance(7 * DAY + 1000);
    const [, res] = await Promise.all([
      t.runMaintenance(),
      browser.post(`/api/sessions/${shortId}/messages`, { text: "在吗" }),
    ]);
    expect(res.status).toBe(202);
    const mine = t.host.commands.filter(
      (c) =>
        c.sessionId === sessionId && (c.type === "destroy_sandbox" || c.type === "prepare_sandbox"),
    );
    // 唤醒在前（没回收）或回收在前（先删后建）都行，只是不能建好以后又删掉
    expect(mine.at(-1)?.type).toBe("prepare_sandbox");
  });

  it("归档时删掉沙箱，算作回收过：之后不再发删除；取消归档、发消息时重建", async () => {
    const { shortId, sessionId } = await slept();
    expect((await browser.post(`/api/sessions/${shortId}/archive`, {})).status).toBe(200);
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(1);
    expect((await browser.post(`/api/sessions/${shortId}/unarchive`, {})).status).toBe(200);
    t.clock.advance(8 * DAY);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(1);

    await browser.post(`/api/sessions/${shortId}/messages`, { text: "回来了" });
    await t.host.emit({ type: "sandbox.ready", sessionId });
    expect(t.host.last("start_turn")).toMatchObject({ sessionId, text: "回来了" });
  });

  it("回收的天数在设置里改，只收几个固定的值", async () => {
    expect(await (await browser.get("/api/settings/sandbox-reclaim")).json()).toEqual({ days: 7 });
    expect((await putReclaim(2)).status).toBe(400);
    expect(await (await putReclaim(1)).json()).toEqual({ days: 1 });

    const { sessionId } = await slept();
    t.clock.advance(DAY - MINUTE);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(0);
    t.clock.advance(MINUTE + 1000);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(1);
    await putReclaim(7);
  });

  it("最近一次推送失败的不回收：没推上去的提交只在沙箱里", async () => {
    // 前面的测试把时钟往前拨了好几十天，网页的登录过期了：重新登录
    browser = await t.admin();
    const res = await browser.post("/api/sessions", {
      repo: "sleepy/app",
      baseBranch: "main",
      text: "改一下",
    });
    const { shortId } = (await res.json()) as { shortId: string };
    const sessionId = t.host.last("prepare_sandbox").sessionId;
    await t.host.emit({ type: "sandbox.ready", sessionId });
    // 第一个回合和跟进的几个回合都推送失败，最后放弃跟进
    for (let i = 0; i <= MAX_PUSH_FOLLOW_UPS; i++) {
      const turnId = t.host.last("start_turn").turnId;
      await t.host.emit({
        type: "agent",
        sessionId,
        turnId,
        event: {
          type: "workspace",
          repos: [
            {
              fullName: "sleepy/app",
              head: "abc123",
              files: [],
              push: "failed",
              error: "rejected",
            },
          ],
        },
      });
      await t.host.emit({
        type: "agent",
        sessionId,
        turnId,
        event: { type: "turn.ended", reason: "completed" },
      });
    }
    await judged(shortId);
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    await t.host.emit({ type: "sandbox.slept", sessionId });
    expect((await view(shortId)).status).toBe("dormant");

    t.clock.advance(30 * DAY);
    await t.runMaintenance();
    expect(commandsFor(sessionId, "destroy_sandbox")).toBe(0);
  });
});
