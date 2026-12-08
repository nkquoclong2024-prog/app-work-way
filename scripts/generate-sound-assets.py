#!/usr/bin/env python3
"""Deterministic synthesizer for Wordway royalty-free bundled WAV sound assets.

Generates 9 warm marimba/kalimba/bell cues using pure Python 3 stdlib only and
writes byte-for-byte identical 16-bit mono PCM WAV files to both Android
(`mobile/androidApp/src/main/res/raw/`) and iOS
(`mobile/iosApp/WordwayApp/Resources/Sounds/`).

Usage:
    python3 scripts/generate-sound-assets.py          # write all 9 assets to Android + iOS
    python3 scripts/generate-sound-assets.py --check  # fail closed if missing or drifted
"""

from __future__ import annotations

import argparse
import io
import math
import struct
import sys
import wave
from dataclasses import dataclass
from pathlib import Path

DEFAULT_ROOT = Path(__file__).resolve().parent.parent
ANDROID_RAW_REL = Path("mobile/androidApp/src/main/res/raw")
IOS_SOUNDS_REL = Path("mobile/iosApp/WordwayApp/Resources/Sounds")

SFX_SAMPLE_RATE = 22050
BGM_SAMPLE_RATE = 16000
INT16_SCALE = 32767
MAX_PCM_ABS = 32766
MAX_TOTAL_BYTES_PER_PLATFORM = 460 * 1024
TWO_PI = 2.0 * math.pi


@dataclass(frozen=True)
class Timbre:
    partials: tuple[tuple[float, float, float], ...]
    attack_sec: float
    decay_tau: float
    pitch_bend_ratio: float = 0.0
    bend_tau: float = 0.005


@dataclass(frozen=True)
class NoteEvent:
    midi: int
    start_sec: float
    duration_sec: float
    amplitude: float
    timbre: Timbre


@dataclass(frozen=True)
class CueSpec:
    filename: str
    sample_rate: int
    duration_sec: float
    target_peak: float
    fade_in_sec: float
    fade_out_sec: float
    notes: tuple[NoteEvent, ...]


KALIMBA_TICK = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.24, 2.4), (2.756, 0.14, 4.5)),
    attack_sec=0.002,
    decay_tau=0.018,
    pitch_bend_ratio=0.025,
    bend_tau=0.004,
)
MARIMBA = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.20, 2.2), (3.0, 0.08, 3.6), (4.0, 0.05, 5.2)),
    attack_sec=0.004,
    decay_tau=0.14,
    pitch_bend_ratio=0.010,
    bend_tau=0.005,
)
MARIMBA_WARM = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.16, 2.0), (3.0, 0.06, 3.4)),
    attack_sec=0.008,
    decay_tau=0.38,
    pitch_bend_ratio=0.005,
    bend_tau=0.006,
)
BELL_CHIME = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.30, 1.5), (3.0, 0.16, 2.5), (4.0, 0.07, 3.8)),
    attack_sec=0.003,
    decay_tau=0.22,
    pitch_bend_ratio=0.004,
    bend_tau=0.004,
)
WOODBLOCK_SOFT = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.22, 2.8), (3.0, 0.06, 4.5)),
    attack_sec=0.004,
    decay_tau=0.058,
    pitch_bend_ratio=0.015,
    bend_tau=0.005,
)
BGM_PLUCK = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.14, 2.6), (3.0, 0.04, 4.5)),
    attack_sec=0.006,
    decay_tau=0.19,
    pitch_bend_ratio=0.006,
    bend_tau=0.005,
)
BGM_BASS = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.18, 2.2)),
    attack_sec=0.010,
    decay_tau=0.34,
)

# MIDI pitch constants (equal temperament, A4 = 440 Hz).
C3, D3, E3, F3, G3 = 48, 50, 52, 53, 55
C4, D4, E4, F4, G4, A4, B4 = 60, 62, 64, 65, 67, 69, 71
C5, D5, E5, FS5, G5, GS5, A5, B5 = 72, 74, 76, 78, 79, 80, 81, 83
C6, E6, FS6, G6 = 84, 88, 90, 91


def midi_to_hz(midi: int) -> float:
    return 440.0 * (2.0 ** ((midi - 69) / 12.0))


