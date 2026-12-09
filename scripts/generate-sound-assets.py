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
BGM_SAMPLE_RATE = 11025
BGM_BPM = 140
BGM_BEATS_PER_BAR = 4
BGM_BAR_COUNT = 8
BGM_DURATION_SEC = (BGM_BAR_COUNT * BGM_BEATS_PER_BAR * 60.0) / BGM_BPM
INT16_SCALE = 32767
MAX_PCM_ABS = 32766
MAX_TOTAL_BYTES_PER_PLATFORM = 500 * 1024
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
class PadLayer:
    midi: int
    amplitude: float
    lfo_cycles_per_loop: int
    lfo_depth: float
    lfo_phase_rad: float = 0.0


@dataclass(frozen=True)
class CueSpec:
    filename: str
    sample_rate: int
    duration_sec: float
    target_peak: float
    fade_in_sec: float
    fade_out_sec: float
    notes: tuple[NoteEvent, ...]
    loop_seamless: bool = False
    pad_layers: tuple[PadLayer, ...] = ()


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
    partials=((1.0, 1.0, 1.0), (2.0, 0.16, 2.4), (3.0, 0.05, 4.2), (4.0, 0.02, 5.8)),
    attack_sec=0.007,
    decay_tau=0.26,
    pitch_bend_ratio=0.005,
    bend_tau=0.006,
)
BGM_KALIMBA = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.20, 2.2), (2.756, 0.06, 4.4)),
    attack_sec=0.004,
    decay_tau=0.22,
    pitch_bend_ratio=0.008,
    bend_tau=0.005,
)
BGM_CHORD = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.10, 2.8)),
    attack_sec=0.016,
    decay_tau=0.38,
)
BGM_PAD = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.12, 1.8)),
    attack_sec=0.140,
    decay_tau=1.50,
)
BGM_BASS = Timbre(
    partials=((1.0, 1.0, 1.0), (2.0, 0.22, 2.0), (3.0, 0.04, 3.8)),
    attack_sec=0.014,
    decay_tau=0.44,
)

# MIDI pitch constants (equal temperament, A4 = 440 Hz).
C3, D3, E3, F3, G3, A3, B3 = 48, 50, 52, 53, 55, 57, 59
C4, D4, E4, F4, G4, A4, B4 = 60, 62, 64, 65, 67, 69, 71
C5, D5, E5, F5, FS5, G5, GS5, A5, B5 = 72, 74, 76, 77, 78, 79, 80, 81, 83
C6, E6, FS6, G6 = 84, 88, 90, 91


def midi_to_hz(midi: int) -> float:
    return 440.0 * (2.0 ** ((midi - 69) / 12.0))


def _bgm_pad_layers() -> tuple[PadLayer, ...]:
    return (
        PadLayer(
            midi=G3, amplitude=0.075, lfo_cycles_per_loop=2, lfo_depth=0.25, lfo_phase_rad=0.0
        ),
        PadLayer(
            midi=C4,
            amplitude=0.065,
            lfo_cycles_per_loop=4,
            lfo_depth=0.30,
            lfo_phase_rad=math.pi * 0.5,
        ),
        PadLayer(
            midi=G4,
            amplitude=0.065,
            lfo_cycles_per_loop=2,
            lfo_depth=0.25,
            lfo_phase_rad=math.pi,
        ),
    )


