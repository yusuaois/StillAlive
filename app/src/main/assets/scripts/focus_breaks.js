// Focus breaks: a Pomodoro-style stand-up reminder, sent once per sitting bout after 25 minutes.
// Also keeps today's focus-break score: 100 means at least one break per 30 minutes of sitting.

export const manifest = {
  id: "focus_breaks",
  name: { en: "Focus breaks", de: "Fokuspausen", zh: "专注休息" },
  version: "1.0.0",
  description: {
    en: "Reminds you to stand up after 25 minutes of sitting and scores today's breaks.",
    de: "Erinnert nach 25 Minuten Sitzen ans Aufstehen und bewertet die Pausen des Tages.",
    zh: "坐满 25 分钟后提醒你站起来，并为今天的休息打分。",
  },
  capabilities: ["data.read:sedentary.*", "data.read:core.activity.*", "metrics.write", "widgets", "notify", "storage"],
  triggers: [{ every: "10m" }, { event: "core.activity.posture_changed" }],
  metrics: [
    {
      id: "score",
      name: { en: "Focus-break score", de: "Fokuspausen-Wert", zh: "专注休息得分" },
      unit: "1",
      aggregations: ["last", "avg", "min", "max"],
      default: "last",
    },
  ],
};

const FOCUS_BLOCK_MS = 25 * 60 * 1000;
const SITTING_PER_BREAK_MS = 30 * 60 * 1000;

export async function onTrigger(trigger) {
  const sitting = await sa.data.query({ metric: "sedentary.sitting_time", range: "today", agg: "sum" });
  const breaks = await sa.data.query({ metric: "sedentary.breaks_count", range: "today", agg: "sum" });
  const expected = Math.max(1, Math.floor((sitting.value ?? 0) / SITTING_PER_BREAK_MS));
  const score = Math.min(100, Math.round((100 * (breaks.value ?? 0)) / expected));
  await sa.metrics.push("score", score);

  await sa.ui.widget({
    id: "score",
    preset: "progress",
    title: { en: "Focus-break score", de: "Fokuspausen-Wert", zh: "专注休息得分" },
    bindings: { value: { metric: "user.focus_breaks.score", range: "today", agg: "last" } },
    options: { goal: 100, better: "higher" },
  });

  const bout = await sa.data.state("sedentary.bout");
  if (bout.value !== "BOUT") return;
  const sittingFor = sa.now() - bout.since;
  const remindedBout = await sa.storage.get("remindedBout");
  if (sittingFor >= FOCUS_BLOCK_MS && remindedBout !== bout.since) {
    await sa.notify({
      key: "focus",
      title: { en: "Focus block done", de: "Fokusblock geschafft", zh: "一个专注时段结束了" },
      body: {
        en: `You have been sitting for ${Math.round(sittingFor / 60000)} min. Stand up for a few minutes.`,
        de: `Du sitzt seit ${Math.round(sittingFor / 60000)} min. Steh für ein paar Minuten auf.`,
        zh: `你已经坐了 ${Math.round(sittingFor / 60000)} 分钟。站起来活动几分钟吧。`,
      },
    });
    await sa.storage.set("remindedBout", bout.since);
    sa.log("reminded after", Math.round(sittingFor / 60000), "min");
  }
}