def _bgm_notes() -> tuple[NoteEvent, ...]:
    events: list[NoteEvent] = []
    bars: tuple[tuple[int, int, tuple[tuple[int, float, float, float], ...]], ...] = (
        # Bar 0: C major
        (
            C3,
            G3,
            (
                (C4, 0.000, 0.34, 0.72),
                (E4, 0.375, 0.34, 0.76),
                (G4, 0.5625, 0.28, 0.62),
                (C5, 0.750, 0.42, 0.84),
                (G4, 1.125, 0.32, 0.70),
                (E4, 1.3125, 0.26, 0.58),
            ),
        ),
        # Bar 1: F major
        (
            F3,
            C3,
            (
                (F4, 0.000, 0.34, 0.74),
                (A4, 0.375, 0.34, 0.78),
                (C5, 0.5625, 0.28, 0.64),
                (A4, 0.750, 0.42, 0.82),
                (F4, 1.125, 0.32, 0.68),
                (A4, 1.3125, 0.26, 0.58),
            ),
        ),
        # Bar 2: G major
        (
            G3,
            D3,
            (
                (G4, 0.000, 0.34, 0.74),
                (B4, 0.375, 0.34, 0.78),
                (D5, 0.5625, 0.28, 0.66),
                (B4, 0.750, 0.42, 0.82),
                (G4, 1.125, 0.32, 0.68),
                (D4, 1.3125, 0.26, 0.56),
            ),
        ),
        # Bar 3: C major resolving smoothly to Bar 0
        (
            C3,
            G3,
            (
                (E4, 0.000, 0.34, 0.74),
                (G4, 0.375, 0.34, 0.78),
                (C5, 0.5625, 0.28, 0.70),
                (G4, 0.750, 0.38, 0.74),
                (E4, 1.050, 0.36, 0.60),
            ),
        ),
    )

    for bar_idx, (bass_root, bass_fifth, plucks) in enumerate(bars):
        bar_start = bar_idx * 1.5
        events.append(NoteEvent(bass_root, bar_start, 0.68, 0.54, BGM_BASS))
        second_bass_dur = 0.52 if bar_idx == 3 else 0.68
        events.append(NoteEvent(bass_fifth, bar_start + 0.75, second_bass_dur, 0.42, BGM_BASS))
        for midi, offset_sec, dur_sec, amp in plucks:
            events.append(NoteEvent(midi, bar_start + offset_sec, dur_sec, amp, BGM_PLUCK))
    return tuple(events)