def _bgm_notes() -> tuple[NoteEvent, ...]:
    beat_sec = 60.0 / BGM_BPM
    bar_sec = BGM_BEATS_PER_BAR * beat_sec
    events: list[NoteEvent] = []

    # 8-bar symmetrical A-A'-B-A'' progression in C major:
    # I (C) - V (G) - vi (Am) - IV (F) | I (C) - V (G) - IV (F) - V (G) turnaround
    # Tuple fields per bar:
    #   bass_hits: (midi, beat_offset, dur_beats, amp)
    #   pad_voicing: (midi, ...)
    #   chord_plucks: (midi, ...)
    #   melody: (midi, beat_offset, dur_beats, amp, timbre)
    bars: tuple[
        tuple[
            tuple[tuple[int, float, float, float], ...],
            tuple[int, ...],
            tuple[int, ...],
            tuple[tuple[int, float, float, float, Timbre], ...],
        ],
        ...,
    ] = (
        # Bar 0 (Phrase A): I - C major
        (
            ((C3, 0.0, 1.85, 0.56), (G3, 2.0, 1.75, 0.44)),
            (C4, E4, G4),
            (E4, G4),
            (
                (E5, 0.0, 1.15, 0.80, BGM_PLUCK),
                (G5, 1.0, 0.95, 0.72, BGM_KALIMBA),
                (E5, 1.5, 0.85, 0.68, BGM_PLUCK),
                (C5, 2.0, 1.05, 0.78, BGM_PLUCK),
                (D5, 2.5, 0.85, 0.70, BGM_PLUCK),
                (E5, 3.0, 1.15, 0.78, BGM_PLUCK),
            ),
        ),
        # Bar 1 (Phrase A): V - G major
        (
            ((G3, 0.0, 1.85, 0.54), (D3, 2.0, 1.75, 0.44)),
            (B3, D4, G4),
            (D4, G4),
            (
                (D5, 0.0, 1.15, 0.80, BGM_PLUCK),
                (B4, 1.0, 0.95, 0.74, BGM_PLUCK),
                (G4, 1.5, 0.85, 0.68, BGM_PLUCK),
                (A4, 2.0, 1.05, 0.74, BGM_PLUCK),
                (B4, 2.5, 0.90, 0.76, BGM_KALIMBA),
                (D5, 3.0, 1.15, 0.78, BGM_PLUCK),
            ),
        ),
        # Bar 2 (Phrase A'): vi - A minor
        (
            ((A3, 0.0, 1.85, 0.54), (E3, 2.0, 1.75, 0.44)),
            (C4, E4, A4),
            (E4, A4),
            (
                (C5, 0.0, 1.15, 0.80, BGM_PLUCK),
                (E5, 1.0, 0.95, 0.74, BGM_KALIMBA),
                (D5, 1.5, 0.85, 0.70, BGM_PLUCK),
                (C5, 2.0, 1.05, 0.78, BGM_PLUCK),
                (A4, 2.5, 0.85, 0.70, BGM_PLUCK),
                (C5, 3.0, 1.15, 0.76, BGM_PLUCK),
            ),
        ),
        # Bar 3 (Phrase A'): IV - F major
        (
            ((F3, 0.0, 1.85, 0.56), (C3, 2.0, 1.75, 0.46)),
            (C4, F4, A4),
            (F4, A4),
            (
                (A4, 0.0, 1.05, 0.76, BGM_PLUCK),
                (C5, 1.0, 0.95, 0.78, BGM_PLUCK),
                (F5, 1.5, 0.95, 0.72, BGM_KALIMBA),
                (E5, 2.0, 1.05, 0.80, BGM_PLUCK),
                (C5, 2.5, 0.85, 0.72, BGM_PLUCK),
                (D5, 3.0, 1.15, 0.76, BGM_PLUCK),
            ),
        ),
        # Bar 4 (Phrase B): I - C major bright lift
        (
            ((C3, 0.0, 1.85, 0.56), (G3, 2.0, 1.75, 0.44)),
            (C4, E4, G4),
            (E4, G4),
            (
                (G5, 0.0, 1.05, 0.76, BGM_KALIMBA),
                (E5, 0.5, 0.85, 0.70, BGM_PLUCK),
                (C5, 1.0, 0.95, 0.76, BGM_PLUCK),
                (D5, 1.5, 0.85, 0.72, BGM_PLUCK),
                (E5, 2.0, 1.05, 0.80, BGM_PLUCK),
                (G5, 2.5, 0.95, 0.74, BGM_KALIMBA),
                (E5, 3.0, 1.15, 0.78, BGM_PLUCK),
            ),
        ),
        # Bar 5 (Phrase B): V - G major floating answer
        (
            ((G3, 0.0, 1.85, 0.54), (D3, 2.0, 1.75, 0.44)),
            (B3, D4, G4),
            (D4, G4),
            (
                (D5, 0.0, 1.05, 0.78, BGM_PLUCK),
                (E5, 1.0, 0.95, 0.78, BGM_PLUCK),
                (G5, 1.5, 0.95, 0.74, BGM_KALIMBA),
                (D5, 2.0, 1.05, 0.78, BGM_PLUCK),
                (B4, 2.5, 0.85, 0.72, BGM_PLUCK),
                (G4, 3.0, 1.15, 0.74, BGM_PLUCK),
            ),
        ),
        # Bar 6 (Phrase A''): IV - F major warm return
        (
            ((F3, 0.0, 1.85, 0.56), (C3, 2.0, 1.75, 0.46)),
            (C4, F4, A4),
            (F4, A4),
            (
                (A4, 0.0, 1.05, 0.76, BGM_PLUCK),
                (C5, 0.5, 0.85, 0.74, BGM_PLUCK),
                (F5, 1.0, 0.95, 0.72, BGM_KALIMBA),
                (E5, 1.5, 0.85, 0.76, BGM_PLUCK),
                (C5, 2.0, 1.05, 0.78, BGM_PLUCK),
                (D5, 2.5, 0.85, 0.74, BGM_PLUCK),
                (E5, 3.0, 1.15, 0.80, BGM_PLUCK),
            ),
        ),
        # Bar 7 (Phrase A''): V - G major turnaround wrapping seamlessly into Bar 0 C major
        (
            ((G3, 0.0, 1.85, 0.54), (D3, 2.0, 1.20, 0.42), (G3, 3.0, 1.35, 0.48)),
            (B3, D4, G4),
            (D4, G4),
            (
                (D5, 0.0, 1.05, 0.78, BGM_PLUCK),
                (B4, 1.0, 0.95, 0.74, BGM_PLUCK),
                (G4, 1.5, 0.85, 0.70, BGM_PLUCK),
                (A4, 2.0, 0.95, 0.74, BGM_PLUCK),
                (B4, 2.5, 0.95, 0.76, BGM_KALIMBA),
                (D5, 3.0, 1.45, 0.80, BGM_PLUCK),
            ),
        ),
    )

    for bar_idx, (bass_hits, pad_voicing, chord_plucks, melody) in enumerate(bars):
        bar_start = bar_idx * bar_sec
        for midi, beat_offset, dur_beats, amp in bass_hits:
            events.append(
                NoteEvent(
                    midi, bar_start + beat_offset * beat_sec, dur_beats * beat_sec, amp, BGM_BASS
                )
            )
        for midi in pad_voicing:
            events.append(NoteEvent(midi, bar_start, 4.15 * beat_sec, 0.11, BGM_PAD))
        for pluck_beat in (1.0, 3.0):
            for midi in chord_plucks:
                events.append(
                    NoteEvent(
                        midi,
                        bar_start + pluck_beat * beat_sec,
                        1.10 * beat_sec,
                        0.18,
                        BGM_CHORD,
                    )
                )
        for midi, beat_offset, dur_beats, amp, timbre in melody:
            events.append(
                NoteEvent(
                    midi, bar_start + beat_offset * beat_sec, dur_beats * beat_sec, amp, timbre
                )
            )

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
        duration_sec=BGM_DURATION_SEC,
        target_peak=0.38,
        fade_in_sec=0.0,
        fade_out_sec=0.0,
        notes=_bgm_notes(),
        loop_seamless=True,
        pad_layers=_bgm_pad_layers(),
    ),
)


