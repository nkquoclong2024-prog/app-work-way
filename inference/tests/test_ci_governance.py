"""Guardrail tests for CI supply-chain pinning, Dependabot, ownership, and governance (#91)."""

from __future__ import annotations

import json
import os
import re
import subprocess
import tomllib
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[2]
SHA_PIN_LINE_RE = re.compile(r"uses:\s+[^\s@]+@([0-9a-f]{40})\s+#\s*v\d+")
CLEAN_SUBPROCESS_ENV = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "LC_ALL": "C"}


def test_ci_workflow_enforces_sha_pinning_permissions_timeouts_draft_skip_and_pnpm_setup() -> None:
    ci_path = REPO_ROOT / ".github" / "workflows" / "ci.yml"
    assert ci_path.is_file(), "Missing .github/workflows/ci.yml"
    raw = ci_path.read_text(encoding="utf-8")
    doc = yaml.safe_load(raw)
    assert isinstance(doc, dict)

    # Top-level least-privilege permissions
    assert doc.get("permissions") == {"contents": "read"}

    # Pull-request activity types include draft transitions
    triggers = doc.get("on") or doc.get(True)
    assert isinstance(triggers, dict)
    pr_trigger = triggers.get("pull_request")
    assert isinstance(pr_trigger, dict)
    assert pr_trigger.get("branches") == ["main"]
    pr_types = set(pr_trigger.get("types") or [])
    assert {
        "opened",
        "synchronize",
        "reopened",
        "ready_for_review",
        "converted_to_draft",
    }.issubset(pr_types)

    # PR-aware concurrency key with cancellation
    concurrency = doc.get("concurrency")
    assert isinstance(concurrency, dict)
    group_expr = str(concurrency.get("group", ""))
    assert "github.event.pull_request.number || github.ref" in group_expr
    assert concurrency.get("cancel-in-progress") is True

    # Every uses: line must be pinned to a full 40-char lowercase SHA with trailing # vX comment
    uses_lines = [
        line.strip()
        for line in raw.splitlines()
        if re.match(r"^\s*-?\s*uses:\s+", line) and not line.lstrip().startswith("#")
    ]
    assert len(uses_lines) >= 7, f"Expected >= 7 action uses: lines, got {len(uses_lines)}"
    for uses_line in uses_lines:
        assert SHA_PIN_LINE_RE.search(uses_line), (
            f"CI action must pin full 40-char commit SHA with '# v...' comment: {uses_line}"
        )

    assert "pnpm/action-setup" not in raw, "Legacy pnpm/action-setup must be replaced by pnpm/setup"

    jobs = doc.get("jobs")
    assert isinstance(jobs, dict)
    assert {"verify", "verify-ios-kmp"}.issubset(jobs.keys())

    pnpm_setup_found = False
    for job_name, job in jobs.items():
        assert isinstance(job, dict)
        timeout = job.get("timeout-minutes")
        assert isinstance(timeout, int) and 0 < timeout <= 30, (
            f"Job '{job_name}' must declare explicit timeout-minutes <= 30 (got {timeout!r})"
        )
        assert "github.event.pull_request.draft != true" in str(job.get("if", "")), (
            f"Job '{job_name}' must skip draft PRs at job level"
        )
        for step in job.get("steps") or []:
            uses = str(step.get("uses", ""))
            if uses.startswith("pnpm/setup@"):
                pnpm_setup_found = True
                step_with = step.get("with") or {}
                assert "version" not in step_with, (
                    "pnpm/setup must read packageManager instead of hardcoding version"
                )
                assert step_with.get("runtime") == "node@22"
                assert step_with.get("install") is False
                assert step_with.get("cache") is False
                assert "cache-dependency-path" not in step_with
                assert "runner.temp" in str(step_with.get("dest", ""))
    assert pnpm_setup_found, "verify job must provision pnpm + Node via pnpm/setup"


def test_dependabot_covers_all_six_ecosystems_with_minor_patch_grouping() -> None:
    dep_path = REPO_ROOT / ".github" / "dependabot.yml"
    assert dep_path.is_file(), "Missing .github/dependabot.yml"
    doc = yaml.safe_load(dep_path.read_text(encoding="utf-8"))
    assert isinstance(doc, dict)
    assert doc.get("version") == 2

    updates = doc.get("updates")
    assert isinstance(updates, list)
    by_ecosystem = {
        entry.get("package-ecosystem"): entry for entry in updates if isinstance(entry, dict)
    }

    expected_dirs: dict[str, tuple[str, str | list[str]]] = {
        "npm": ("directory", "/server"),
        "github-actions": ("directory", "/"),
        "docker": ("directories", ["/infra/docker"]),
        "docker-compose": ("directory", "/"),
        "gradle": ("directory", "/mobile"),
        "pip": ("directory", "/inference"),
    }
    assert set(expected_dirs.keys()).issubset(by_ecosystem.keys()), (
        f"Missing Dependabot ecosystems: {sorted(set(expected_dirs) - set(by_ecosystem))}"
    )

    for ecosystem, (key, expected_path) in expected_dirs.items():
        entry = by_ecosystem[ecosystem]
        assert entry.get(key) == expected_path, (
            f"Dependabot '{ecosystem}' expected {key}={expected_path!r}, got {entry.get(key)!r}"
        )
        assert entry.get("open-pull-requests-limit") == 5
        groups = entry.get("groups") or {}
        minor_patch = groups.get("minor-and-patch")
        assert isinstance(minor_patch, dict), f"'{ecosystem}' missing groups.minor-and-patch"
        assert minor_patch.get("patterns") == ["*"]
        assert set(minor_patch.get("update-types") or []) == {"minor", "patch"}


