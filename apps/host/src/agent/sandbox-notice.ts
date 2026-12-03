/**
 * 沙箱休眠以后重新启动、回收以后重建，接下来的第一个回合在管理员的消息前面加的一段说明（#32）：告诉 Agent
 * 哪些东西没了，免得它以为开着的服务还在、装过的依赖还在。照 Claude Code 网页版，环境换过以后 Agent 知道要重来。
 * 给 Agent 看的话用英文写（和基线配置里的系统提示词一样）。主站记的管理员消息不带这一段，界面上看不到。
 */
export function sandboxNotice(start: "created" | "started", hasRepos: boolean): string {
  const body =
    start === "started"
      ? "The sandbox was paused while this session was idle and has just been resumed. Files are as you left them, but every process that was running in it (dev servers, watchers, databases, containers) has stopped. Start again whatever you still need."
      : hasRepos
        ? "The sandbox was reclaimed while this session was idle and has been rebuilt. The repositories were cloned again from the session branch, which has all changes up to the end of the previous turn, and the conversation is restored. Everything else from the previous sandbox is gone: ignored files such as installed dependencies and build output, files outside the repositories, packages you installed, Docker images, and all running processes. Reinstall or recreate what you need before continuing."
        : "The sandbox was reclaimed while this session was idle and has been rebuilt. The conversation is restored, but this session has no repository, so the files you created earlier are gone, together with packages you installed and all running processes. If the request depends on those files, tell the user.";
  return `<seekcloud-notice>\n${body}\n</seekcloud-notice>\n\n`;
}