def _render_note(
    buffer: list[float],
    sample_rate: int,
    note: NoteEvent,
    *,
    wrap: bool = False,
) -> None:
    total_samples = len(buffer)
    note_samples = round(note.duration_sec * sample_rate)
    if wrap:
        start_idx = round(note.start_sec * sample_rate)
        sample_count = note_samples
        if sample_count <= 0:
            return
    else:
        start_idx = max(0, round(note.start_sec * sample_rate))
        end_idx = min(total_samples, start_idx + note_samples)
        if start_idx >= end_idx:
            return
        sample_count = end_idx - start_idx

    freq_hz = midi_to_hz(note.midi)
    timbre = note.timbre
    release_sec = min(max(0.035, timbre.attack_sec), note.duration_sec * 0.25)
    inv_rate = 1.0 / sample_rate

    for offset in range(sample_count):
        local_sec = offset * inv_rate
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

        target_idx = (start_idx + offset) % total_samples if wrap else start_idx + offset
        buffer[target_idx] += note.amplitude * attack_env * release_env * sample_val


def _render_pad_layer(buffer: list[float], sample_rate: int, layer: PadLayer) -> None:
    total_samples = len(buffer)
    exact_duration_sec = total_samples / sample_rate
    cycles_per_loop = max(1, round(midi_to_hz(layer.midi) * exact_duration_sec))
    phase_step = TWO_PI * cycles_per_loop / total_samples
    lfo_step = TWO_PI * layer.lfo_cycles_per_loop / total_samples

    for sample_idx in range(total_samples):
        lfo = 1.0 - layer.lfo_depth * 0.5 * (
            1.0 - math.cos(lfo_step * sample_idx + layer.lfo_phase_rad)
        )
        phase = phase_step * sample_idx
        wave_val = math.sin(phase) + 0.14 * math.sin(2.0 * phase)
        buffer[sample_idx] += layer.amplitude * lfo * wave_val


def synthesize_cue(spec: CueSpec) -> bytes:
    if spec.loop_seamless and (spec.fade_in_sec > 0.0 or spec.fade_out_sec > 0.0):
        raise ValueError(f"Seamless loop cue {spec.filename} must not apply boundary fades")

    total_samples = round(spec.duration_sec * spec.sample_rate)
    buffer = [0.0] * total_samples
    for note in spec.notes:
        _render_note(buffer, spec.sample_rate, note, wrap=spec.loop_seamless)
    for layer in spec.pad_layers:
        _render_pad_layer(buffer, spec.sample_rate, layer)

    dc_mean = sum(buffer) / total_samples
    for sample_idx in range(total_samples):
        buffer[sample_idx] -= dc_mean

    if not spec.loop_seamless:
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
