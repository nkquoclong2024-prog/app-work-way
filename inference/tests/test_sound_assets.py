"""Verification tests for Wordway deterministic synthesized WAV sound assets."""

from __future__ import annotations

import math
import os
import struct
import subprocess
import sys
import wave
from pathlib import Path

import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
GENERATOR_SCRIPT = REPO_ROOT / "scripts" / "generate-sound-assets.py"
ANDROID_RAW_DIR = REPO_ROOT / "mobile" / "androidApp" / "src" / "main" / "res" / "raw"
IOS_SOUNDS_DIR = REPO_ROOT / "mobile" / "iosApp" / "WordwayApp" / "Resources" / "Sounds"

MAX_TOTAL_BYTES_PER_PLATFORM = 500 * 1024
INT16_MAX = 32767

EXPECTED_CUES: tuple[tuple[str, int, float, float], ...] = (
    ("ww_tap.wav", 22050, 0.04, 0.10),
    ("ww_correct_1.wav", 22050, 0.20, 0.35),
    ("ww_correct_2.wav", 22050, 0.22, 0.38),
    ("ww_correct_3.wav", 22050, 0.26, 0.45),
    ("ww_wrong_soft.wav", 22050, 0.16, 0.32),
    ("ww_card_saved.wav", 22050, 0.22, 0.40),
    ("ww_onboarding_welcome.wav", 22050, 0.85, 1.30),
    ("ww_lesson_fanfare.wav", 22050, 1.60, 2.40),
    ("ww_upbeat_bgm_loop.wav", 11025, 12.00, 22.00),
)
BGM_FILENAME = "ww_upbeat_bgm_loop.wav"
MIN_BGM_SAMPLE_RATE = 11025
MIN_BGM_DURATION_SEC = 12.0
MAX_BGM_DURATION_SEC = 22.0
MIN_BGM_EDGE_RMS_RATIO = 0.25
MAX_BGM_SEAM_DISCONTINUITY = 0.04

CLEAN_SUBPROCESS_ENV = {
    "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
    "LC_ALL": "C",
}


def _read_pcm16_mono(path: Path) -> tuple[int, tuple[int, ...]]:
    with path.open("rb") as handle, wave.open(handle, "rb") as wav_file:
        assert wav_file.getnchannels() == 1, f"{path.name}: expected mono audio"
        assert wav_file.getsampwidth() == 2, f"{path.name}: expected 16-bit PCM"
        assert wav_file.getcomptype() == "NONE", f"{path.name}: expected uncompressed PCM"
        sample_rate = wav_file.getframerate()
        frame_count = wav_file.getnframes()
        raw_frames = wav_file.readframes(frame_count)

    assert len(raw_frames) == frame_count * 2
    samples = struct.unpack(f"<{frame_count}h", raw_frames)
    return sample_rate, samples


def _run_generator(*args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, str(GENERATOR_SCRIPT), *args],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=30,
    )


def _rms(samples: tuple[int, ...]) -> float:
    return math.sqrt(sum(sample * sample for sample in samples) / len(samples))


def test_all_expected_wav_assets_exist_and_match_across_android_and_ios() -> None:
    for filename, _rate, _min_sec, _max_sec in EXPECTED_CUES:
        android_path = ANDROID_RAW_DIR / filename
        ios_path = IOS_SOUNDS_DIR / filename

        assert android_path.is_file(), f"Missing Android sound asset: {android_path}"
        assert ios_path.is_file(), f"Missing iOS sound asset: {ios_path}"
        assert android_path.read_bytes() == ios_path.read_bytes(), (
            f"Android and iOS copies of {filename} must be byte-for-byte identical"
        )


@pytest.mark.parametrize(
    ("filename", "expected_rate", "min_sec", "max_sec"),
    EXPECTED_CUES,
    ids=[cue[0] for cue in EXPECTED_CUES],
)
def test_each_wav_is_valid_16bit_mono_pcm_clean_audio(
    filename: str,
    expected_rate: int,
    min_sec: float,
    max_sec: float,
) -> None:
    sample_rate, samples = _read_pcm16_mono(ANDROID_RAW_DIR / filename)

    assert sample_rate == expected_rate
    duration_sec = len(samples) / sample_rate
    assert min_sec <= duration_sec <= max_sec, (
        f"{filename}: duration {duration_sec:.3f}s outside [{min_sec:.2f}s, {max_sec:.2f}s]"
    )

    peak_abs = max(abs(sample) for sample in samples)
    assert peak_abs < INT16_MAX, f"{filename}: clipped sample detected (peak={peak_abs})"
    assert peak_abs <= int(0.86 * INT16_MAX), (
        f"{filename}: peak {peak_abs} exceeds safe 0.85 headroom target"
    )

    rms = _rms(samples)
    assert rms > 600.0, f"{filename}: signal appears silent or too quiet (rms={rms:.1f})"

    dc_offset = abs(sum(samples) / len(samples))
    assert dc_offset < 350.0, f"{filename}: excessive DC offset ({dc_offset:.1f})"

    if filename != BGM_FILENAME:
        assert abs(samples[0]) <= 32, f"{filename}: non-zero onset sample ({samples[0]})"
        assert abs(samples[-1]) <= 32, f"{filename}: non-zero release sample ({samples[-1]})"


