"""Negative and positive tests for Wordway domain guardrails and pre-commit hook."""

from __future__ import annotations

import importlib.util
import os
import stat
import subprocess
import sys
from pathlib import Path
from types import ModuleType

REPO_ROOT = Path(__file__).resolve().parents[2]
PRE_COMMIT_HOOK = REPO_ROOT / ".githooks" / "pre-commit"
GUARDRAILS_SCRIPT = REPO_ROOT / "scripts" / "check-domain-guardrails.py"
CLEAN_SUBPROCESS_ENV = {
    "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
    "LC_ALL": "C",
    "GIT_AUTHOR_NAME": "Wordway Test",
    "GIT_AUTHOR_EMAIL": "test@wordway.local",
    "GIT_COMMITTER_NAME": "Wordway Test",
    "GIT_COMMITTER_EMAIL": "test@wordway.local",
}


def _load_guardrails() -> ModuleType:
    spec = importlib.util.spec_from_file_location("check_domain_guardrails", GUARDRAILS_SCRIPT)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def _git(repo: Path, *args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["git", *args],
        cwd=repo,
        capture_output=True,
        text=True,
        check=True,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )


def test_pre_commit_rejects_staged_gitlink_mode_160000(tmp_path: Path) -> None:
    _git(tmp_path, "init")
    nested = tmp_path / "nested-worktree"
    nested.mkdir()
    _git(nested, "init")
    (nested / "README.md").write_text("nested\n", encoding="utf-8")
    _git(nested, "add", "README.md")
    _git(nested, "commit", "-m", "init nested")

    _git(tmp_path, "add", "nested-worktree")
    result = subprocess.run(
        ["bash", str(PRE_COMMIT_HOOK)],
        cwd=tmp_path,
        capture_output=True,
        text=True,
        check=False,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )
    assert result.returncode != 0
    assert "160000" in result.stderr or "gitlink" in result.stderr.lower()


def test_pre_commit_fails_closed_when_venv_missing_for_python_and_contracts(
    tmp_path: Path,
) -> None:
    for rel_path, content in (
        ("scripts/sample.py", "print('hi')\n"),
        ("contracts/schemas/sample.json", "{}\n"),
    ):
        repo = tmp_path / rel_path.replace("/", "_")
        repo.mkdir(parents=True)
        _git(repo, "init")
        target = repo / rel_path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        _git(repo, "add", rel_path)

        result = subprocess.run(
            ["bash", str(PRE_COMMIT_HOOK)],
            cwd=repo,
            capture_output=True,
            text=True,
            check=False,
            env=CLEAN_SUBPROCESS_ENV,
            timeout=15,
        )
        assert result.returncode != 0, f"Hook must fail closed for {rel_path} without .venv"
        assert ".venv" in result.stderr


def test_pre_commit_runs_ruff_on_staged_scripts_py(tmp_path: Path) -> None:
    _git(tmp_path, "init")
    venv_bin = tmp_path / "inference" / ".venv" / "bin"
    venv_bin.mkdir(parents=True)

    py_stub = venv_bin / "python"
    py_stub.write_text("#!/usr/bin/env bash\nexit 0\n", encoding="utf-8")
    py_stub.chmod(py_stub.stat().st_mode | stat.S_IXUSR)

    ruff_log = tmp_path / "ruff_args.txt"
    ruff_stub = venv_bin / "ruff"
    ruff_stub.write_text(
        f'#!/usr/bin/env bash\nprintf "%s\\n" "$@" > "{ruff_log}"\nexit 0\n',
        encoding="utf-8",
    )
    ruff_stub.chmod(ruff_stub.stat().st_mode | stat.S_IXUSR)

    script_file = tmp_path / "scripts" / "example.py"
    script_file.parent.mkdir(parents=True)
    script_file.write_text("x = 1\n", encoding="utf-8")
    _git(tmp_path, "add", "scripts/example.py")

    result = subprocess.run(
        ["bash", str(PRE_COMMIT_HOOK)],
        cwd=tmp_path,
        capture_output=True,
        text=True,
        check=False,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )
    assert result.returncode == 0, result.stderr
    assert ruff_log.is_file(), "pre-commit must run ruff when scripts/*.py is staged"
    logged = ruff_log.read_text(encoding="utf-8")
    assert "scripts" in logged


