"""Tests validating M6/M7 release-readiness artifacts (PrivacyInfo, compose, wizard, docs)."""

from __future__ import annotations

import importlib.util
import re
import subprocess
import sys
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT_PATH = REPO_ROOT / "scripts" / "verify-release-readiness.py"


def _load_verifier():
    spec = importlib.util.spec_from_file_location("verify_release_readiness", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def test_release_readiness_artifacts_pass_all_checks() -> None:
    verifier = _load_verifier()
    errors = verifier.verify_all(REPO_ROOT)
    assert errors == []


def test_compose_has_no_dev_change_in_prod_literals_and_isolates_inference_worker() -> None:
    compose_text = (REPO_ROOT / "compose.yaml").read_text(encoding="utf-8")
    assert "change-in-prod" not in compose_text

    parsed = yaml.safe_load(compose_text)
    services = parsed["services"]
    for svc_name in ("cloud-api", "moments-api", "admin-web"):
        env_map = services[svc_name]["environment"]
        for key, value in env_map.items():
            assert "dev-" not in str(value) or "change-in-prod" not in str(value)
            assert not re.search(r"dev-[a-z0-9_-]*-change-in-prod", str(value)), (
                f"{svc_name}.{key} must not embed dev-*-change-in-prod fallback"
            )

    worker = services["inference-worker"]
    assert "ports" not in worker
    assert worker["networks"] == ["internal"]


def test_env_example_and_production_wizard_parity_including_ios_signing_stage() -> None:
    env_example_text = (REPO_ROOT / ".env.example").read_text(encoding="utf-8")
    env_keys: dict[str, str] = {}
    for line in env_example_text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        key, val = stripped.split("=", 1)
        env_keys[key.strip()] = val.strip()

    assert env_keys.get("WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME") == "com.wordway.android"
    for ios_key in (
        "IOS_DEVELOPMENT_TEAM",
        "APPLE_API_KEY_ID",
        "APPLE_API_ISSUER_ID",
        "APPLE_API_KEY_P8_PATH",
    ):
        assert ios_key in env_keys, f"Missing {ios_key} in .env.example"

    wizard_path = REPO_ROOT / "scripts" / "setup-production-wizard.sh"
    wizard_text = wizard_path.read_text(encoding="utf-8")

    # Syntax valid under bash -n
    syntax = subprocess.run(
        ["bash", "-n", str(wizard_path)],
        capture_output=True,
        text=True,
        check=False,
    )
    assert syntax.returncode == 0, syntax.stderr

    # TOTAL_STAGES=10 matches exact number of stage invocations
    assert "TOTAL_STAGES=10" in wizard_text
    stage_calls = re.findall(r'^stage\s+"([^"]+)"', wizard_text, flags=re.MULTILINE)
    assert len(stage_calls) == 10
    assert "iOS" in stage_calls[-1] and "App Store Connect" in stage_calls[-1]

    # Every write_env KEY in wizard stages exists 1:1 in .env.example
    non_comment_wizard = "\n".join(
        line for line in wizard_text.splitlines() if not line.lstrip().startswith("#")
    )
    written_keys = set(re.findall(r"\bwrite_env\s+([A-Z0-9_]+)\b", non_comment_wizard))
    missing_from_env_example = sorted(written_keys - set(env_keys.keys()))
    assert missing_from_env_example == [], (
        f"Wizard writes keys missing from .env.example: {missing_from_env_example}"
    )

    for ios_key in (
        "IOS_DEVELOPMENT_TEAM",
        "APPLE_API_KEY_ID",
        "APPLE_API_ISSUER_ID",
        "APPLE_API_KEY_P8_PATH",
    ):
        assert ios_key in written_keys
        assert f"set_secret {ios_key}" in wizard_text

    runbook_text = (REPO_ROOT / "docs/release/v1.0-launch-runbook.md").read_text(encoding="utf-8")
    assert "10 human-only" in runbook_text or "10 stages" in runbook_text
