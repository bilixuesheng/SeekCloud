import { createRoute, z } from "@hono/zod-openapi";
import type { AppDeps } from "../app";
import { apiError, errorResponse, notLoggedIn } from "../errors";
import { canSkipThinking, platformCallCost } from "../models/providers";
import { clientIp } from "../rate-limit";
import { normalizeModelRef, type Sessions } from "../sessions/sessions";
import {
  AiLabelsValue,
  EffortValue,
  HOST_OFFLINE_GRACE_CHOICES,
  HostOfflineGraceValue,
  LanguageValue,
  ProxyHopsValue,
  readSetting,
  SANDBOX_IDLE_CHOICES,
  SANDBOX_RECLAIM_CHOICES,
  SandboxIdleValue,
  SandboxReclaimValue,
  writeSetting,
} from "../settings";
import { jsonBody as json, newRouter } from "./router";

const AiLabels = AiLabelsValue.openapi("AiLabels", {
  description:
    "AI 标识的两个开关。signature：issue、PR、评论末尾的署名；commitTrailer：提交说明末尾的尾注。",
});

const getAiLabelsRoute = createRoute({
  method: "get",
  path: "/ai-labels",
  summary: "AI 标识的开关",
  responses: {
    200: { description: "两个开关，默认都开", ...json(AiLabels) },
    401: errorResponse("没有登录"),
  },
});