def _seed_core_module_files(root: Path, contents: dict[str, str]) -> None:
    core_dir = "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core"
    rel_map = {
        "WordwayCore.kt": f"{core_dir}/WordwayCore.kt",
        "LearnerModule.kt": f"{core_dir}/LearnerModule.kt",
        "ModelPacksModule.kt": f"{core_dir}/ModelPacksModule.kt",
        "AskSession.kt": f"{core_dir}/ask/AskSession.kt",
        "CardsModule.kt": f"{core_dir}/CardsModule.kt",
        "MomentsModule.kt": f"{core_dir}/MomentsModule.kt",
    }
    for name, rel in rel_map.items():
        if name not in contents:
            continue
        target = root / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(contents[name], encoding="utf-8")


def test_domain_guardrails_pass_on_real_repo() -> None:
    guardrails = _load_guardrails()
    assert guardrails.run_all_checks(REPO_ROOT) == []


def test_seam1_guardrail_catches_internal_calls_on_all_scoped_modules(tmp_path: Path) -> None:
    guardrails = _load_guardrails()
    _seed_core_module_files(
        tmp_path,
        {
            # Mirrors Candidate 3 where WordwayCore itself has 0 internal functions
            "WordwayCore.kt": "class WordwayCore { fun close() {} }\n",
            "LearnerModule.kt": (
                "class LearnerModule {\n"
                "  internal fun createTrackInternal() {}\n"
                '  internal val benchmarkJson: String = ""\n'
                "}\n"
            ),
            "ModelPacksModule.kt": (
                "class ModelPacksModule {\n"
                "  internal fun loadPersistedModelPacks(): List<String> = emptyList()\n"
                "}\n"
            ),
            "AskSession.kt": (
                "class AskSession {\n  internal fun onCloudConsentWithdrawn() {}\n}\n"
            ),
            "CardsModule.kt": "class CardsModule {\n  internal fun syncCardCache() {}\n}\n",
            "MomentsModule.kt": (
                "class MomentsModule {\n  internal fun forceMomentsReload() {}\n}\n"
            ),
        },
    )
    common_test = tmp_path / "mobile/shared/src/commonTest/kotlin/SampleCommonTest.kt"
    common_test.parent.mkdir(parents=True)
    common_test.write_text("class SampleCommonTest { fun ok() {} }\n", encoding="utf-8")

    jvm_test = tmp_path / "mobile/shared/src/jvmTest/kotlin/BadSeam1Test.kt"
    jvm_test.parent.mkdir(parents=True)
    jvm_test.write_text(
        "class BadSeam1Test {\n"
        "  fun violates() {\n"
        "    learner.createTrackInternal()\n"
        "    val raw = learner.benchmarkJson\n"
        "    packs.loadPersistedModelPacks()\n"
        "    ask.onCloudConsentWithdrawn()\n"
        "    cards.syncCardCache()\n"
        "    moments.forceMomentsReload()\n"
        "  }\n"
        "}\n",
        encoding="utf-8",
    )

    errors: list[str] = []
    guardrails.check_seam1_no_internal_core_test_calls(errors, repo_root=tmp_path)
    joined = "\n".join(errors)
    for symbol in (
        "createTrackInternal",
        "benchmarkJson",
        "loadPersistedModelPacks",
        "onCloudConsentWithdrawn",
        "syncCardCache",
        "forceMomentsReload",
    ):
        assert symbol in joined, f"Seam 1 guardrail missed internal call to {symbol}: {errors}"


