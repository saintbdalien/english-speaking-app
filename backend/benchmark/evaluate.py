"""Offline T003 measurements. Only aggregates leave this process."""

import hashlib
import io
import json
import math
import re
import time
from pathlib import Path


def words(text):
    return re.findall(r"[a-z0-9]+(?:'[a-z0-9]+)*", text.lower().replace("’", "'"))


def distance(reference, prediction):
    row = list(range(len(prediction) + 1))
    for count, token in enumerate(reference, 1):
        previous, row = row, [count]
        for j, candidate in enumerate(prediction, 1):
            row.append(
                min(
                    row[-1] + 1, previous[j] + 1, previous[j - 1] + (token != candidate)
                )
            )
    return row[-1]


def percentile(values, rank):
    if not values:
        raise ValueError("No observations")
    return sorted(values)[math.ceil(len(values) * rank / 100) - 1]


def timing(seconds):
    return {
        "attempts": len(seconds),
        "seconds": round(sum(seconds), 4),
        "p50_ms": round(percentile(seconds, 50) * 1000, 2),
        "p95_ms": round(percentile(seconds, 95) * 1000, 2),
        "requests_per_second": round(len(seconds) / sum(seconds), 3),
    }


def samples(root):
    import soundfile as sf

    ids = Path(__file__).with_name("test-clean.ids").read_text().split()
    if len(set(ids)) != 80 or len(ids) != 80:
        raise ValueError("Expected 80 distinct samples")
    digest = hashlib.sha256()
    cases = []
    for key in ids:
        chapter = key.rsplit("-", 1)[0] + ".trans.txt"
        references = dict(
            line.split(" ", 1) for line in (root / chapter).read_text().splitlines()
        )
        reference = references[key]
        audio = (root / f"{key}.flac").read_bytes()
        digest.update(
            key.encode()
            + b"\0"
            + reference.encode()
            + b"\0"
            + hashlib.sha256(audio).digest()
        )
        pcm, rate = sf.read(io.BytesIO(audio), dtype="int16")
        if rate != 16000 or pcm.ndim != 1 or len(pcm) == 0:
            raise ValueError("Expected nonempty mono 16 kHz")
        wav = io.BytesIO()
        sf.write(wav, pcm, rate, format="WAV", subtype="PCM_16")
        cases.append((wav.getvalue(), words(reference), len(pcm) / rate))
    return cases, digest.hexdigest()


def recognize(stt, cases):
    stt.transcribe(cases[0][0])
    times = []
    errors = 0
    references = 0
    duration = 0
    for audio, reference, length in cases:
        started = time.perf_counter()
        text = stt.transcribe(audio)
        times.append(time.perf_counter() - started)
        errors += distance(reference, words(text))
        references += len(reference)
        duration += length
    return {
        **timing(times),
        "audio_seconds": round(duration, 5),
        "reference_words": references,
        "word_edits": errors,
        "wer": round(errors / references, 5),
        "audio_seconds_per_second": round(duration / sum(times), 3),
    }


def benchmark_stt(root):
    from english_app.local import Whisper

    cases, checksum = samples(root / "samples")
    output = {"dataset_sha256": checksum}
    for size in ("tiny.en", "base.en"):
        model = root / f"whisper-{size}.bin"
        output[size] = {
            "sha256": hashlib.sha256(model.read_bytes()).hexdigest(),
            **recognize(Whisper(model), cases),
        }
    return output


# Original minimal pairs. The correct side is also an independent TTS fixture.
PAIRS = [
    ("She walk to school every day.", "She walks to school every day."),
    ("I has two cats.", "I have two cats."),
    ("They is at home.", "They are at home."),
    ("He did not took the bus.", "He did not take the bus."),
    ("I saw a elephant.", "I saw an elephant."),
    ("We bought three book.", "We bought three books."),
    ("I can swims well.", "I can swim well."),
    ("She is read a book now.", "She is reading a book now."),
    ("My coat is more warmer than yours.", "My coat is warmer than yours."),
    ("He does not likes tea.", "He does not like tea."),
]