def test_codeowners_maps_root_and_every_package_surface() -> None:
    codeowners_path = REPO_ROOT / ".github" / "CODEOWNERS"
    assert codeowners_path.is_file(), "Missing .github/CODEOWNERS"
    entries: dict[str, list[str]] = {}
    for line in codeowners_path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        parts = stripped.split()
        entries[parts[0]] = parts[1:]

    required_patterns = (
        "*",
        "/mobile/shared/",
        "/mobile/androidApp/",
        "/mobile/iosApp/",
        "/server/packages/contracts/",
        "/server/packages/server-auth/",
        "/server/packages/cloud/",
        "/server/packages/moments/",
        "/server/packages/admin-web/",
        "/inference/",
        "/contracts/",
        "/infra/",
        "/.github/",
        "/scripts/",
    )
    for pattern in required_patterns:
        assert pattern in entries, f".github/CODEOWNERS missing entry for {pattern}"
        assert "@phantatdung233" in entries[pattern], (
            f".github/CODEOWNERS entry for {pattern} must include @phantatdung233"
        )


def test_root_audit_scorecard_records_baseline_row() -> None:
    audit_path = REPO_ROOT / "AUDIT.md"
    assert audit_path.is_file(), "Missing root AUDIT.md scorecard"
    text = audit_path.read_text(encoding="utf-8")
    assert "2026-12-08" in text
    assert "9da9c31" in text
    assert "385" in text
    for category in (
        "risk",
        "rule",
        "dead-code",
        "slop",
        "test",
        "config-drift",
        "comment",
        "suppression",
        "library",
        "ownership",
    ):
        assert category in text, f"AUDIT.md missing category '{category}'"


def test_root_package_manager_and_server_pnpm_workspace_supply_chain_settings() -> None:
    root_pkg = json.loads((REPO_ROOT / "package.json").read_text(encoding="utf-8"))
    server_pkg = json.loads((REPO_ROOT / "server" / "package.json").read_text(encoding="utf-8"))
    assert root_pkg.get("packageManager") == "pnpm@12.14.0"
    assert root_pkg.get("packageManager") == server_pkg.get("packageManager")

    ws_path = REPO_ROOT / "server" / "pnpm-workspace.yaml"
    ws = yaml.safe_load(ws_path.read_text(encoding="utf-8"))
    assert isinstance(ws, dict)
    assert ws.get("strictDepBuilds") is False
    assert ws.get("minimumReleaseAge") == 10080
    assert ws.get("minimumReleaseAgeExcludePrune") is True


def test_root_ruff_toml_and_mypy_configuration() -> None:
    ruff_path = REPO_ROOT / "ruff.toml"
    assert ruff_path.is_file(), "Missing repo-root ruff.toml"
    ruff_cfg = tomllib.loads(ruff_path.read_text(encoding="utf-8"))
    assert ruff_cfg.get("target-version") == "py311"
    assert ruff_cfg.get("line-length") == 100
    lint_cfg = ruff_cfg.get("lint")
    assert isinstance(lint_cfg, dict)
    assert lint_cfg.get("select") == ["E", "F", "I", "UP", "B", "SIM", "PTH", "RUF"]
    assert lint_cfg.get("ignore") == ["E501", "RUF001", "RUF002", "RUF003"]

    # No per-package ruff.toml or [tool.ruff] in inference/pyproject.toml
    assert not (REPO_ROOT / "inference" / "ruff.toml").exists()
    pyproject = tomllib.loads(
        (REPO_ROOT / "inference" / "pyproject.toml").read_text(encoding="utf-8")
    )
    tool_cfg = pyproject.get("tool") or {}
    assert "ruff" not in tool_cfg, "Remove per-package [tool.ruff] from inference/pyproject.toml"
    assert isinstance(tool_cfg.get("mypy"), dict), "Missing [tool.mypy] in inference/pyproject.toml"

    dev_deps = (pyproject.get("project") or {}).get("optional-dependencies", {}).get("dev", [])
    assert any(str(dep).startswith("mypy") for dep in dev_deps), "Add mypy to inference dev deps"
    assert any(str(dep).startswith("types-PyYAML") for dep in dev_deps), (
        "Add types-PyYAML to inference dev deps"
    )


