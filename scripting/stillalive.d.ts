/** A text, or one text per language; English is required. */
type SaText = string | { en: string; de?: string; zh?: string; [language: string]: string | undefined };

/** A capability declared in the manifest; `data.read:` takes an ID or a prefix ending in `.*`. */
type SaCapability =
  | `data.read:${string}`
  | "metrics.write"
  | "events.emit"
  | "notify"
  | "widgets"
  | "storage";

/** A duration such as `"30s"`, `"15m"`, `"1h"` or `"7d"`. */
type SaDuration = `${number}${"s" | "m" | "h" | "d"}`;
/** A time range: a named period, the last duration, the last N days or explicit epoch ms bounds. */
type SaRange = "today" | "yesterday" | "this_week" | `last:${SaDuration}` | `days:${number}` | { from: number; to: number };
/** Bucket size of a bucketed query. */
type SaBucket = "minute" | "half_hour" | "hour" | "day";
/** Aggregation of metric values. */
type SaAggregation = "sum" | "avg" | "min" | "max" | "last" | "count";
/** Units a script metric may use; `"1"` is dimensionless. */
type SaUnit = "ms" | "s" | "epoch_ms" | "ml" | "steps" | "count" | "ratio" | "1" | "m/s2" | "m/s3" | "rad/s" | "rad" | "hz";

/** A metric the script publishes as `user.<script>.<id>`; the unit defaults to `"1"` (dimensionless). */
interface SaMetricDeclaration {
  id: string;
  name?: SaText;
  description?: SaText;
  unit?: SaUnit;
  aggregations?: SaAggregation[];
  default?: SaAggregation;
}

/** A trigger: a period of at least 1m, or an event type (or prefix `.*`) with optional payload filter. */
type SaTriggerDeclaration =
  | { every: SaDuration }
  | { event: string; where?: Record<string, string | number | boolean> };

/** The `manifest` export of a script. */
interface SaManifest {
  id: string;
  name: SaText;
  version: string;
  description?: SaText;
  capabilities?: SaCapability[];
  triggers?: SaTriggerDeclaration[];
  metrics?: SaMetricDeclaration[];
}

/** An event; `at` is epoch ms. */
interface SaEvent {
  type: string;
  at: number;
  source: string;
  payload: Record<string, unknown>;
}

/** The argument of `onTrigger`: a periodic tick, a matching event or a manual run. */
type SaTrigger =
  | { type: "every"; at: number; every: SaDuration; catchUp?: boolean }
  | { type: "event"; at: number; event: SaEvent }
  | { type: "manual"; at: number };

/** A metric query; `offset` shifts the range into the past, e.g. `"-1d"` = the same period yesterday. */
interface SaQuery {
  metric: string;
  range: SaRange;
  offset?: `-${SaDuration}`;
  bucket?: SaBucket;
  agg?: SaAggregation;
}

/** Result of a query; `value` is set for unbucketed queries, in the metric's canonical unit (durations in ms). */
interface SaSeries {
  metric: string;
  unit: string;
  agg: SaAggregation;
  bucket: SaBucket | null;
  from: number;
  to: number;
  value: number | null;
  buckets: { start: number; end: number; value: number | null }[];
  summary: { min: number | null; max: number | null; mean: number | null; sum: number | null; count: number } | null;
  computedAt: number;
}

/** UI preset of a widget. */
type SaPreset = "status" | "kpi" | "progress" | "line" | "bar" | "timeline" | "countdown" | "list" | "actions" | "day_summary" | "table";

/** Dashboard page a widget is shown on. */
type SaPage = "home" | "activity" | "hydration" | "statistics";

/** A dashboard widget: page defaults to `"home"`, span 1 = half and 2 = full width; buttons can only run the script. */
interface SaWidget {
  id: string;
  preset: SaPreset;
  title: SaText;
  page?: SaPage;
  bindings?: Record<string, SaQuery | SaQuery[] | { state: string; range?: SaRange } | { events: string; where?: Record<string, unknown>; range?: SaRange; limit?: number }>;
  options?: {
    unit?: "ms" | "s" | "min" | "h" | "ml" | "l" | "%" | "ratio" | "count" | "steps";
    compareTo?: "yesterday" | "last_week";
    better?: "higher" | "lower";
    goal?: number;
    showConfidence?: boolean;
    movingAverage?: number;
    averageLine?: boolean;
    day?: number;
    buttons?: { label: SaText; action: "run"; args?: Record<string, unknown> }[];
  };
  span?: 1 | 2;
}

/** A notification; a new one with the same `key` replaces the previous one. */
interface SaNotification {
  title: SaText;
  body?: SaText;
  key?: string;
  priority?: "low" | "normal" | "high";
}

/** The `sa` API available to scripts. */
interface SaApi {
  data: {
    /** Runs a metric query; needs a `data.read` capability for the metric. */
    query(query: SaQuery): Promise<SaSeries>;
    /** Returns the latest value of a metric, or null. */
    latest(metric: string): Promise<number | null>;
    /** Returns events of a type or prefix, by default from today and at most 50 (limit up to 200). */
    events(filter: { type: string; where?: Record<string, string | number | boolean>; range?: SaRange; limit?: number }): Promise<SaEvent[]>;
    /** Returns the current posture and activity class with confidence and start time. */
    posture(): Promise<{ posture: "SEDENTARY" | "STANDING" | "ACTIVE" | "UNKNOWN" | "NOT_CARRIED"; activity: string; confidence: number; since: number; sensing: boolean }>;
    /** Returns the current value of a state and since when it holds. */
    state(state: string): Promise<{ value: string | null; since: number | null; confidence: number | null }>;
  };
  metrics: {
    /** Declares a metric at run time and returns its full ID. */
    define(metric: SaMetricDeclaration): Promise<string>;
    /** Pushes a finite value for a declared metric, optionally at a past epoch ms time. */
    push(id: string, value: number, at?: number): Promise<null>;
  };
  events: {
    /** Emits the event `user.<script>.<name>` with an object payload of at most 4 KB. */
    emit(name: string, payload?: Record<string, unknown>): Promise<null>;
  };
  ui: {
    /** Creates or replaces a widget of this script. */
    widget(spec: SaWidget): Promise<null>;
    /** Removes a widget of this script. */
    removeWidget(id: string): Promise<null>;
  };
  /** Sends a notification now and returns its key. */
  notify(notification: SaNotification): Promise<string>;
  reminders: {
    /** Schedules a notification at epoch ms `at` or after duration `in`; returns its key. */
    schedule(reminder: SaNotification & ({ at: number } | { in: SaDuration })): Promise<string>;
    /** Cancels a scheduled notification by key. */
    cancel(key: string): Promise<null>;
  };
  storage: {
    /** Reads a value from the script's private storage. */
    get(key: string): Promise<unknown>;
    /** Writes a value to the script's private storage; `null` deletes the key. */
    set(key: string, value: unknown): Promise<null>;
  };
  /** Writes to the script's run log. */
  log(...values: unknown[]): void;
  /** Session time in epoch ms (virtual during a replay); `Date.now()` and `new Date()` follow it too. */
  now(): number;
}

/** The StillAlive scripting API. */
declare const sa: SaApi;

/** Base class of the errors thrown by `sa.*` calls. */
declare class SaError extends Error {}
/** A call needs a capability the script was not granted. */
declare class SaPermissionError extends SaError {}
/** A call had invalid arguments. */
declare class SaValidationError extends SaError {}
/** A call exceeded a script limit. */
declare class SaLimitError extends SaError {}
