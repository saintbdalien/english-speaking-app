from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

import pytest

from english_app.schedule import Scheduler, normalized_pair


@pytest.mark.parametrize(
    ("stage", "grade", "step", "delay"),
    [
        (3, "again", 0, timedelta(minutes=10)),
        (1, "hard", 1, timedelta(days=1)),
        (0, "good", 1, timedelta(days=1)),
        (1, "good", 2, timedelta(days=3)),
        (2, "good", 3, timedelta(days=7)),
        (0, "easy", 2, timedelta(days=3)),
        (4, "easy", 5, timedelta(days=30)),
        (5, "good", 5, timedelta(days=30)),
    ],
)
def test_server_time(stage, grade, step, delay):
    instant = datetime(2026, 3, 7, 17, tzinfo=UTC)
    for name in ("America/New_York", "Asia/Kathmandu", "Australia/Lord_Howe"):
        due = Scheduler().schedule(stage, grade, instant.astimezone(ZoneInfo(name)))
        assert due == (step, instant + delay)
        assert due[1].tzinfo is UTC


def test_scheduler_configuration():
    with pytest.raises(ValueError):
        Scheduler().schedule(1, "good", datetime(2026, 6, 1))
    with pytest.raises(ValueError):
        Scheduler(days=(3, 2))
    policy = Scheduler(days=(2, 4), version=2)
    instant = datetime(2026, 6, 1, tzinfo=UTC)
    assert policy.schedule(0, "good", instant) == (1, instant + timedelta(days=2))


def test_normalized_pair():
    assert normalized_pair("  I  ＧO ", "i went") == normalized_pair("i Go", "I WENT")
    assert normalized_pair("i Go", "I went") != normalized_pair("i Go", "I go there")
    assert normalized_pair("a|b", "c") != normalized_pair("a", "b|c")
