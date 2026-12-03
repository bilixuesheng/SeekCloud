import { createRoute, z } from "@hono/zod-openapi";
import { sql } from "drizzle-orm";
import type { Context } from "hono";
import { bodyLimit } from "hono/body-limit";
import { csrf } from "hono/csrf";
import { secureHeaders } from "hono/secure-headers";
import type { Database } from "./db/client";
import { apiError, handleError } from "./errors";
import { ModelGateway } from "./gateway/gateway";
import type { GitHub } from "./github/port";
import { registerMaintenance } from "./maintenance";
import { createModelCatalog, type ModelCatalog } from "./models/providers";
import type { OutboundNetwork } from "./network/address";
import type {
  Clock,
  ErrorPresentation,
  Identity,
  ModelAdmission,
  ProviderRouting,
  SettingsPolicy,
} from "./ports";
import { accountRoutes } from "./routes/account";
import { gatewayRoutes } from "./routes/gateway";
import { githubAuthRoutes, githubRoutes } from "./routes/github";
import { meRoutes } from "./routes/me";
import { modelRoutes } from "./routes/model";
import { newRouter } from "./routes/router";
import { sessionRoutes } from "./routes/sessions";
import { settingsRoutes } from "./routes/settings";
import { sidebarRoutes } from "./routes/sidebar";
import type { SecretBox } from "./secrets";
import type { HostLink } from "./sessions/host";
import { PinTitles } from "./sessions/pin-title";
import { Sessions } from "./sessions/sessions";
import { WaitingCheck } from "./sessions/waiting-check";

export interface AppDeps {
  version: string;
  db: Database;
  clock: Clock;
  /**
   * Cookie 总是带 Secure（只走 HTTPS）：主站对外的地址（PUBLIC_URL）是 HTTPS 时开。不开时按每个请求是不是经 HTTPS
   * 来的定（https.ts 的 secureCookie）。
   */
  secureCookies: boolean;
  github: GitHub;
  /** 加密存放令牌等敏感内容。 */
  secrets: SecretBox;
  /**
   * 主站对外的地址（环境变量 PUBLIC_URL）。通行密钥（#100）的 rpId 和来源按它定：不填，或者不是 HTTPS
   * （本机的 localhost 除外）时不能用通行密钥。
   */
  publicUrl?: string;
  /** 沙箱宿主机。还没有接上时，新会话留在排队中。 */
  host?: HostLink;
  /** 主站自己的数据目录：导出数据的压缩包放在这里的 exports 下面。 */
  dataDir: string;
  /** 扩展点：这个请求是谁的，以及登录相关的接口。主干是 auth/admin-identity.ts 的 adminIdentity。 */
  identity: Identity;
  /** 扩展点：设置的默认值和能不能改。主干是 settings.ts 的 adminSettings。 */
  settingsPolicy: SettingsPolicy;
  /** 扩展点：模型调用的准入和记录。主干是 gateway/trunk.ts 的 usageAdmission。 */
  modelAdmission: ModelAdmission;
  /** 扩展点：模型调用发给哪个提供方。主干是 gateway/trunk.ts 的 deepseekRouting。 */
  providerRouting: ProviderRouting;
  /** 扩展点：上游出错时浏览器里看到什么。主干是 gateway/trunk.ts 的 transparentErrors。 */
  errorPresentation: ErrorPresentation;
  /** 模型网关发给上游用的 fetch。测试里换成假的提供方（src/testing/fake-model.ts）；不填就用全局的。 */
  modelFetch?: typeof fetch;
  /** 主站替沙箱抓网页时怎么解析域名、哪些地址能连（network/address.ts）。测试里换成本地的假网站。 */
  outboundNetwork?: OutboundNetwork;
  /** 网页抓取的超时，默认 30 秒。测试里改短。 */
  webFetchTimeoutMs?: number;
  /** 事件流多久发一次保活（同时再核对一次登录状态），默认 25 秒。测试里改短。 */
  streamKeepaliveMs?: number;
  /**
   * 平台自己发起的模型调用（判断是否在等输入 #140、置顶消息的短标题，platform-call.ts）。默认开；false 时
   * 只用规则（测试默认关：这些调用会抢走测试给假模型排好的回复）。timeoutMs 换掉两处的超时（测试用）。
   */
  platformCalls?: false | { timeoutMs?: number };
  /** 读环境变量（模型提供方没填 key 时读，#113）。不填就是 process.env；测试里换掉。 */
  env?: Record<string, string | undefined>;
  /**
   * DeepSeek 发布的模型列表（models/deepseek-listing.ts）：默认开，第一次要用时去取，之后约每十分钟刷新。
   * false 时只用内置的两个（测试默认关：它会抢走测试给假模型排好的回复）。
   */
  deepseekListing?: false | { timeoutMs?: number; maxAgeMs?: number };
  /**
   * 提供方和模型（models/providers.ts）。路由（configuredRouting）和 createApp 要用同一个（DeepSeek 发布的列表
   * 缓存在里面）：main.ts 里用 createModelCatalog 建好传进来；不填时 createApp 自己建一个。
   */
  models?: ModelCatalog;
}