CUE_SPECS: tuple[CueSpec, ...] = (
    CueSpec(
        filename="ww_tap.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=0.06,
        target_peak=0.60,
        fade_in_sec=0.002,
        fade_out_sec=0.006,
        notes=(NoteEvent(G5, 0.0, 0.058, 1.0, KALIMBA_TICK),),
    ),
    CueSpec(
        filename="ww_correct_1.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=0.26,
        target_peak=0.78,
        fade_in_sec=0.003,
        fade_out_sec=0.010,
        notes=(
            NoteEvent(C5, 0.000, 0.150, 0.85, MARIMBA),
            NoteEvent(E5, 0.085, 0.172, 1.00, MARIMBA),
        ),
    ),
    CueSpec(
        filename="ww_correct_2.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=0.28,
        target_peak=0.80,
        fade_in_sec=0.003,
        fade_out_sec=0.010,
        notes=(
            NoteEvent(D5, 0.000, 0.150, 0.85, MARIMBA),
            NoteEvent(FS5, 0.085, 0.192, 1.00, MARIMBA),
            NoteEvent(FS6, 0.095, 0.160, 0.14, BELL_CHIME),
        ),
    ),
    CueSpec(
        filename="ww_correct_3.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=0.34,
        target_peak=0.82,
        fade_in_sec=0.003,
        fade_out_sec=0.012,
        notes=(
            NoteEvent(E5, 0.000, 0.160, 0.82, MARIMBA),
            NoteEvent(GS5, 0.075, 0.180, 0.90, MARIMBA),
            NoteEvent(B5, 0.150, 0.188, 1.00, BELL_CHIME),
            NoteEvent(E6, 0.175, 0.162, 0.34, BELL_CHIME),
        ),
    ),
    CueSpec(
        filename="ww_wrong_soft.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=0.22,
        target_peak=0.64,
        fade_in_sec=0.003,
        fade_out_sec=0.010,
        notes=(
            NoteEvent(G3, 0.000, 0.105, 0.95, WOODBLOCK_SOFT),
            NoteEvent(E3, 0.095, 0.122, 0.85, WOODBLOCK_SOFT),
        ),
    ),
    CueSpec(
        filename="ww_card_saved.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=0.30,
        target_peak=0.78,
        fade_in_sec=0.003,
        fade_out_sec=0.012,
        notes=(
            NoteEvent(G5, 0.000, 0.140, 0.84, MARIMBA),
            NoteEvent(C6, 0.080, 0.215, 1.00, BELL_CHIME),
            NoteEvent(G6, 0.110, 0.180, 0.22, BELL_CHIME),
        ),
    ),
    CueSpec(
        filename="ww_onboarding_welcome.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=1.05,
        target_peak=0.80,
        fade_in_sec=0.004,
        fade_out_sec=0.025,
        notes=(
            NoteEvent(C4, 0.000, 0.550, 0.36, MARIMBA_WARM),
            NoteEvent(C5, 0.000, 0.280, 0.78, MARIMBA),
            NoteEvent(E5, 0.160, 0.280, 0.82, MARIMBA),
            NoteEvent(G5, 0.320, 0.300, 0.88, MARIMBA),
            NoteEvent(C6, 0.480, 0.555, 1.00, BELL_CHIME),
            NoteEvent(C4, 0.480, 0.555, 0.34, MARIMBA_WARM),
            NoteEvent(G4, 0.480, 0.555, 0.36, MARIMBA_WARM),
            NoteEvent(E5, 0.480, 0.555, 0.44, MARIMBA_WARM),
            NoteEvent(G5, 0.520, 0.510, 0.32, BELL_CHIME),
            NoteEvent(E6, 0.560, 0.470, 0.18, BELL_CHIME),
        ),
    ),
    CueSpec(
        filename="ww_lesson_fanfare.wav",
        sample_rate=SFX_SAMPLE_RATE,
        duration_sec=2.00,
        target_peak=0.82,
        fade_in_sec=0.004,
        fade_out_sec=0.040,
        notes=(
            NoteEvent(C4, 0.000, 0.420, 0.35, MARIMBA_WARM),
            NoteEvent(C5, 0.000, 0.220, 0.78, MARIMBA),
            NoteEvent(E5, 0.140, 0.220, 0.82, MARIMBA),
            NoteEvent(G5, 0.280, 0.240, 0.86, MARIMBA),
            NoteEvent(G3, 0.420, 0.440, 0.32, MARIMBA_WARM),
            NoteEvent(C6, 0.420, 0.340, 0.95, BELL_CHIME),
            NoteEvent(G5, 0.700, 0.200, 0.80, MARIMBA),
            NoteEvent(C6, 0.880, 1.080, 1.00, BELL_CHIME),
            NoteEvent(C4, 0.880, 1.080, 0.42, MARIMBA_WARM),
            NoteEvent(E4, 0.880, 1.080, 0.36, MARIMBA_WARM),
            NoteEvent(G4, 0.880, 1.080, 0.40, MARIMBA_WARM),
            NoteEvent(E5, 0.880, 1.080, 0.52, MARIMBA_WARM),
            NoteEvent(G5, 0.880, 1.080, 0.44, MARIMBA_WARM),
            NoteEvent(E6, 0.960, 0.720, 0.24, BELL_CHIME),
            NoteEvent(G6, 1.060, 0.660, 0.18, BELL_CHIME),
        ),
    ),
    CueSpec(
        filename="ww_upbeat_bgm_loop.wav",
        sample_rate=BGM_SAMPLE_RATE,
        duration_sec=6.00,
        target_peak=0.52,
        fade_in_sec=0.024,
        fade_out_sec=0.060,
        notes=_bgm_notes(),
    ),
)


def _render_note(buffer: list[float], sample_rate: int, note: NoteEvent) -> None:
    total_samples = len(buffer)
    start_idx = max(0, round(note.start_sec * sample_rate))
    note_samples = round(note.duration_sec * sample_rate)
    end_idx = min(total_samples, start_idx + note_samples)
    if start_idx >= end_idx:
        return

    freq_hz = midi_to_hz(note.midi)
    timbre = note.timbre
    release_sec = min(0.035, note.duration_sec * 0.25)
    inv_rate = 1.0 / sample_rate

    for sample_idx in range(start_idx, end_idx):
        local_sec = (sample_idx - start_idx) * inv_rate
        if local_sec < timbre.attack_sec:
            attack_env = 0.5 * (1.0 - math.cos(math.pi * local_sec / timbre.attack_sec))
        else:
            attack_env = 1.0

        remaining_sec = note.duration_sec - local_sec
        if remaining_sec < release_sec and release_sec > 0.0:
            release_env = 0.5 * (1.0 - math.cos(math.pi * max(0.0, remaining_sec) / release_sec))
        else:
            release_env = 1.0

        if timbre.pitch_bend_ratio > 0.0:
            bend_integral = (
                timbre.pitch_bend_ratio
                * timbre.bend_tau
                * (1.0 - math.exp(-local_sec / timbre.bend_tau))
            )
        else:
            bend_integral = 0.0
        base_phase = TWO_PI * freq_hz * (local_sec + bend_integral)

        sample_val = 0.0
        for ratio, gain, decay_mult in timbre.partials:
            partial_env = math.exp(-local_sec * decay_mult / timbre.decay_tau)
            sample_val += gain * partial_env * math.sin(base_phase * ratio)

        buffer[sample_idx] += note.amplitude * attack_env * release_env * sample_val