const putAiLabelsRoute = createRoute({
  method: "put",
  path: "/ai-labels",
  summary: "修改 AI 标识的开关",
  description: "改了以后，运行中的会话跟着变，不用重开。",
  request: { body: { ...json(AiLabels), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(AiLabels) },
    400: errorResponse("请求格式不对"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const DefaultEffort = z
  .object({ effort: EffortValue })
  .openapi("DefaultEffort", { description: "新会话默认的思考强度" });

const getDefaultEffortRoute = createRoute({
  method: "get",
  path: "/default-effort",
  summary: "新会话默认的思考强度",
  responses: {
    200: { description: "没改过时是 high", ...json(DefaultEffort) },
    401: errorResponse("没有登录"),
  },
});

const putDefaultEffortRoute = createRoute({
  method: "put",
  path: "/default-effort",
  summary: "修改新会话默认的思考强度",
  description: "只影响之后发起的会话，已有的会话不变。",
  request: { body: { ...json(DefaultEffort), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(DefaultEffort) },
    400: errorResponse("请求格式不对"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const HostOfflineGrace = z.object({ seconds: HostOfflineGraceValue }).openapi("HostOfflineGrace", {
  description: `宿主机断线多久以后，把它上面运行中的会话标为失败。可选：${HOST_OFFLINE_GRACE_CHOICES.join("、")} 秒`,
});

const getHostOfflineGraceRoute = createRoute({
  method: "get",
  path: "/host-offline-grace",
  summary: "宿主机断线多久以后把会话标为失败",
  responses: {
    200: { description: "没改过时是 120 秒", ...json(HostOfflineGrace) },
    401: errorResponse("没有登录"),
  },
});

const putHostOfflineGraceRoute = createRoute({
  method: "put",
  path: "/host-offline-grace",
  summary: "修改宿主机断线多久以后把会话标为失败",
  description: "已经断线的宿主机也按新的时长算。",
  request: { body: { ...json(HostOfflineGrace), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(HostOfflineGrace) },
    400: errorResponse("不支持这个时长"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const SandboxIdle = z.object({ minutes: SandboxIdleValue }).openapi("SandboxIdle", {
  description: `会话等待回复多久以后让沙箱休眠（停下，文件留着，再发消息时接着用）。可选：${SANDBOX_IDLE_CHOICES.join("、")} 分钟`,
});

const getSandboxIdleRoute = createRoute({
  method: "get",
  path: "/sandbox-idle",
  summary: "会话等待回复多久以后让沙箱休眠",
  responses: {
    200: { description: "没改过时是 5 分钟", ...json(SandboxIdle) },
    401: errorResponse("没有登录"),
  },
});

const putSandboxIdleRoute = createRoute({
  method: "put",
  path: "/sandbox-idle",
  summary: "修改会话等待回复多久以后让沙箱休眠",
  description: "已经在等待回复的会话也按新的时长算。",
  request: { body: { ...json(SandboxIdle), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(SandboxIdle) },
    400: errorResponse("不支持这个时长"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const SandboxReclaim = z.object({ days: SandboxReclaimValue }).openapi("SandboxReclaim", {
  description: `沙箱休眠多久以后回收（删掉沙箱和它的文件；再发消息时从会话分支重建）。可选：${SANDBOX_RECLAIM_CHOICES.join("、")} 天`,
});

const getSandboxReclaimRoute = createRoute({
  method: "get",
  path: "/sandbox-reclaim",
  summary: "沙箱休眠多久以后回收",
  responses: {
    200: { description: "没改过时是 7 天", ...json(SandboxReclaim) },
    401: errorResponse("没有登录"),
  },
});

const putSandboxReclaimRoute = createRoute({
  method: "put",
  path: "/sandbox-reclaim",
  summary: "修改沙箱休眠多久以后回收",
  description:
    "已经在休眠的沙箱也按新的时长算。宿主机磁盘超过 80% 时不等满这个时长，先回收休眠最久的。",
  request: { body: { ...json(SandboxReclaim), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(SandboxReclaim) },
    400: errorResponse("不支持这个时长"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const ProxyHops = z.object({ hops: ProxyHopsValue }).openapi("ProxyHops", {
  description:
    "主站前面有几层反向代理（0 到 5）。0：主站直接对外，按连接的来源地址认客户端，不看 X-Forwarded-For；N：取 X-Forwarded-For 的倒数第 N 个。",
});

const ProxyHopsView = ProxyHops.extend({
  yourAddress: z.string().openapi({
    description: "按现在的层数，主站认出来的发这个请求的人的地址，给管理员核对层数对不对",
  }),
}).openapi("ProxyHopsView");

const getProxyHopsRoute = createRoute({
  method: "get",
  path: "/proxy-hops",
  summary: "主站前面有几层反向代理",
  description:
    "按来源限速、登录设备和访问记录里的地址都按它取。没改过时是安装时写的值（环境变量 SEEKCLOUD_PROXY_HOPS），没写过是 1。",
  responses: {
    200: { description: "层数和按它认出来的你的地址", ...json(ProxyHopsView) },
    401: errorResponse("没有登录"),
  },
});

const putProxyHopsRoute = createRoute({
  method: "put",
  path: "/proxy-hops",
  summary: "修改主站前面有几层反向代理",
  description:
    "填多了，客户端能自己填 X-Forwarded-For 冒充别的地址、绕过按来源的限速；填少了，所有人都算成代理的地址，一个人输错密码就会让所有人一起被暂停。",
  request: { body: { ...json(ProxyHops), required: true } },
  responses: {
    200: { description: "改好以后的层数和按它认出来的你的地址", ...json(ProxyHopsView) },
    400: errorResponse("层数要是 0 到 5 的整数"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const PlatformModel = z.object({ model: z.string().max(300) }).openapi("PlatformModel", {
  description:
    "平台自己发起的模型调用（判断会话是否在等你输入这些）用哪个模型：提供方/模型（/api/models 的 id），或者 auto（自动，用能用的模型里最省的那个）。",
});

const DefaultModel = z.object({ model: z.string().max(300) }).openapi("DefaultModel", {
  description:
    "新会话默认的模型（提供方/模型）。模型选择器里选了就记下（照 dsh）；空字符串是没选过，用第一个能用的模型。",
});

const getDefaultModelRoute = createRoute({
  method: "get",
  path: "/default-model",
  summary: "新会话默认的模型",
  responses: {
    200: { description: "没选过时是空字符串", ...json(DefaultModel) },
    401: errorResponse("没有登录"),
  },
});

const putDefaultModelRoute = createRoute({
  method: "put",
  path: "/default-model",
  summary: "修改新会话默认的模型",
  request: { body: { ...json(DefaultModel), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(DefaultModel) },
    400: errorResponse("不支持这个模型"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const Language = z.object({ language: LanguageValue }).openapi("Language", {
  description: "界面语言：auto（跟随浏览器）、zh-CN（简体中文）、en（English）",
});

const getLanguageRoute = createRoute({
  method: "get",
  path: "/language",
  summary: "界面语言",
  responses: {
    200: { description: "没改过时是 auto", ...json(Language) },
    401: errorResponse("没有登录"),
  },
});

const putLanguageRoute = createRoute({
  method: "put",
  path: "/language",
  summary: "修改界面语言",
  description: "跟着管理员存，换一台设备登录也用它。",
  request: { body: { ...json(Language), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(Language) },
    400: errorResponse("不支持这种语言"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const PlatformCandidate = z
  .object({
    ref: z.string(),
    name: z.string(),
    providerName: z.string(),
    cost: z
      .tuple([z.number(), z.number()])
      .nullable()
      .openapi({ description: "每百万 token 的输入、输出价格（美元）；不知道时为空" }),
    callCost: z.number().nullable().openapi({
      description: "估一次平台调用的价钱（美元，约 2000 个输入 token、20 个输出 token）",
    }),
    canSkipThinking: z.boolean().openapi({ description: "能不能关掉思考" }),
  })
  .openapi("PlatformCandidate");

const PlatformModelState = PlatformModel.extend({
  resolved: z
    .string()
    .nullable()
    .openapi({ description: "现在实际用的模型（提供方/模型）；一个能用的模型都没有时为空" }),
  basis: z.enum(["chosen", "price", "order", "none"]).openapi({
    description:
      "chosen：用的是选的那个；price：自动，按目录或填写的价格挑了最省的；order：自动，没有价格，按列表顺序用了第一个；none：没有能用的模型",
  }),
  candidates: z.array(PlatformCandidate).openapi({ description: "能选的模型，按提供方和列表顺序" }),
}).openapi("PlatformModelState");

const getPlatformModelRoute = createRoute({
  method: "get",
  path: "/platform-model",
  summary: "平台自己发起的模型调用用哪个模型",
  description: "连同现在实际用的是哪个、为什么，以及每个能选的模型的价格。",
  responses: {
    200: { description: "没改过时是 auto", ...json(PlatformModelState) },
    401: errorResponse("没有登录"),
  },
});

const putPlatformModelRoute = createRoute({
  method: "put",
  path: "/platform-model",
  summary: "修改平台自己发起的模型调用用哪个模型",
  request: { body: { ...json(PlatformModel), required: true } },
  responses: {
    200: { description: "改好以后的值", ...json(PlatformModelState) },
    400: errorResponse("不支持这个模型"),
    401: errorResponse("没有登录"),
    403: errorResponse("这项设置不能修改（主干里不会出现）"),
  },
});

const locked = apiError("setting_locked", "这项设置不能修改");

/** 设置窗口里的全站设置。 */
export function settingsRoutes(deps: AppDeps, sessions: Sessions) {
  return newRouter()
    .openapi(getAiLabelsRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      return c.json(await readSetting(deps, "ai_labels", { userId: me.id }), 200);
    })
    .openapi(putAiLabelsRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const value = c.req.valid("json");
      if (!(await writeSetting(deps, "ai_labels", { userId: me.id }, value))) {
        return c.json(locked, 403);
      }
      await sessions.aiLabelsChanged(value);
      return c.json(value, 200);
    })
    .openapi(getDefaultEffortRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      return c.json({ effort: await readSetting(deps, "default_effort", { userId: me.id }) }, 200);
    })
    .openapi(putDefaultEffortRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { effort } = c.req.valid("json");
      if (!(await writeSetting(deps, "default_effort", { userId: me.id }, effort))) {
        return c.json(locked, 403);
      }
      return c.json({ effort }, 200);
    })
    .openapi(getHostOfflineGraceRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const seconds = await readSetting(deps, "host_offline_grace", { userId: me.id });
      return c.json({ seconds }, 200);
    })
    .openapi(putHostOfflineGraceRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { seconds } = c.req.valid("json");
      if (!(await writeSetting(deps, "host_offline_grace", { userId: me.id }, seconds))) {
        return c.json(locked, 403);
      }
      return c.json({ seconds }, 200);
    })
    .openapi(getSandboxIdleRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const minutes = await readSetting(deps, "sandbox_idle_minutes", { userId: me.id });
      return c.json({ minutes }, 200);
    })
    .openapi(putSandboxIdleRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { minutes } = c.req.valid("json");
      if (!(await writeSetting(deps, "sandbox_idle_minutes", { userId: me.id }, minutes))) {
        return c.json(locked, 403);
      }
      return c.json({ minutes }, 200);
    })
    .openapi(getSandboxReclaimRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const days = await readSetting(deps, "sandbox_reclaim_days", { userId: me.id });
      return c.json({ days }, 200);
    })
    .openapi(putSandboxReclaimRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { days } = c.req.valid("json");
      if (!(await writeSetting(deps, "sandbox_reclaim_days", { userId: me.id }, days))) {
        return c.json(locked, 403);
      }
      return c.json({ days }, 200);
    })
    .openapi(getProxyHopsRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const hops = await readSetting(deps, "proxy_hops", { userId: me.id });
      return c.json({ hops, yourAddress: await clientIp(c, deps) }, 200);
    })
    .openapi(putProxyHopsRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { hops } = c.req.valid("json");
      if (!(await writeSetting(deps, "proxy_hops", { userId: me.id }, hops))) {
        return c.json(locked, 403);
      }
      return c.json({ hops, yourAddress: await clientIp(c, deps) }, 200);
    })
    .openapi(getLanguageRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      return c.json({ language: await readSetting(deps, "language", { userId: me.id }) }, 200);
    })
    .openapi(putLanguageRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { language } = c.req.valid("json");
      if (!(await writeSetting(deps, "language", { userId: me.id }, language))) {
        return c.json(locked, 403);
      }
      return c.json({ language }, 200);
    })
    .openapi(getDefaultModelRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      return c.json({ model: await readSetting(deps, "default_model", { userId: me.id }) }, 200);
    })
    .openapi(putDefaultModelRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { model } = c.req.valid("json");
      const chosen = model && normalizeModelRef(model);
      if (chosen && !(await sessions.models.find(chosen))) {
        return c.json(apiError("unknown_model", "不支持这个模型"), 400);
      }
      if (!(await writeSetting(deps, "default_model", { userId: me.id }, chosen))) {
        return c.json(locked, 403);
      }
      return c.json({ model: chosen }, 200);
    })
    .openapi(getPlatformModelRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      return c.json(await platformState(me.id), 200);
    })
    .openapi(putPlatformModelRoute, async (c) => {
      const me = await deps.identity.currentUser(c);
      if (!me) return c.json(notLoggedIn, 401);
      const { model } = c.req.valid("json");
      const chosen = model === "auto" ? model : normalizeModelRef(model);
      if (chosen !== "auto" && !(await sessions.models.find(chosen))) {
        return c.json(apiError("unknown_model", "不支持这个模型"), 400);
      }
      if (!(await writeSetting(deps, "platform_model", { userId: me.id }, chosen))) {
        return c.json(locked, 403);
      }
      return c.json(await platformState(me.id), 200);
    });

  /** 平台调用的模型：设置的值、现在实际用的、怎么挑的、能选的模型和价格。 */
  async function platformState(userId: string) {
    const models = sessions.models;
    const [model, choice, available] = await Promise.all([
      readSetting(deps, "platform_model", { userId }),
      models.platformChoice(userId),
      models.available(),
    ]);
    return {
      model,
      resolved: choice.model?.ref ?? null,
      basis: choice.basis,
      candidates: available.flatMap(({ row, models: list }) =>
        list.map((m) => ({
          ref: m.ref,
          name: m.name,
          providerName: row.name,
          cost: m.cost,
          callCost: platformCallCost(m) ?? null,
          canSkipThinking: canSkipThinking(m),
        })),
      ),
    };
  }
}
