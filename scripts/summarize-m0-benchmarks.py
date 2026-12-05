#!/usr/bin/env python3
"""Summarize M0 on-device hardware benchmark JSON runs for Wordway Issue #7.

Computes P50/P90 TTFA, peak RAM vs iOS Jetsam ceiling, Vietnamese ASR WER,
10-minute thermal/battery soak results, Tier-C inline TTS recommendation,
and optional on-device PAM acceptance criteria (PRD §7.5 & §11).
"""

from __future__ import annotations

import json
import math
import sys
from dataclasses import dataclass
from pathlib import Path

REQUIRED_TARGET_LANGUAGES = ("en", "ja", "ko", "zh", "fr")
VALID_ASR_STATUSES = {"PASS", "FALLBACK_OS", "FALLBACK_KEYBOARD"}
TARGET_OFFLINE_P90_MS = 5000.0
PAM_MIN_PEARSON_R = 0.60
PAM_MAX_FALSE_ERROR_RATE = 0.10


@dataclass(frozen=True)
class DeviceSummary:
    device_name: str
    os: str
    total_ram_mb: int
    peak_ram_mb: int
    ios_jetsam_limit_mb: int | None
    jetsam_oom_killed: bool
    ttfa_p50_ms: float
    ttfa_p90_ms: float
    vi_asr_wer_quiet: float
    vi_asr_wer_noisy: float
    soak_10m_battery_drop_pct: float
    soak_10m_thermal_throttled: bool
    tier_c_inline_tts_ok: bool
    cross_platform_drift_pass_rate: float
    pam_pearson_r: float | None
    pam_false_error_rate: float | None
    offline_gate_passed: bool


def percentile(samples: list[float], pct: float) -> float:
    if not samples:
        raise ValueError("ttfa_ms_samples must contain at least one measurement")
    ordered = sorted(samples)
    rank = math.ceil((pct / 100.0) * len(ordered)) - 1
    idx = max(0, min(len(ordered) - 1, rank))
    return float(ordered[idx])


def parse_and_summarize(doc: dict[str, object]) -> tuple[list[DeviceSummary], list[str]]:
    devices_raw = doc.get("devices")
    if not isinstance(devices_raw, list) or not devices_raw:
        raise ValueError("Benchmark JSON must contain a non-empty 'devices' list")

    summaries: list[DeviceSummary] = []
    recommendations: list[str] = []

    for item in devices_raw:
        if not isinstance(item, dict):
            raise TypeError("Each device entry must be an object")

        os_name = str(item.get("os", "")).upper()
        if os_name not in {"ANDROID", "IOS"}:
            raise ValueError(f"Invalid os '{os_name}'; expected ANDROID or IOS")

        samples_raw = item.get("ttfa_ms_samples")
        if not isinstance(samples_raw, list) or not samples_raw:
            raise ValueError(f"{item.get('device_name')}: ttfa_ms_samples must be non-empty")
        samples = [float(x) for x in samples_raw]
        if any(x <= 0 for x in samples):
            raise ValueError(f"{item.get('device_name')}: ttfa_ms_samples must be > 0")

        target_asr = item.get("target_asr_status")
        if not isinstance(target_asr, dict):
            raise TypeError(f"{item.get('device_name')}: missing target_asr_status map")
        for lang in REQUIRED_TARGET_LANGUAGES:
            status = target_asr.get(lang)
            if status not in VALID_ASR_STATUSES:
                raise ValueError(
                    f"{item.get('device_name')}: invalid target_asr_status[{lang}]={status!r}"
                )

        p50 = percentile(samples, 50)
        p90 = percentile(samples, 90)
        peak_ram = int(item["peak_ram_mb"])
        jetsam_limit = item.get("ios_jetsam_limit_mb")
        jetsam_limit_int = int(jetsam_limit) if jetsam_limit is not None else None
        oom_killed = bool(item["jetsam_oom_killed"])
        thermal_throttled = bool(item["soak_10m_thermal_throttled"])

        jetsam_ok = not oom_killed and (
            jetsam_limit_int is None or peak_ram < jetsam_limit_int
        )
        offline_ok = jetsam_ok and p90 < TARGET_OFFLINE_P90_MS and not thermal_throttled

        summaries.append(
            DeviceSummary(
                device_name=str(item["device_name"]),
                os=os_name,
                total_ram_mb=int(item["total_ram_mb"]),
                peak_ram_mb=peak_ram,
                ios_jetsam_limit_mb=jetsam_limit_int,
                jetsam_oom_killed=oom_killed,
                ttfa_p50_ms=p50,
                ttfa_p90_ms=p90,
                vi_asr_wer_quiet=float(item["vi_asr_wer_quiet"]),
                vi_asr_wer_noisy=float(item["vi_asr_wer_noisy"]),
                soak_10m_battery_drop_pct=float(item["soak_10m_battery_drop_pct"]),
                soak_10m_thermal_throttled=thermal_throttled,
                tier_c_inline_tts_ok=bool(item["tier_c_inline_tts_ok"]),
                cross_platform_drift_pass_rate=float(item["cross_platform_drift_pass_rate"]),
                pam_pearson_r=(
                    float(item["pam_pearson_r"])
                    if item.get("pam_pearson_r") is not None
                    else None
                ),
                pam_false_error_rate=(
                    float(item["pam_false_error_rate"])
                    if item.get("pam_false_error_rate") is not None
                    else None
                ),
                offline_gate_passed=offline_ok,
            )
        )

    if any(not s.tier_c_inline_tts_ok for s in summaries):
        recommendations.append(
            "Cloud TTS (#10): At least one device failed Tier-C inline TTS switching — "
            "enable server-synthesized audio fallback in Cloud Mode (PRD §7.4)."
        )
    else:
        recommendations.append(
            "Cloud TTS (#10): All tested devices passed inline TTS switching — "
            "keep text-only Cloud responses with on-device TTS."
        )

    pam_tested = [
        s for s in summaries if s.pam_pearson_r is not None and s.pam_false_error_rate is not None
    ]
    if pam_tested:
        pam_passed = all(
            (s.pam_pearson_r or 0.0) >= PAM_MIN_PEARSON_R
            and (s.pam_false_error_rate or 1.0) <= PAM_MAX_FALSE_ERROR_RATE
            and s.offline_gate_passed
            for s in pam_tested
        )
        if pam_passed:
            recommendations.append(
                "Offline PAM (#9): On-device PAM met PRD §7.5 acceptance criteria "
                "(r >= 0.60, false-error <= 10%) within RAM/latency budget."
            )
        else:
            recommendations.append(
                "Offline PAM (#9): On-device PAM missed accuracy or RAM/latency thresholds — "
                "ship WordCheck-only in Offline Mode and keep full PAM in Cloud Mode (F-68)."
            )
    else:
        recommendations.append(
            "Offline PAM (#9): No PAM measurements recorded yet — "
            "fill pam_pearson_r & pam_false_error_rate before closing #9."
        )

    if any(s.os == "IOS" and (s.jetsam_oom_killed or not s.offline_gate_passed) for s in summaries):
        recommendations.append(
            "iOS DeviceTier (#8): One or more iOS devices failed Jetsam or latency gates — "
            "raise iOS Tier-B/Tier-C Jetsam thresholds in DeviceTierClassifier.kt."
        )

    return summaries, recommendations