def synthesize_cue(spec: CueSpec) -> bytes:
    total_samples = round(spec.duration_sec * spec.sample_rate)
    buffer = [0.0] * total_samples
    for note in spec.notes:
        _render_note(buffer, spec.sample_rate, note)

    dc_mean = sum(buffer) / total_samples
    for sample_idx in range(total_samples):
        buffer[sample_idx] -= dc_mean

    fade_in_samples = min(total_samples, round(spec.fade_in_sec * spec.sample_rate))
    for sample_idx in range(fade_in_samples):
        window = 0.5 * (1.0 - math.cos(math.pi * sample_idx / fade_in_samples))
        buffer[sample_idx] *= window

    fade_out_samples = min(total_samples, round(spec.fade_out_sec * spec.sample_rate))
    for offset in range(fade_out_samples):
        window = 0.5 * (1.0 - math.cos(math.pi * offset / fade_out_samples))
        buffer[total_samples - 1 - offset] *= window

    peak = max(abs(value) for value in buffer)
    if peak <= 0.0:
        raise ValueError(f"Synthesized cue {spec.filename} produced silent buffer")

    scale = spec.target_peak / peak
    pcm_samples = [
        max(-MAX_PCM_ABS, min(MAX_PCM_ABS, round(value * scale * INT16_SCALE))) for value in buffer
    ]
    return _encode_wav_bytes(pcm_samples, spec.sample_rate)


def _encode_wav_bytes(pcm_samples: list[int], sample_rate: int) -> bytes:
    raw_pcm = struct.pack(f"<{len(pcm_samples)}h", *pcm_samples)
    stream = io.BytesIO()
    with wave.open(stream, "wb") as wav_file:
        wav_file.setnchannels(1)
        wav_file.setsampwidth(2)
        wav_file.setframerate(sample_rate)
        wav_file.writeframes(raw_pcm)
    return stream.getvalue()


def render_all_cues() -> dict[str, bytes]:
    rendered = {spec.filename: synthesize_cue(spec) for spec in CUE_SPECS}
    total_bytes = sum(len(payload) for payload in rendered.values())
    if total_bytes >= MAX_TOTAL_BYTES_PER_PLATFORM:
        raise ValueError(
            f"Generated sound assets total {total_bytes} bytes, "
            f"exceeding {MAX_TOTAL_BYTES_PER_PLATFORM} byte ceiling"
        )
    return rendered


def check_assets(repo_root: Path) -> list[str]:
    rendered = render_all_cues()
    target_dirs = (repo_root / ANDROID_RAW_REL, repo_root / IOS_SOUNDS_REL)
    errors: list[str] = []
    for target_dir in target_dirs:
        for filename, expected_bytes in rendered.items():
            asset_path = target_dir / filename
            if not asset_path.is_file():
                errors.append(f"Missing sound asset: {asset_path.relative_to(repo_root)}")
                continue
            actual_bytes = asset_path.read_bytes()
            if actual_bytes != expected_bytes:
                errors.append(
                    f"Drifted sound asset: {asset_path.relative_to(repo_root)} "
                    f"(actual {len(actual_bytes)} B != expected {len(expected_bytes)} B)"
                )
    return errors


def write_assets(repo_root: Path) -> dict[str, int]:
    rendered = render_all_cues()
    target_dirs = (repo_root / ANDROID_RAW_REL, repo_root / IOS_SOUNDS_REL)
    for target_dir in target_dirs:
        target_dir.mkdir(parents=True, exist_ok=True)
        for filename, payload in rendered.items():
            (target_dir / filename).write_bytes(payload)
    return {filename: len(payload) for filename, payload in rendered.items()}


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Synthesize or verify Wordway bundled WAV sound assets."
    )
    parser.add_argument(
        "--check",
        action="store_true",
        help="Verify existing Android & iOS WAV assets match freshly synthesized bytes.",
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=DEFAULT_ROOT,
        help="Repository root directory containing mobile/androidApp and mobile/iosApp.",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    repo_root: Path = args.root.resolve()

    if args.check:
        errors = check_assets(repo_root)
        if errors:
            print("Sound asset verification failed:", file=sys.stderr)
            for error in errors:
                print(f"  - {error}", file=sys.stderr)
            return 1
        print(
            f"Sound assets verified: {len(CUE_SPECS)} identical WAV files across Android and iOS."
        )
        return 0

    sizes = write_assets(repo_root)
    total_bytes = sum(sizes.values())
    for filename, byte_size in sizes.items():
        print(f"  {filename}: {byte_size:,} B")
    print(
        f"Generated {len(sizes)} WAV files for Android and iOS "
        f"({total_bytes:,} B / {total_bytes / 1024:.1f} KiB per platform)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
