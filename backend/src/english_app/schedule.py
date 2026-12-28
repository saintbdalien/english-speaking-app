"""Pure interval policy. Only elapsed time, not learner wall-clock time, changes due dates."""

import unicodedata
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Literal

Grade = Literal["again", "hard", "good", "easy"]


def normalized_pair(original: str, corrected: str) -> tuple[str, str]:
    def fold(text: str) -> str:
        return " ".join(unicodedata.normalize("NFKC", text).casefold().split())

    return fold(original), fold(corrected)


@dataclass(frozen=True)
class Scheduler:
    version: int = 1
    days: tuple[int, ...] = (1, 3, 7, 14, 30)
    relearn_minutes: int = 10
    hard_days: int = 1

    def __post_init__(self):
        if (
            not self.days
            or self.days[0] < 1
            or tuple(sorted(set(self.days))) != self.days
            or min(self.relearn_minutes, self.hard_days, self.version) < 1
        ):
            raise ValueError("Invalid intervals or scheduler version")

    def schedule(self, stage: int, grade: Grade, now: datetime) -> tuple[int, datetime]:
        if now.utcoffset() is None or stage < 0:
            raise ValueError("Expected aware server time and non-negative stage")
        reviewed = now.astimezone(UTC)
        if grade == "again":
            return 0, reviewed + timedelta(minutes=self.relearn_minutes)
        if grade == "hard":
            return stage, reviewed + timedelta(days=self.hard_days)
        if grade not in ("good", "easy"):
            raise ValueError("Unknown grade")
        step = min(stage + (2 if grade == "easy" else 1), len(self.days))
        return step, reviewed + timedelta(days=self.days[step - 1])