def test_check_sh_enforces_python_gates_and_fails_closed_when_ci_lacks_android_sdk() -> None:
    check_path = REPO_ROOT / "scripts" / "check.sh"
    text = check_path.read_text(encoding="utf-8")

    syntax = subprocess.run(
        ["bash", "-n", str(check_path)],
        capture_output=True,
        text=True,
        check=False,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )
    assert syntax.returncode == 0, syntax.stderr
    assert "--frozen-lockfile --ignore-scripts" in text
    assert "ruff" in text and "format --check" in text
    assert "mypy" in text

    # Behavioral fail-closed test: CI=true without ANDROID_HOME / ANDROID_SDK_ROOT exits non-zero
    ci_env = {**CLEAN_SUBPROCESS_ENV, "CI": "true"}
    result = subprocess.run(
        ["bash", str(check_path)],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
        env=ci_env,
        timeout=15,
    )
    assert result.returncode != 0, (
        "scripts/check.sh must fail closed when CI=true lacks Android SDK"
    )
    assert "ANDROID_HOME" in result.stderr or "ANDROID_SDK_ROOT" in result.stderr


def test_server_eslint_config_and_zero_warning_lint_script() -> None:
    eslint_cfg = (REPO_ROOT / "server" / "eslint.config.mjs").read_text(encoding="utf-8")
    assert '"@typescript-eslint/consistent-type-imports"' in eslint_cfg
    assert '"separate-type-imports"' in eslint_cfg
    assert '"@typescript-eslint/no-import-type-side-effects": "error"' in eslint_cfg
    assert '"no-console"' in eslint_cfg and '"warn"' in eslint_cfg and '"error"' in eslint_cfg
    assert '"no-debugger": "warn"' in eslint_cfg
    assert '"@typescript-eslint/no-unused-vars"' in eslint_cfg
    assert "varsIgnorePattern" in eslint_cfg
    assert "argsIgnorePattern" in eslint_cfg
    assert "caughtErrorsIgnorePattern" in eslint_cfg
    assert "max-lines" not in eslint_cfg

    server_pkg = json.loads((REPO_ROOT / "server" / "package.json").read_text(encoding="utf-8"))
    assert server_pkg["scripts"]["lint"] == "eslint --max-warnings=0 ."


def test_agents_md_documents_approved_overrides_and_truthful_skills_lock() -> None:
    agents_text = (REPO_ROOT / "AGENTS.md").read_text(encoding="utf-8")
    for token in (
        "pnpm@12.14.0",
        "Node 22",
        "DESIGN.md",
        "docs/design/wordway-ui-kit.md",
        "tsx",
        "resets_at_utc",
        "CodeQL",
        "max-lines",
    ):
        assert token in agents_text, f"AGENTS.md missing documented override for '{token}'"

    skills_lock = json.loads((REPO_ROOT / "skills-lock.json").read_text(encoding="utf-8"))
    locked_count = len(skills_lock.get("skills", {}))
    assert locked_count == 2
    assert "8 project-scoped skills, locked in `skills-lock.json`" not in agents_text
    assert "2" in agents_text and "skills-lock.json" in agents_text


def test_stale_documentation_and_broken_links_stay_synchronized() -> None:
    readme = (REPO_ROOT / "README.md").read_text(encoding="utf-8")
    assert "WordwayViewModel" not in readme
    assert "ViewModel" not in readme
    assert "M0_BENCHMARK_PROTOCOL.md" not in readme
    assert "docs/benchmarks/m0-device-benchmark.md" in readme
    assert "@wordway/server-auth" in readme
    assert "ADR-0008" in readme
    assert "infra/docker/" in readme

    adr0001 = (REPO_ROOT / "docs/adr/0001-kmp-core-modular-monolith-python-gpu.md").read_text(
        encoding="utf-8"
    )
    assert "ViewModels/StateFlow" not in adr0001
    assert "WordwayCore" in adr0001 and "@Observable" in adr0001

    prd = (REPO_ROOT / "PRD-WordWay.md").read_text(encoding="utf-8")
    assert "ViewModels/StateFlow" not in prd
    assert "ViewModel" not in prd

    ui_kit = (REPO_ROOT / "docs/design/wordway-ui-kit.md").read_text(encoding="utf-8")
    assert "ui/kit/" not in ui_kit
    assert "## 5." in ui_kit and "## 6." in ui_kit
    assert "## 7." not in ui_kit and "## 8." not in ui_kit
    for deleted in (
        "WordwayLoadingScreen",
        "WordwayExitGameOverlay",
        "Object Hunt Loading",
        "0.9s tap-to-skip Splash",
    ):
        assert deleted not in ui_kit, f"Deleted UI spec '{deleted}' still in wordway-ui-kit.md"

    benchmark = (REPO_ROOT / "docs/benchmarks/m0-device-benchmark.md").read_text(encoding="utf-8")
    assert "iOS 16" not in benchmark
    assert "iOS 17+" in benchmark

    progress = (REPO_ROOT / "docs/PROGRESS.md").read_text(encoding="utf-8")
    assert "#81" in progress and "#91" in progress
