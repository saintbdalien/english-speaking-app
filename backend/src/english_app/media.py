"""Small private pilot store in PostgreSQL. Replaced by a private bucket before scale."""

import hmac
import struct
from array import array
from datetime import UTC, datetime

from .inference import InferenceError, inspect_audio

MAX_BYTES = 1_920_044


def measure(blob: bytes) -> int:
    """Validate the canonical 44-byte WAV header and estimate active frames."""
    if len(blob) > MAX_BYTES:
        raise InferenceError("AUDIO_TOO_LARGE")
    expected = (
        struct.pack(
            "<4sI4s4sIHHIIHH4sI",
            b"RIFF",
            len(blob) - 8,
            b"WAVE",
            b"fmt ",
            16,
            1,
            1,
            16000,
            32000,
            2,
            16,
            b"data",
            len(blob) - 44,
        )
        if len(blob) >= 76
        else None
    )
    if blob[:44] != expected or len(blob) % 2:
        raise InferenceError("UNSUPPORTED_AUDIO")
    inspect_audio(blob)
    samples = array("h", blob[44:])
    import sys

    if sys.byteorder != "little":
        samples.byteswap()
    # 20 ms RMS threshold. Noise is possible; never report as confirmed speech.
    active = 0
    for start in range(0, len(samples), 320):
        window = samples[start : start + 320]
        if sum(x * x for x in window) > len(window) * 160**2:
            active += len(window)
    if not active:
        raise InferenceError("NO_SPEECH")
    return active // 16


def signature(user, kind, id, until):
    value = f"{kind}:{user['id']}:{id}:{until}".encode()
    return hmac.digest(user["media_key"], value, "sha256").hex()


def media_link(settings, user, kind, id):
    until = int(datetime.now(UTC).timestamp()) + 300
    mac = signature(user, kind, id, until)
    return (
        f"{settings.media_origin}/media/{kind}/{user['id']}/{id}/{until}/{mac}",
        datetime.fromtimestamp(until, UTC),
    )


def allowed(user, kind, id, until, mac):
    return int(datetime.now(UTC).timestamp()) < until and hmac.compare_digest(
        signature(user, kind, id, until).encode(), mac.encode()
    )
