from __future__ import annotations

import importlib.util
import json
import sys
from pathlib import Path
from types import ModuleType

import pytest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT_PATH = ROOT / "scripts/summarize-m0-benchmarks.py"
TEMPLATE_PATH = ROOT / "docs/benchmarks/template-run.json"


def _load_summarizer() -> ModuleType:
    spec = importlib.util.spec_from_file_location("summarize_m0_benchmarks", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def test_template_benchmark_run_parses_and_renders_markdown() -> None:
    mod = _load_summarizer()
    doc = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))
    summaries, recommendations = mod.parse_and_summarize(doc)

    assert len(summaries) == 2
    assert all(s.offline_gate_passed for s in summaries)
    assert summaries[0].ttfa_p90_ms == 3900.0
    assert summaries[1].ttfa_p90_ms == 2800.0

    md = mod.render_markdown(doc, summaries, recommendations)
    assert "M0 Hardware Benchmark Summary" in md
    assert "Offline PAM (#9): On-device PAM met PRD §7.5 acceptance criteria" in md


def test_jetsam_oom_and_tier_c_tts_failure_trigger_cloud_recommendations() -> None:
    mod = _load_summarizer()
    doc = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))
    doc["template"] = False
    doc["devices"][0]["tier_c_inline_tts_ok"] = False
    doc["devices"][1]["jetsam_oom_killed"] = True
    doc["devices"][1]["pam_false_error_rate"] = 0.18

    summaries, recommendations = mod.parse_and_summarize(doc)
    assert not summaries[1].offline_gate_passed
    joined = "\n".join(recommendations)
    assert "server-synthesized audio fallback" in joined
    assert "WordCheck-only in Offline Mode" in joined
    assert "raise iOS Tier-B/Tier-C Jetsam thresholds" in joined


def test_rejects_empty_samples() -> None:
    mod = _load_summarizer()
    doc = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))
    doc["devices"][0]["ttfa_ms_samples"] = []

    with pytest.raises(ValueError, match="ttfa_ms_samples"):
        mod.parse_and_summarize(doc)