const CheckResult = z.enum(["ok", "error"]);

/** 支持的最低安卓 App 版本。接口改得旧的 App 用不了时改这里（#125 发版时核对）。 */
export const MIN_APP_VERSION: string | null = null;

const Health = z.object({
  status: CheckResult,
  /** 固定是 seekcloud：安卓 App 连接服务器时靠它认出这是一台 SeekCloud。 */
  product: z.literal("seekcloud"),
  /** 登录以后才给：没登录的人按版本号去找已知的漏洞。 */
  version: z.string().optional(),
  /**
   * 这台主站支持的最低安卓 App 版本（#177）：App 连接时核对，太旧就提示更新。没登录也给。
   * null 是不限（还没有发过 App）。
   */
  minAppVersion: z.string().nullable(),
  database: CheckResult,
  time: z.string().openapi({ format: "date-time" }),
});

const healthRoute = createRoute({
  method: "get",
  path: "/api/health",
  summary: "健康检查",
  responses: {
    200: { description: "服务正常", content: { "application/json": { schema: Health } } },
    503: { description: "数据库不可用", content: { "application/json": { schema: Health } } },
  },
});

/** 接口的请求体最多这么大。消息最长 10 万字，按每个字 4 字节算也够。 */
const MAX_BODY_BYTES = 1024 * 1024;
/** GitHub 的 webhook 最大 25 MB，再大的它自己就不发了。 */
const MAX_WEBHOOK_BYTES = 25 * 1024 * 1024;
/** 模型请求每次都带着完整的上下文（加上图片），比别的接口大得多。调用方只有宿主机。 */
const MAX_GATEWAY_BYTES = 64 * 1024 * 1024;

const tooLarge = (c: Context) => c.json(apiError("body_too_large", "请求内容过大"), 413);
const apiBodyLimit = bodyLimit({ maxSize: MAX_BODY_BYTES, onError: tooLarge });
const webhookBodyLimit = bodyLimit({ maxSize: MAX_WEBHOOK_BYTES, onError: tooLarge });
const gatewayBodyLimit = bodyLimit({ maxSize: MAX_GATEWAY_BYTES, onError: tooLarge });