def test_seam1_guardrail_fails_closed_on_missing_dirs_or_zero_symbols(tmp_path: Path) -> None:
    guardrails = _load_guardrails()

    # Case 1: Empty repo -> missing module files and missing test dirs
    missing_errors: list[str] = []
    guardrails.check_seam1_no_internal_core_test_calls(missing_errors, repo_root=tmp_path)
    assert any("AskSession.kt" in err for err in missing_errors)
    assert any("ModelPacksModule.kt" in err for err in missing_errors)

    # Case 2: All 6 files exist but declare zero internal symbols -> must fail closed (never no-op)
    zero_sym_root = tmp_path / "zero_syms"
    _seed_core_module_files(
        zero_sym_root,
        {
            "WordwayCore.kt": "class WordwayCore\n",
            "LearnerModule.kt": "class LearnerModule\n",
            "ModelPacksModule.kt": "class ModelPacksModule\n",
            "AskSession.kt": "class AskSession\n",
            "CardsModule.kt": "class CardsModule\n",
            "MomentsModule.kt": "class MomentsModule\n",
        },
    )
    (zero_sym_root / "mobile/shared/src/commonTest/kotlin").mkdir(parents=True)
    (zero_sym_root / "mobile/shared/src/commonTest/kotlin/A_Test.kt").write_text(
        "class ATest\n", encoding="utf-8"
    )
    (zero_sym_root / "mobile/shared/src/jvmTest/kotlin").mkdir(parents=True)
    (zero_sym_root / "mobile/shared/src/jvmTest/kotlin/B_Test.kt").write_text(
        "class BTest\n", encoding="utf-8"
    )
    zero_errors: list[str] = []
    guardrails.check_seam1_no_internal_core_test_calls(zero_errors, repo_root=zero_sym_root)
    assert any("0 internal" in err for err in zero_errors), zero_errors

    # Case 3: Missing jvmTest dir -> must fail closed
    no_tests_root = tmp_path / "no_tests"
    _seed_core_module_files(
        no_tests_root,
        {
            "WordwayCore.kt": "class WordwayCore\n",
            "LearnerModule.kt": "class LearnerModule { internal fun refresh() {} }\n",
            "ModelPacksModule.kt": "class ModelPacksModule\n",
            "AskSession.kt": "class AskSession\n",
            "CardsModule.kt": "class CardsModule\n",
            "MomentsModule.kt": "class MomentsModule\n",
        },
    )
    no_test_errors: list[str] = []
    guardrails.check_seam1_no_internal_core_test_calls(no_test_errors, repo_root=no_tests_root)
    assert any("commonTest" in err for err in no_test_errors)
    assert any("jvmTest" in err for err in no_test_errors)


def test_glossary_bans_scans_ios_swift_and_fails_closed_on_missing_dirs(tmp_path: Path) -> None:
    guardrails = _load_guardrails()

    # Empty repo -> fails closed on missing scan directories
    missing_errors: list[str] = []
    guardrails.check_glossary_bans(missing_errors, repo_root=tmp_path)
    assert any("mobile/iosApp/WordwayApp" in err for err in missing_errors)
    assert any("server/packages" in err for err in missing_errors)

    # Seed clean files in every required root plus banned identifiers in Swift
    seed_files = {
        "mobile/shared/src/commonMain/Clean.kt": "val processingMode = 1\n",
        "mobile/shared/src/jvmMain/Clean.kt": "val ok = 1\n",
        "mobile/shared/src/androidMain/Clean.kt": "val ok = 1\n",
        "mobile/shared/src/iosMain/Clean.kt": "val ok = 1\n",
        "mobile/androidApp/src/main/Clean.kt": "val ok = 1\n",
        "mobile/iosApp/WordwayApp/BadView.swift": (
            "struct BadView {\n"
            "  let card: Flashcard\n"
            "  let profile: UserProfile\n"
            "  let pair: LanguagePair\n"
            "  let edited: Bool = isUserEdited\n"
            "  let theme: DarkMode\n"
            "  let mode = study_mode\n"
            "}\n"
        ),
        "contracts/schemas/clean.json": '{"type": "object"}\n',
        "contracts/openapi/clean.yaml": "openapi: 3.1.0\n",
        "server/packages/cloud/src/clean.ts": "export const ok = true;\n",
        "inference/src/clean.py": "OK = True\n",
    }
    swift_root = tmp_path / "swift_case"
    for rel, content in seed_files.items():
        path = swift_root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    swift_errors: list[str] = []
    guardrails.check_glossary_bans(swift_errors, repo_root=swift_root)
    joined = "\n".join(swift_errors)
    forbidden_terms = (
        "Flashcard",
        "UserProfile",
        "LanguagePair",
        "isUserEdited",
        "DarkMode",
        "study_mode",
    )
    for forbidden in forbidden_terms:
        assert forbidden in joined, f"Swift GLOSSARY ban missed {forbidden}: {swift_errors}"


def test_single_enum_source_fails_closed_on_missing_or_empty_dir(tmp_path: Path) -> None:
    guardrails = _load_guardrails()

    missing_errors: list[str] = []
    guardrails.check_single_enum_source_in_kmp(missing_errors, repo_root=tmp_path)
    assert len(missing_errors) == 1

    (tmp_path / "mobile/shared/src/commonMain/kotlin").mkdir(parents=True)
    empty_errors: list[str] = []
    guardrails.check_single_enum_source_in_kmp(empty_errors, repo_root=tmp_path)
    assert len(empty_errors) == 1
