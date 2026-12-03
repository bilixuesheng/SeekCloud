import { useState } from "react";
import { type ApiError, api } from "../api";
import { setCached, useCached } from "../cached";
import { type PlainKey, useT } from "../i18n";
import { errorText } from "../i18n/errors";
import { durationParts } from "../i18n/format";
import { toast, useErrorToast } from "../ui/toast";

export const HOST_OFFLINE_GRACE = "/api/settings/host-offline-grace";
export const SANDBOX_IDLE = "/api/settings/sandbox-idle";
export const SANDBOX_RECLAIM = "/api/settings/sandbox-reclaim";

/** 设置里的"会话"一类。 */
export function SessionSettings() {
  return (
    <>
      {/* 和主站 settings.ts 的 SANDBOX_IDLE_CHOICES 一致（#32） */}
      <DurationSetting
        url={SANDBOX_IDLE}
        field="minutes"
        unit="minute"
        choices={[5, 10, 15, 30, 60]}
        name="sandbox-idle"
        title="sessionSettings.idle"
        hint="sessionSettings.idleHint"
      />
      {/* 和 SANDBOX_RECLAIM_CHOICES 一致（#32） */}
      <DurationSetting
        url={SANDBOX_RECLAIM}
        field="days"
        unit="day"
        choices={[1, 3, 7, 14, 30]}
        name="sandbox-reclaim"
        title="sessionSettings.reclaim"
        hint="sessionSettings.reclaimHint"
      />
      {/* 宿主机断开连接多久以后，把它上面运行中的会话标为失败（#91）。和 HOST_OFFLINE_GRACE_CHOICES 一致，单位是秒 */}
      <DurationSetting
        url={HOST_OFFLINE_GRACE}
        field="seconds"
        unit="minute"
        perUnit={60}
        choices={[60, 120, 300, 600, 1800]}
        name="host-offline-grace"
        title="sessionSettings.grace"
        hint="sessionSettings.graceHint"
      />
    </>
  );
}

/**
 * 一项选时长的设置：几个固定的值排成分段，点了当场存，存不上拨回并提示。
 * perUnit：接口里的数是显示单位的几分之一（宿主机断开后等待按秒存、按分钟显示）。
 */
function DurationSetting(props: {
  url: string;
  field: string;
  unit: "minute" | "day";
  perUnit?: number;
  choices: number[];
  name: string;
  title: PlainKey;
  hint: PlainKey;
}) {
  const { url, field, unit, perUnit = 1, choices, name, title, hint } = props;
  const t = useT();
  const loaded = useCached<Record<string, number>>(url);
  const current = loaded.data?.[field];
  const [failed, setError] = useState<string>();
  const error = failed ?? loaded.error;
  useErrorToast(error);

  const choose = async (next: number) => {
    if (current === undefined || next === current) return;
    const before = current;
    setCached(url, { [field]: next });
    setError(undefined);
    try {
      await api(url, { [field]: next }, "PUT");
    } catch (e) {
      setCached(url, { [field]: before });
      toast(errorText(e as ApiError), "error");
    }
  };

  return (
    <section className="settings-section settings-group">
      <h2>{t(title)}</h2>
      <fieldset className="segmented" disabled={current === undefined}>
        <legend className="visually-hidden">{t(title)}</legend>
        {choices.map((choice) => (
          <label key={choice} className={`segment${current === choice ? " current" : ""}`}>
            <input
              type="radio"
              name={name}
              value={choice}
              checked={current === choice}
              onChange={() => void choose(choice)}
            />
            <DurationLabel amount={choice / perUnit} unit={unit} />
          </label>
        ))}
      </fieldset>
      <p className="settings-group-hint">{t(hint)}</p>
    </section>
  );
}

/** 分段里的一个时长：数字在上、单位在下（英文的 "10 minutes" 放不进一段）；读屏读成一句。 */
function DurationLabel({ amount, unit }: { amount: number; unit: "minute" | "day" }) {
  const { value, unit: label } = durationParts(amount, unit);
  return (
    <span className="segment-label segment-stack">
      <span className="segment-value">{value}</span> <span className="segment-unit">{label}</span>
    </span>
  );
}