export function createApp(deps: AppDeps) {
  const app = newRouter();

  // 浏览器这边的几道保险，接口和页面（main.ts 里挂的静态文件）都带上。
  // - 内容安全策略：脚本只能来自本站，页面里不能有内联脚本。Agent 的输出是按白名单渲染的，
  //   这是万一漏了一处时的第二道保险。图片可以来自任何地址（Agent 回复里的图片）。
  // - 不允许别的网站把主站嵌进框架里（点击劫持）。
  // - 不发 HSTS：要不要强制 HTTPS 由前面的反向代理定，主站自己不知道是不是一直有 HTTPS。
  app.use(
    "*",
    secureHeaders({
      contentSecurityPolicy: {
        defaultSrc: ["'self'"],
        scriptSrc: ["'self'"],
        styleSrc: ["'self'", "'unsafe-inline'"],
        imgSrc: ["'self'", "data:", "blob:", "https:", "http:"],
        fontSrc: ["'self'", "data:"],
        connectSrc: ["'self'"],
        manifestSrc: ["'self'"],
        workerSrc: ["'self'"],
        objectSrc: ["'none'"],
        baseUri: ["'none'"],
        formAction: ["'self'"],
        frameAncestors: ["'none'"],
      },
      xFrameOptions: "DENY",
      referrerPolicy: "same-origin",
      strictTransportSecurity: false,
    }),
  );

  // 请求体有上限：登录、webhook 这些不用登录就能调的接口，不能让人发一个几 GB 的请求把内存占满。
  app.use("/api/*", (c, next) =>
    c.req.path === "/api/github/webhook"
      ? webhookBodyLimit(c, next)
      : c.req.path.startsWith("/api/gateway/")
        ? gatewayBodyLimit(c, next)
        : apiBodyLimit(c, next),
  );

  // 登录状态放在 Cookie 里，所以拒绝别的网站发来的表单请求。接口只收 JSON，跨站的 JSON 请求浏览器本来就拦。
  // 不看 Cookie 的请求不过这一道：模型网关（只认宿主机凭据，沙箱经它上传文件用的是 multipart），
  // 和带 Authorization 的请求（安卓 App 的设备令牌，#177）。身份来源对带 Authorization 的请求只按令牌认、
  // 不看 Cookie（ports.ts 的 Identity），别的网站的页面又加不上这个请求头。
  const sameSiteOnly = csrf();
  app.use("/api/*", (c, next) =>
    c.req.path.startsWith("/api/gateway/") || c.req.header("authorization") !== undefined
      ? next()
      : sameSiteOnly(c, next),
  );

  app.openapi(healthRoute, async (c) => {
    const database = await deps.db.execute(sql`select 1`).then(
      () => "ok" as const,
      () => "error" as const,
    );
    const signedIn =
      database === "ok" &&
      (await deps.identity.currentUser(c).then(
        (user) => Boolean(user),
        () => false,
      ));
    const body = {
      status: database,
      product: "seekcloud" as const,
      ...(signedIn ? { version: deps.version } : {}),
      minAppVersion: MIN_APP_VERSION,
      database,
      time: deps.clock.now().toISOString(),
    };
    return database === "ok" ? c.json(body, 200) : c.json(body, 503);
  });

  const models = deps.models ?? createModelCatalog(deps);
  const gateway = new ModelGateway(deps);
  app.route("/api/gateway", gatewayRoutes(deps, gateway, models));
  app.route("/api/auth/github", githubAuthRoutes(deps));
  const platform = deps.platformCalls;
  const sessions = new Sessions(
    deps,
    platform === false
      ? { models }
      : {
          models,
          waitingCheck: new WaitingCheck({ models }, gateway, platform),
          pinTitles: new PinTitles({ models }, gateway, platform),
        },
  );
  registerMaintenance(deps, "让闲置的沙箱休眠", () => sessions.sleepIdle());
  registerMaintenance(deps, "回收休眠太久的沙箱", () => sessions.reclaimIdle());
  app.route("/api/account", accountRoutes(deps));
  app.route("/api/auth", deps.identity.routes);
  app.route("/api/github", githubRoutes(deps, sessions));
  app.route("/api/settings", settingsRoutes(deps, sessions));
  app.route("/api", sessionRoutes(deps, sessions));
  app.route("/api", sidebarRoutes(deps, sessions));
  app.route("/api", meRoutes(deps));
  app.route(
    "/api",
    modelRoutes(deps, models, () => sessions.modelsChanged()),
  );

  app.onError(handleError);
  app.notFound((c) => c.json(apiError("not_found", "接口不存在"), 404));

  app.doc31("/api/openapi.json", {
    openapi: "3.1.0",
    info: {
      title: "SeekCloud",
      version: deps.version,
      description:
        "登录有两种方式：网页用 Cookie（POST /api/auth/login 设的）；安卓 App 用设备令牌，" +
        "登录时带 client: app 拿到，之后放在 Authorization: Bearer <令牌> 里。带了 Authorization 的请求只按令牌认，" +
        "不看 Cookie，也不做同站检查。模型网关（/api/gateway/）只认宿主机凭据。",
    },
  });

  return app;
}
