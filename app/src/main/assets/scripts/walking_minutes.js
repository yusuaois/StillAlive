// Walking minutes: how much you moved in the last hour, and per hour today.
// "Walking" here is the time the posture was ACTIVE, so no step counter is needed.

export const manifest = {
  id: "walking_minutes",
  name: { en: "Walking minutes", de: "Gehminuten", zh: "行走分钟数" },
  version: "1.0.0",
  description: {
    en: "Active minutes in the last hour as a KPI, and active minutes per hour today.",
    de: "Aktive Minuten der letzten Stunde als Kennzahl und aktive Minuten pro Stunde heute.",
    zh: "把最近一小时的活动分钟数作为 KPI，并显示今天每小时的活动分钟数。",
  },
  capabilities: ["data.read:sedentary.*", "metrics.write", "widgets"],
  triggers: [{ every: "15m" }],
  metrics: [
    {
      id: "last_hour",
      name: { en: "Active in the last hour", de: "Aktiv in der letzten Stunde", zh: "最近一小时的活动" },
      unit: "ms",
      aggregations: ["last", "avg", "max"],
      default: "last",
    },
  ],
};

export async function onTrigger(trigger) {
  const active = await sa.data.query({ metric: "sedentary.active_time", range: "last:1h", agg: "sum" });
  await sa.metrics.push("last_hour", active.value ?? 0);

  await sa.ui.widget({
    id: "last-hour",
    preset: "kpi",
    title: { en: "Active, last hour", de: "Aktiv, letzte Stunde", zh: "活动，最近一小时" },
    bindings: { value: { metric: "user.walking_minutes.last_hour", range: "today", agg: "last" } },
    options: { unit: "min", better: "higher" },
  });
  await sa.ui.widget({
    id: "per-hour",
    preset: "bar",
    title: { en: "Active per hour", de: "Aktiv pro Stunde", zh: "每小时活动" },
    bindings: { series: { metric: "sedentary.active_time", range: "today", bucket: "hour", agg: "sum" } },
    options: { unit: "min" },
    span: 2,
  });
}
