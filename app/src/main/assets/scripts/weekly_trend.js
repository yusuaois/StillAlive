// Weekly sitting trend: is your daily sitting time going up or down?
// Fits a straight line through the last 7 days of sitting time (days without data are left out)
// and publishes its slope, the change of daily sitting time per day in ms.

export const manifest = {
  id: "weekly_trend",
  name: { en: "Weekly sitting trend", de: "Sitztrend der Woche", zh: "一周坐着时间趋势" },
  version: "1.0.0",
  description: {
    en: "The trend of your daily sitting time over the last 7 days.",
    de: "Der Trend deiner täglichen Sitzzeit über die letzten 7 Tage.",
    zh: "最近 7 天每天坐着时间的趋势。",
  },
  capabilities: ["data.read:sedentary.*", "metrics.write", "widgets"],
  triggers: [{ every: "1h" }],
  metrics: [
    {
      id: "trend",
      name: { en: "Sitting trend per day", de: "Sitztrend pro Tag", zh: "每天坐着时间趋势" },
      unit: "ms",
      aggregations: ["last", "avg", "min", "max"],
      default: "last",
    },
  ],
};

function slope(points) {
  if (points.length < 2) return null;
  const n = points.length;
  const mx = points.reduce((s, p) => s + p.x, 0) / n;
  const my = points.reduce((s, p) => s + p.y, 0) / n;
  const sxx = points.reduce((s, p) => s + (p.x - mx) ** 2, 0);
  const sxy = points.reduce((s, p) => s + (p.x - mx) * (p.y - my), 0);
  return sxx === 0 ? null : sxy / sxx;
}

export async function onTrigger(trigger) {
  const week = await sa.data.query({ metric: "sedentary.sitting_time", range: "days:7", bucket: "day", agg: "sum" });
  const points = week.buckets
    .map((bucket, day) => ({ x: day, y: bucket.value }))
    .filter((p) => p.y !== null && p.y > 0);
  const perDay = slope(points);
  sa.log("days with data:", points.length, "slope ms/day:", perDay);
  if (perDay === null) return;
  await sa.metrics.push("trend", Math.round(perDay));

  await sa.ui.widget({
    id: "trend",
    preset: "kpi",
    title: { en: "Sitting trend per day", de: "Sitztrend pro Tag", zh: "每天坐着时间趋势" },
    bindings: { value: { metric: "user.weekly_trend.trend", range: "days:7", agg: "last" } },
    options: { better: "lower" },
  });
  await sa.ui.widget({
    id: "week",
    preset: "line",
    title: { en: "Sitting, last 7 days", de: "Sitzzeit, letzte 7 Tage", zh: "坐着的时间，最近 7 天" },
    bindings: { series: { metric: "sedentary.sitting_time", range: "days:7", bucket: "day", agg: "sum" } },
    options: { unit: "h" },
    span: 2,
  });
}
