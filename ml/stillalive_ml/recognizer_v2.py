"""Activity recognition v2, the Python reference of the app's `PocketRecognizer`, checked by a golden decision sequence:
pocket placement from proximity, a motion model, sitting vs standing from the thigh inclination, an HMM smoother, and
off-body detection that presumes sitting when the phone was put down after sitting."""
from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np

from . import features_v2 as f2
from .smoothing import SmootherConfig

MOTION_CLASSES = ["WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "STILL"]
#: The smoother's classes in v1 order; v2 never emits LYING.
CLASSES = ["WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "SITTING", "STANDING", "LYING"]
POSTURE = {"WALKING": "ACTIVE", "WALKING_UPSTAIRS": "ACTIVE", "WALKING_DOWNSTAIRS": "ACTIVE",
           "SITTING": "SEDENTARY", "LYING": "SEDENTARY", "STANDING": "STANDING",
           "PRESUMED_SITTING": "SEDENTARY", "OFF_BODY": "UNKNOWN"}
HOP_MS = 64 * 20
WINDOW_MS = 128 * 20


@dataclass(frozen=True)
class RecognizerConfig:
    """Algorithm parameters (not health values), shipped as the `recognizer` block of `activity_v2.json`."""
    sit_threshold: float = 0.5
    sit_slope: float = 25.0
    hand_hold: float = 0.95
    pocket_leave: int = 2
    align_min: float = 0.95
    floor_gyro: float = 0.01
    floor_acc: float = 0.07
    enter_windows: int = 3
    pickup_align: float = 0.85
    pickup_gyro: float = 0.3
    pickup_acc: float = 0.5
    prior_min_ms: int = 15_000
    presumed_cap_ms: int = 2 * 3600 * 1000
    smoother: SmootherConfig = field(default_factory=SmootherConfig)

    def to_json(self) -> dict:
        """The `recognizer` block of `activity_v2.json` with camelCase keys; `presumed_cap_ms` is a user setting
        and therefore not included."""
        keys = ("sit_threshold", "sit_slope", "hand_hold", "pocket_leave", "align_min", "floor_gyro", "floor_acc",
                "enter_windows", "pickup_align", "pickup_gyro", "pickup_acc", "prior_min_ms")
        camel = lambda k: k.split("_")[0] + "".join(w.capitalize() for w in k.split("_")[1:])  # noqa: E731
        return {camel(k): getattr(self, k) for k in keys}

    @staticmethod
    def from_json(block: dict, presumed_cap_ms: int = 2 * 3600 * 1000) -> "RecognizerConfig":
        snake = {"sitThreshold": "sit_threshold", "sitSlope": "sit_slope", "handHold": "hand_hold",
                 "pocketLeave": "pocket_leave", "alignMin": "align_min", "floorGyro": "floor_gyro", "floorAcc": "floor_acc",
                 "enterWindows": "enter_windows", "pickupAlign": "pickup_align", "pickupGyro": "pickup_gyro",
                 "pickupAcc": "pickup_acc", "priorMinMs": "prior_min_ms"}
        return RecognizerConfig(**{snake[k]: v for k, v in block.items()}, presumed_cap_ms=presumed_cap_ms)


@dataclass(frozen=True)
class Context:
    """What the app knows at a window's end; None = unknown. `screen` is OFF, ON or UNLOCKED; the `*_event` flags
    mean the screen was unlocked or media playback started during the window."""
    proximity_near: bool | None = None
    screen: str | None = None
    media_playing: bool | None = None
    unlocked_event: bool = False
    media_start_event: bool = False

    @property
    def interaction(self) -> bool:
        """True for a change the person causes (unlock, media start); a screen that merely stays on does not count."""
        return self.unlocked_event or self.media_start_event


@dataclass
class WindowDecision:
    """One window's result: placement POCKET/HAND/OFF_BODY, activity from `CLASSES` or PRESUMED_SITTING/OFF_BODY,
    posture SEDENTARY/STANDING/ACTIVE/UNKNOWN; times in epoch ms."""
    start: int
    end: int
    placement: str
    activity: str
    posture: str
    confidence: float
    off_body_since: int | None = None
    p_sit: float = float("nan")


def softmax_logreg(variant: dict, x: np.ndarray) -> np.ndarray:
    """softmax(coef · ((x − mean) / scale) + intercept), as computed by the app."""
    z = (x - np.asarray(variant["mean"])) / np.asarray(variant["scale"])
    logits = z @ np.asarray(variant["coef"]).T + np.asarray(variant["intercept"])
    logits = logits - logits.max(axis=-1, keepdims=True)
    e = np.exp(logits)
    return e / e.sum(axis=-1, keepdims=True)


def motion_probabilities(model: dict, features: np.ndarray, has_gyro: bool) -> np.ndarray:
    """P(WALKING, UPSTAIRS, DOWNSTAIRS, STILL) for one spec-v2 feature vector (full or acc_only)."""
    variant = "full" if has_gyro else "acc_only"
    names = f2.FEATURE_NAMES[variant]
    x = np.asarray([features[names.index(n)] for n in f2.MOTION_FEATURES[variant]])
    return softmax_logreg(model["variants"][variant], x[None, :])[0]


def sigmoid(v: float) -> float:
    return float(1.0 / (1.0 + np.exp(-v)))


class Recognizer:
    """Stateful, one instance per continuous sensing run (like the app's pipeline)."""

    def __init__(self, model: dict, config: RecognizerConfig = RecognizerConfig(), sit_threshold: float | None = None):
        self.model = model
        self.config = config
        self.threshold = config.sit_threshold if sit_threshold is None else sit_threshold
        self.priors = np.asarray(model["smootherPriors"], dtype=float)
        k = len(CLASSES)
        self.k = k
        self.reset()

    def reset(self) -> None:
        k = self.k
        self.belief = np.full(k, 1.0 / k)
        self.state: int | None = None
        self.pending: int | None = None
        self.pending_count = 0
        self.placement_pocket = True
        self.far_count = 0
        self.last_pocket_still = None
        self.run_posture = None
        self.run_start = 0
        self.stable_posture = None
        self.candidates: list[int] = []
        self.off_body_since: int | None = None
        self.presumed = False
        self.cap_from = 0

    def _smooth(self, p: np.ndarray) -> tuple[str, str, float]:
        """One step of `smoothing.smooth`; returns (activity, posture, confidence)."""
        cfg = self.config.smoother
        switch = (1 - cfg.stay) / (self.k - 1)
        total = self.belief.sum()
        predicted = cfg.stay * self.belief + switch * (total - self.belief)
        nxt = (p / self.priors) * predicted
        self.belief = nxt / nxt.sum()
        best = int(np.argmax(self.belief))
        if self.state is None:
            self.state = best
        elif best != self.state and self.belief[best] >= cfg.enter:
            self.pending_count = self.pending_count + 1 if self.pending == best else 1
            self.pending = best
            if self.pending_count >= cfg.hold:
                self.state, self.pending, self.pending_count = best, None, 0
        else:
            self.pending, self.pending_count = None, 0
        name = CLASSES[self.state]
        posture = "UNKNOWN" if self.belief[best] < cfg.unknown_below else POSTURE[name]
        return name, posture, float(self.belief[self.state])

    def update(self, start: int, features: np.ndarray, has_gyro: bool, ctx: Context) -> WindowDecision:
        """Decides one window (start in epoch ms): pocket hysteresis on far readings, off-body entry and pick-up,
        otherwise motion model plus P(sit) from `incl_long` (in the pocket) or the last pocket posture, then smoothing."""
        cfg = self.config
        end = start + WINDOW_MS
        variant = "full" if has_gyro else "acc_only"
        names = f2.FEATURE_NAMES[variant]
        incl = features[names.index("incl_long")]
        align = features[names.index("grav_align")]
        gyro = features[names.index("gyro_mag_mean")] if has_gyro else None
        std = features[names.index("acc_mag_std")]

        if ctx.proximity_near is True:
            self.placement_pocket, self.far_count = True, 0
        elif ctx.proximity_near is False:
            self.far_count += 1
            if self.far_count >= cfg.pocket_leave:
                self.placement_pocket = False

        at_floor = (gyro < cfg.floor_gyro) if has_gyro else (std < cfg.floor_acc)
        candidate = ctx.proximity_near is not True and align >= cfg.align_min and at_floor
        if self.off_body_since is not None:
            pickup = align < cfg.pickup_align or ((gyro > cfg.pickup_gyro) if has_gyro else (std > cfg.pickup_acc))
            if pickup:
                self.off_body_since = None
                self.candidates = []
                self.run_posture, self.run_start = None, start
            else:
                if ctx.interaction:
                    self.presumed, self.cap_from, self.stable_posture = True, end, "SEDENTARY"
                if self.presumed and end - self.cap_from > cfg.presumed_cap_ms:
                    self.presumed = False
                activity = "PRESUMED_SITTING" if self.presumed else "OFF_BODY"
                return WindowDecision(start, end, "OFF_BODY", activity, POSTURE[activity], 1.0, self.off_body_since)
        self.candidates = self.candidates + [start] if candidate else []
        if len(self.candidates) >= cfg.enter_windows:
            self.off_body_since = self.candidates[0]
            self.presumed = self.stable_posture == "SEDENTARY" or ctx.interaction
            self.cap_from = end if ctx.interaction else self.off_body_since
            activity = "PRESUMED_SITTING" if self.presumed else "OFF_BODY"
            return WindowDecision(start, end, "OFF_BODY", activity, POSTURE[activity], 1.0, self.off_body_since)

        pm = motion_probabilities(self.model, features, has_gyro)
        if self.placement_pocket:
            p_sit = sigmoid(cfg.sit_slope * (self.threshold - incl))
        else:
            p_sit = 1 - cfg.hand_hold if self.last_pocket_still == "STANDING" else cfg.hand_hold
        p = np.array([pm[0], pm[1], pm[2], pm[3] * p_sit, pm[3] * (1 - p_sit), 0.0])
        activity, posture, confidence = self._smooth(p)
        if self.placement_pocket and posture in ("SEDENTARY", "STANDING"):
            self.last_pocket_still = posture
        if posture != self.run_posture:
            self.run_posture, self.run_start = posture, start
        if posture != "UNKNOWN" and end - self.run_start >= cfg.prior_min_ms:
            self.stable_posture = posture
        placement = "POCKET" if self.placement_pocket else "HAND"
        return WindowDecision(start, end, placement, activity, posture, confidence, None, p_sit)


def smoother_priors(motion_priors: np.ndarray) -> list[float]:
    """Six-class smoother priors from the motion priors: STILL split evenly into sitting and standing, LYING a tiny
    prior so that the division stays defined."""
    w, u, d, s = (float(v) for v in motion_priors)
    p = np.array([w, u, d, s / 2, s / 2, 1e-3])
    return list(p / p.sum())