def render_markdown(
    doc: dict[str, object],
    summaries: list[DeviceSummary],
    recommendations: list[str],
) -> str:
    lines = [
        f"## M0 Hardware Benchmark Summary ({doc.get('run_date', 'unknown')})",
        f"- **Model stack**: `{doc.get('model_stack', 'unspecified')}`",
    ]
    if doc.get("template") is True:
        lines.append(
            "- **Warning**: Generated from `template-run.json` placeholder numbers — "
            "replace with real physical phone runs before closing #7."
        )
    lines.append("")
    lines.append(
        "| Device | OS | RAM / Peak (MB) | iOS Jetsam | TTFA P50 / P90 (ms) "
        "| VI WER (Quiet/Noisy) | 10m Soak | Drift | Offline Gate |"
    )
    lines.append("| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |")

    for s in summaries:
        jetsam_cell = (
            "OOM KILLED"
            if s.jetsam_oom_killed
            else (f"{s.ios_jetsam_limit_mb} MB" if s.ios_jetsam_limit_mb is not None else "—")
        )
        thermal_label = "THROTTLED" if s.soak_10m_thermal_throttled else "OK"
        soak_cell = f"-{s.soak_10m_battery_drop_pct:.1f}% ({thermal_label})"
        gate_cell = "PASS" if s.offline_gate_passed else "FAIL -> CLOUD"
        wer_cell = f"{s.vi_asr_wer_quiet:.2%} / {s.vi_asr_wer_noisy:.2%}"
        lines.append(
            f"| {s.device_name} | {s.os} | {s.total_ram_mb} / {s.peak_ram_mb} | {jetsam_cell} | "
            f"{s.ttfa_p50_ms:.0f} / {s.ttfa_p90_ms:.0f} | {wer_cell} | "
            f"{soak_cell} | {s.cross_platform_drift_pass_rate:.0%} | {gate_cell} |"
        )

    lines.append("")
    lines.append("### Decision Signals (#8, #9, #10)")
    for rec in recommendations:
        lines.append(f"- {rec}")
    return "\n".join(lines)


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print("Usage: summarize-m0-benchmarks.py <run.json> [more_runs.json ...]", file=sys.stderr)
        return 2

    for arg in argv[1:]:
        path = Path(arg)
        doc = json.loads(path.read_text(encoding="utf-8"))
        summaries, recommendations = parse_and_summarize(doc)
        print(render_markdown(doc, summaries, recommendations))
        print()
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
