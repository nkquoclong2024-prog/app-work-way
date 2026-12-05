"""Tests validating M6 release-readiness artifacts (PrivacyInfo, Docker, compose, docs)."""

from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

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
