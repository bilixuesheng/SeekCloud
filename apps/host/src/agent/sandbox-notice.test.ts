import { describe, expect, it } from "vitest";
import { sandboxNotice } from "./sandbox-notice";

describe("沙箱重新开起来以后给 Agent 的说明（#32）", () => {
  it("休眠后启动：文件还在，进程停了", () => {
    const text = sandboxNotice("started", true);
    expect(text).toMatch(/^<seekcloud-notice>\n/);
    expect(text).toMatch(/\n<\/seekcloud-notice>\n\n$/);
    expect(text).toContain("Files are as you left them");
    expect(text).toContain("has stopped");
  });

  it("回收后重建：有仓库时从会话分支重新克隆，别的都没了；没有仓库时文件都没了", () => {
    expect(sandboxNotice("created", true)).toContain("cloned again from the session branch");
    expect(sandboxNotice("created", true)).toContain("installed dependencies");
    const bare = sandboxNotice("created", false);
    expect(bare).toContain("no repository");
    expect(bare).toContain("tell the user");
  });
});