def benchmark_tts(root):
    import wave

    from english_app.local import Espeak, Whisper

    tts = Espeak()
    tts.synthesize("Good morning.")
    observations = []
    times = []
    for _, sentence in PAIRS:
        started = time.perf_counter()
        audio = tts.synthesize(sentence)
        times.append(time.perf_counter() - started)
        with wave.open(io.BytesIO(audio), "rb") as wav:
            if wav.getnchannels() != 1 or wav.getsampwidth() != 2:
                raise ValueError("Expected mono PCM16")
            frames = wav.readframes(wav.getnframes())
            if not any(frames) or len(frames) != wav.getnframes() * 2:
                raise ValueError("Empty or incomplete audio")
            observations.append((frames, wav.getframerate(), words(sentence)))

    # Round-trip proxy. Exclude resampling and ASR from TTS latency.
    import numpy as np
    import soundfile as sf

    stt = Whisper(root / "whisper-base.en.bin")
    errors = 0
    references = 0
    duration = 0
    for frames, rate, reference in observations:
        pcm = np.frombuffer(frames, dtype="<i2")
        length = len(pcm) / rate
        duration += length
        resampled = np.interp(
            np.arange(round(length * 16000)) * rate / 16000, np.arange(len(pcm)), pcm
        )
        wav = io.BytesIO()
        sf.write(wav, resampled.astype("int16"), 16000, format="WAV", subtype="PCM_16")
        errors += distance(reference, words(stt.transcribe(wav.getvalue())))
        references += len(reference)
    return {
        **timing(times),
        "audio_seconds": round(duration, 4),
        "audio_seconds_per_second": round(duration / sum(times), 3),
        "reference_words": references,
        "roundtrip_edits": errors,
        "roundtrip_wer": round(errors / references, 5),
    }


def benchmark_llm(root):
    from english_app.inference import InferenceError, parse_reply
    from english_app.local import Qwen

    model = root / "qwen2.5-0.5b-instruct-q4_0.gguf"
    llm = Qwen(model)
    llm.respond("I like tea.")
    times = []
    accepted = repairs = clean_accepted = false_alarms = 0
    for wrong, correct in PAIRS:
        for text in (wrong, correct):
            started = time.perf_counter()
            raw = llm.respond(text)
            times.append(time.perf_counter() - started)
            try:
                reply = parse_reply(raw, text)
            except InferenceError:
                continue
            accepted += 1
            if text == correct:
                clean_accepted += 1
                false_alarms += bool(reply.corrections)
            elif len(reply.corrections) == 1:
                fix = reply.corrections[0]
                repaired = text.replace(fix.original, fix.corrected, 1)
                repairs += words(repaired) == words(correct)
    return {
        **timing(times),
        "sha256": hashlib.sha256(model.read_bytes()).hexdigest(),
        "valid_replies": accepted,
        "error_cases": len(PAIRS),
        "exact_repairs": repairs,
        "clean_cases": len(PAIRS),
        "clean_accepted": clean_accepted,
        "false_alarms": false_alarms,
    }


def stage_cost(hourly_usd, billed_fraction, turns_per_minute, seconds_per_turn):
    """What-if rates. Duration must come from an explicit scenario."""
    if (
        not 0 < billed_fraction <= 1
        or min(hourly_usd, turns_per_minute, seconds_per_turn) <= 0
    ):
        raise ValueError("Invalid pricing scenario")
    return hourly_usd * turns_per_minute * seconds_per_turn / (3600 * billed_fraction)


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description=__doc__)
    stages = {"stt": benchmark_stt, "llm": benchmark_llm, "tts": benchmark_tts}
    parser.add_argument("stage", choices=stages)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    print(json.dumps(stages[args.stage](args.directory), indent=2))
