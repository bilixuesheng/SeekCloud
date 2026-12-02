import type { HostCommand, HostReport, Session } from "@seekcloud/protocol";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { TestHostClient } from "../testing/host-client";
import { createTestApp, type TestApp } from "../testing/test-app";
import type { TestBrowser } from "../testing/test-browser";
import { createHost } from "./hosts/keys";
import { DISK_SETTLE_MS } from "./sessions/sessions";

const MINUTE = 60_000;

/** 宿主机磁盘超过 80% 时，不等休眠满天数，先回收它上面休眠最久的沙箱（#32、ADR 0005）。用真的宿主机连接。 */
describe("宿主机磁盘不够时回收沙箱", () => {
  let t: TestApp;
  let browser: TestBrowser;
  let host: TestHostClient;
  let other: TestHostClient;

  beforeAll(async () => {
    t = await createTestApp({ hosts: true });
    ({ browser } = await t.adminWithGitHub("disky", "disky/app"));
    const created = await createHost(t.db, "full", t.clock.now());
    if (!created.ok) throw new Error(created.error);
    host = new TestHostClient(t.hostUrl, { key: created.key });
    await host.connect();
  });
  afterAll(async () => {
    await host.disconnect();
    await other?.disconnect();
    await t.close();
  });

  const view = async (shortId: string) =>
    (await (await browser.get(`/api/sessions/${shortId}`)).json()) as Session;
  const settle = async (until: () => Promise<boolean>) => {
    for (let i = 0; i < 100; i++) {
      await t.hub.flush();
      if (await until()) return;
      await new Promise((r) => setTimeout(r, 20));
    }
    throw new Error("等太久了");
  };
  const sent = (client: TestHostClient, type: HostCommand["type"]) =>
    client.commands
      .map((c) => c.command)
      .filter((c) => c.type === type)
      .map((c) => c.sessionId);
  const report = (client: TestHostClient, used: number): HostReport => {
    const r: HostReport = {
      load: 0,
      cpus: 4,
      memoryAvailable: 1,
      memoryTotal: 2,
      diskAvailable: Math.round((1 - used) * 1000),
      diskTotal: 1000,
      sandboxes: 0,
    };
    client.sendReport(r);
    return r;
  };

  /** 在这台宿主机上发起一个会话，跑完一个回合。 */
  async function waitingOn(client: TestHostClient) {
    const prepares = sent(client, "prepare_sandbox").length;
    const starts = sent(client, "start_turn").length;
    const res = await browser.post("/api/sessions", {
      repo: "disky/app",
      baseBranch: "main",
      text: "开始",
    });
    const { shortId } = (await res.json()) as { shortId: string };
    const prepare = await client.command("prepare_sandbox", prepares + 1);
    const sessionId = prepare.sessionId;
    client.sendEvent({ type: "sandbox.ready", sessionId });
    const turn = await client.command("start_turn", starts + 1);
    client.sendEvent({
      type: "agent",
      sessionId,
      turnId: turn.turnId,
      event: { type: "turn.ended", reason: "completed" },
    });
    await settle(async () => (await view(shortId)).detail !== null);
    return { shortId, sessionId };
  }

  /** 让这些会话按顺序休眠（前面的休眠得早）。 */
  async function sleepAll(client: TestHostClient, ids: string[]) {
    t.clock.advance(5 * MINUTE + 1000);
    await t.runMaintenance();
    await t.hub.flush();
    await client.until(() => ids.every((id) => sent(client, "sleep_sandbox").includes(id)));
    for (const id of ids) {
      client.sendEvent({ type: "sandbox.slept", sessionId: id });
      await t.hub.flush();
      t.clock.advance(1000);
    }
  }

  it("超过 80%：一次回收一个，先回收休眠最久的；等到回收以后的用量报上来再看要不要接着回收", async () => {
    const a = await waitingOn(host);
    const b = await waitingOn(host);
    const c = await waitingOn(host);
    await sleepAll(host, [a.sessionId, b.sessionId, c.sessionId]);
    await settle(async () => (await view(c.shortId)).status === "dormant");

    // 用量没超过：不回收
    report(host, 0.79);
    await host.until(() => t.hub.diskUsage().length === 1);
    await t.runMaintenance();
    await t.hub.flush();
    expect(sent(host, "destroy_sandbox")).toEqual([]);

    report(host, 0.85);
    await host.until(() => (t.hub.diskUsage()[0]?.used ?? 0) > 0.8);
    await t.runMaintenance();
    await t.hub.flush();
    await host.until(() => sent(host, "destroy_sandbox").length === 1);
    expect(sent(host, "destroy_sandbox")).toEqual([a.sessionId]);

    // 还是回收之前的那份报告：不接着回收
    await t.runMaintenance();
    await t.hub.flush();
    expect(sent(host, "destroy_sandbox")).toEqual([a.sessionId]);

    // 回收以后报上来的用量还是超过：再回收一个
    t.clock.advance(DISK_SETTLE_MS + 1000);
    const before = t.hub.diskUsage()[0]?.reportedAt.getTime();
    report(host, 0.82);
    await host.until(() => t.hub.diskUsage()[0]?.reportedAt.getTime() !== before);
    await t.runMaintenance();
    await t.hub.flush();
    await host.until(() => sent(host, "destroy_sandbox").length === 2);
    expect(sent(host, "destroy_sandbox")).toEqual([a.sessionId, b.sessionId]);

    // 降下来了：剩下的留着
    t.clock.advance(DISK_SETTLE_MS + 1000);
    const later = t.hub.diskUsage()[0]?.reportedAt.getTime();
    report(host, 0.6);
    await host.until(() => t.hub.diskUsage()[0]?.reportedAt.getTime() !== later);
    await t.runMaintenance();
    await t.hub.flush();
    expect(sent(host, "destroy_sandbox")).toEqual([a.sessionId, b.sessionId]);
    expect((await view(c.shortId)).status).toBe("dormant");
  });

  it("只回收用量超了的那台宿主机上的沙箱", async () => {
    const created = await createHost(t.db, "roomy", t.clock.now());
    if (!created.ok) throw new Error(created.error);
    other = new TestHostClient(t.hostUrl, { key: created.key });
    await other.connect();
    // 新会话派给负载轻的那台（新连上来的）
    const mine = await waitingOn(other);
    await sleepAll(other, [mine.sessionId]);

    t.clock.advance(DISK_SETTLE_MS + 1000);
    report(other, 0.5);
    const before = t.hub
      .diskUsage()
      .find((d) => d.used > 0.8)
      ?.reportedAt.getTime();
    report(host, 0.95);
    await host.until(
      () =>
        t.hub.diskUsage().length === 2 &&
        t.hub
          .diskUsage()
          .find((d) => d.used > 0.8)
          ?.reportedAt.getTime() !== before,
    );
    await t.runMaintenance();
    await t.hub.flush();
    // full 那台上的都回收过了（剩下的 c 还在）：回收 c；roomy 上的不动
    await host.until(() => sent(host, "destroy_sandbox").length === 3);
    expect(sent(other, "destroy_sandbox")).toEqual([]);
  });
});