def test_bgm_loop_is_seamless_and_click_free() -> None:
    sample_rate, samples = _read_pcm16_mono(ANDROID_RAW_DIR / BGM_FILENAME)
    duration_sec = len(samples) / sample_rate

    assert sample_rate >= MIN_BGM_SAMPLE_RATE, (
        f"BGM sample rate {sample_rate} Hz is below {MIN_BGM_SAMPLE_RATE} Hz minimum"
    )
    assert MIN_BGM_DURATION_SEC <= duration_sec <= MAX_BGM_DURATION_SEC, (
        f"BGM duration {duration_sec:.3f}s outside "
        f"[{MIN_BGM_DURATION_SEC:.1f}s, {MAX_BGM_DURATION_SEC:.1f}s]"
    )

    overall_rms = _rms(samples)
    edge_samples = round(sample_rate * 0.100)
    first_100ms_rms = _rms(samples[:edge_samples])
    last_100ms_rms = _rms(samples[-edge_samples:])

    assert last_100ms_rms >= MIN_BGM_EDGE_RMS_RATIO * overall_rms, (
        f"BGM tail fades toward silence (last 100ms RMS={last_100ms_rms:.1f}, "
        f"overall RMS={overall_rms:.1f}, ratio={last_100ms_rms / overall_rms:.3f})"
    )
    assert first_100ms_rms >= MIN_BGM_EDGE_RMS_RATIO * overall_rms, (
        f"BGM onset has fade-in dip (first 100ms RMS={first_100ms_rms:.1f}, "
        f"overall RMS={overall_rms:.1f}, ratio={first_100ms_rms / overall_rms:.3f})"
    )

    seam_discontinuity = abs(samples[-1] - samples[0]) / 32768.0
    assert seam_discontinuity < MAX_BGM_SEAM_DISCONTINUITY, (
        f"BGM loop wraparound step {seam_discontinuity:.4f} risks audible click "
        f"(last={samples[-1]}, first={samples[0]})"
    )

    peak_normalized = max(abs(sample) for sample in samples) / INT16_MAX
    assert 0.30 <= peak_normalized <= 0.44, (
        f"BGM peak {peak_normalized:.3f} outside cozy background headroom [0.30, 0.44]"
    )


def test_total_asset_size_per_platform_stays_under_budget() -> None:
    android_total = sum((ANDROID_RAW_DIR / cue[0]).stat().st_size for cue in EXPECTED_CUES)
    ios_total = sum((IOS_SOUNDS_DIR / cue[0]).stat().st_size for cue in EXPECTED_CUES)

    assert android_total == ios_total
    assert 0 < android_total < MAX_TOTAL_BYTES_PER_PLATFORM, (
        f"Total per-platform size {android_total} bytes exceeds "
        f"{MAX_TOTAL_BYTES_PER_PLATFORM} byte budget"
    )


def test_generator_cli_check_passes_on_repo_assets() -> None:
    result = _run_generator("--check")
    assert result.returncode == 0, (
        f"generate-sound-assets.py --check failed:\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}"
    )


def test_generator_cli_check_fails_closed_on_missing_or_drifted_asset(tmp_path: Path) -> None:
    generate_result = _run_generator("--root", str(tmp_path))
    assert generate_result.returncode == 0, generate_result.stderr

    ok_check = _run_generator("--root", str(tmp_path), "--check")
    assert ok_check.returncode == 0, ok_check.stderr

    ios_tap = tmp_path / "mobile" / "iosApp" / "WordwayApp" / "Resources" / "Sounds" / "ww_tap.wav"
    original_bytes = bytearray(ios_tap.read_bytes())
    original_bytes[-1] ^= 0xFF
    ios_tap.write_bytes(bytes(original_bytes))

    drift_check = _run_generator("--root", str(tmp_path), "--check")
    assert drift_check.returncode != 0
    assert "ww_tap.wav" in drift_check.stderr

    android_fanfare = (
        tmp_path
        / "mobile"
        / "androidApp"
        / "src"
        / "main"
        / "res"
        / "raw"
        / "ww_lesson_fanfare.wav"
    )
    android_fanfare.unlink()

    missing_check = _run_generator("--root", str(tmp_path), "--check")
    assert missing_check.returncode != 0
    assert "ww_lesson_fanfare.wav" in missing_check.stderr
