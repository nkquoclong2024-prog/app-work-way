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
    ("ww_upbeat_bgm_loop.wav", 16000, 5.50, 6.50),
)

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

    rms = math.sqrt(sum(sample * sample for sample in samples) / len(samples))
    assert rms > 600.0, f"{filename}: signal appears silent or too quiet (rms={rms:.1f})"

    dc_offset = abs(sum(samples) / len(samples))
    assert dc_offset < 350.0, f"{filename}: excessive DC offset ({dc_offset:.1f})"

    assert abs(samples[0]) <= 32, f"{filename}: non-zero onset sample ({samples[0]})"
    assert abs(samples[-1]) <= 32, f"{filename}: non-zero release sample ({samples[-1]})"


def test_bgm_loop_has_click_free_loop_endpoints() -> None:
    _rate, samples = _read_pcm16_mono(ANDROID_RAW_DIR / "ww_upbeat_bgm_loop.wav")
    edge_window = 32

    start_edge_peak = max(abs(sample) for sample in samples[:edge_window])
    end_edge_peak = max(abs(sample) for sample in samples[-edge_window:])

    assert abs(samples[0]) <= 8, f"BGM start sample too loud for seamless loop: {samples[0]}"
    assert abs(samples[-1]) <= 8, f"BGM end sample too loud for seamless loop: {samples[-1]}"
    assert abs(samples[0] - samples[-1]) <= 16, "BGM loop boundary step risks audible click"
    assert start_edge_peak <= 160, f"BGM start window too abrupt: peak={start_edge_peak}"
    assert end_edge_peak <= 160, f"BGM end window too abrupt: peak={end_edge_peak}"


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
