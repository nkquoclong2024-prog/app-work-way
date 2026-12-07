#!/usr/bin/env python3
"""Deterministic Wordway domain & contract guardrails.

Enforces mechanical invariants that linters alone cannot express:
1. Cross-stack enum parity across KMP GlossaryTypes.kt, OpenAPI specs,
   TypeScript @wordway/contracts types.ts, Python inference contracts.py,
   and SQLDelight CHECK constraints.
2. GLOSSARY.md mechanical bans (_Avoid_ identifiers, non-ProcessingMode "*Mode"
   names, and WordCheck strictly excluded from Band) across KMP, Android, iOS
   Swift, contracts, TypeScript server, and Python inference.
3. Single canonical enum source of truth inside mobile/shared (GlossaryTypes.kt).
4. Seam 1 discipline: no *Test.kt file calls internal functions/properties on
   WordwayCore or its 5 scoped core modules (fail closed on missing paths).
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent.parent
GLOSSARY_KT_REL = (
    "mobile/shared/src/commonMain/kotlin/com/wordway/shared/contracts/GlossaryTypes.kt"
)
TS_TYPES_REL = "server/packages/contracts/src/types.ts"
PY_CONTRACTS_REL = "inference/src/wordway_inference/contracts.py"
CLOUD_OPENAPI_REL = "contracts/openapi/cloud-v1.yaml"
MOMENTS_OPENAPI_REL = "contracts/openapi/moments-v1.yaml"
SQL_DIR_REL = "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db"
WORDWAY_CORE_KT_REL = "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/WordwayCore.kt"

CORE_PUBLIC_MODULE_FILES = (
    WORDWAY_CORE_KT_REL,
    "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/LearnerModule.kt",
    "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ModelPacksModule.kt",
    "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ask/AskSession.kt",
    "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/CardsModule.kt",
    "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/MomentsModule.kt",
)

GLOSSARY_KT = ROOT / GLOSSARY_KT_REL
TS_TYPES = ROOT / TS_TYPES_REL
PY_CONTRACTS = ROOT / PY_CONTRACTS_REL
CLOUD_OPENAPI = ROOT / CLOUD_OPENAPI_REL
MOMENTS_OPENAPI = ROOT / MOMENTS_OPENAPI_REL
SQL_DIR = ROOT / SQL_DIR_REL
WORDWAY_CORE_KT = ROOT / WORDWAY_CORE_KT_REL

CANONICAL_ENUMS = (
    "LanguageCode",
    "TargetLanguageCode",
    "ProcessingMode",
    "DeviceTier",
    "Level",
    "Difficulty",
    "Mastery",
    "RecallSource",
    "Band",
    "PartOfSpeech",
    "PhonemeErrorType",
    "ModelPackTier",
    "CardOrigin",
)


def parse_kotlin_enums(path: Path) -> dict[str, list[str]]:
    text = path.read_text(encoding="utf-8")
    enums: dict[str, list[str]] = {}
    pattern = re.compile(
        r"enum\s+class\s+(\w+)(?:\([^)]*\))?\s*\{(.*?)^\}",
        re.MULTILINE | re.DOTALL,
    )
    for match in pattern.finditer(text):
        name, body = match.group(1), match.group(2)
        serials = re.findall(r'@SerialName\("([^"]+)"\)', body)
        if serials:
            enums[name] = serials
    return enums


def parse_ts_unions(path: Path) -> dict[str, list[str]]:
    text = path.read_text(encoding="utf-8")
    unions: dict[str, list[str]] = {}
    pattern = re.compile(r"export\s+type\s+(\w+)\s*=\s*([^;]+);", re.MULTILINE)
    for match in pattern.finditer(text):
        name, rhs = match.group(1), match.group(2)
        if '"' in rhs:
            values = re.findall(r'"([^"]+)"', rhs)
            if values:
                unions[name] = values
    return unions


def parse_python_literals(path: Path) -> dict[str, list[str]]:
    text = path.read_text(encoding="utf-8")
    literals: dict[str, list[str]] = {}
    pattern = re.compile(
        r"^(\w+)\s*=\s*Literal\[(.*?)\]", re.MULTILINE | re.DOTALL
    )
    for match in pattern.finditer(text):
        name, body = match.group(1), match.group(2)
        values = re.findall(r'"([^"]+)"', body)
        if values:
            literals[name] = values
    return literals


def parse_openapi_enums(path: Path) -> dict[str, list[str]]:
    doc = yaml.safe_load(path.read_text(encoding="utf-8"))
    schemas = doc.get("components", {}).get("schemas", {})
    result: dict[str, list[str]] = {}
    for name, schema in schemas.items():
        if isinstance(schema, dict) and isinstance(schema.get("enum"), list):
            result[name] = [v for v in schema["enum"] if v is not None]
    return result


def parse_sqldelight_check_in(path: Path, column: str) -> list[str]:
    text = path.read_text(encoding="utf-8")
    pattern = re.compile(
        rf"\b{re.escape(column)}\s+IN\s*\(([^)]+)\)", re.IGNORECASE | re.DOTALL
    )
    match = pattern.search(text)
    if not match:
        return []
    return re.findall(r"'([^']+)'", match.group(1))


def check_enum_parity(errors: list[str], repo_root: Path = ROOT) -> None:
    glossary_kt = repo_root / GLOSSARY_KT_REL
    ts_types = repo_root / TS_TYPES_REL
    py_contracts = repo_root / PY_CONTRACTS_REL
    cloud_openapi = repo_root / CLOUD_OPENAPI_REL
    moments_openapi = repo_root / MOMENTS_OPENAPI_REL
    sql_dir = repo_root / SQL_DIR_REL

    missing = [
        rel
        for rel, p in (
            (GLOSSARY_KT_REL, glossary_kt),
            (TS_TYPES_REL, ts_types),
            (PY_CONTRACTS_REL, py_contracts),
            (CLOUD_OPENAPI_REL, cloud_openapi),
            (MOMENTS_OPENAPI_REL, moments_openapi),
        )
        if not p.is_file()
    ]
    if missing:
        for rel in missing:
            errors.append(f"[enum-parity] Missing required contract source file: {rel}")
        return

    kt_enums = parse_kotlin_enums(glossary_kt)
    ts_unions = parse_ts_unions(ts_types)
    py_literals = parse_python_literals(py_contracts)
    cloud_enums = parse_openapi_enums(cloud_openapi)
    moments_enums = parse_openapi_enums(moments_openapi)

    for name in CANONICAL_ENUMS:
        if name not in kt_enums:
            errors.append(f"[enum-parity] Missing `{name}` in GlossaryTypes.kt")
            continue
        expected = kt_enums[name]
        if ts_unions.get(name) != expected:
            errors.append(
                f"[enum-parity] TS types.ts `{name}`={ts_unions.get(name)} "
                f"!= Kotlin GlossaryTypes `{expected}`"
            )
        if py_literals.get(name) != expected:
            errors.append(
                f"[enum-parity] Python contracts.py `{name}`={py_literals.get(name)} "
                f"!= Kotlin GlossaryTypes `{expected}`"
            )
        if name in cloud_enums and cloud_enums[name] != expected:
            errors.append(
                f"[enum-parity] cloud-v1.yaml `{name}`={cloud_enums[name]} "
                f"!= Kotlin GlossaryTypes `{expected}`"
            )
        if name in moments_enums and moments_enums[name] != expected:
            errors.append(
                f"[enum-parity] moments-v1.yaml `{name}`={moments_enums[name]} "
                f"!= Kotlin GlossaryTypes `{expected}`"
            )

    sql_checks: list[tuple[str, str, str, bool]] = [
        ("LearnerProfile.sq", "processing_mode", "ProcessingMode", False),
        ("LearnerProfile.sq", "device_tier", "DeviceTier", False),
        ("Tracks.sq", "target_language", "TargetLanguageCode", False),
        ("Tracks.sq", "level", "Level", False),
        ("ModelPacks.sq", "tier", "ModelPackTier", False),
        ("ModelPacks.sq", "target_language", "TargetLanguageCode", False),
        ("Cards.sq", "part_of_speech", "PartOfSpeech", True),
        ("Cards.sq", "difficulty", "Difficulty", False),
        ("Cards.sq", "origin", "CardOrigin", False),
        ("Cards.sq", "mastery", "Mastery", False),
        ("Recalls.sq", "source", "RecallSource", False),
        ("Recalls.sq", "prev_mastery", "Mastery", False),
        ("Recalls.sq", "next_mastery", "Mastery", False),
        ("PronunciationAttempts.sq", "band", "Band", False),
    ]
    for filename, column, enum_name, uppercase_sql in sql_checks:
        sql_path = sql_dir / filename
        if not sql_path.is_file():
            errors.append(f"[enum-parity] Missing SQLDelight schema file: {SQL_DIR_REL}/{filename}")
            continue
        actual = parse_sqldelight_check_in(sql_path, column)
        expected = kt_enums.get(enum_name, [])
        compare_expected = [v.upper() for v in expected] if uppercase_sql else expected
        if actual != compare_expected:
            errors.append(
                f"[enum-parity] {filename} `{column}` CHECK={actual} "
                f"!= canonical `{enum_name}` {compare_expected}"
            )


def check_single_enum_source_in_kmp(errors: list[str], repo_root: Path = ROOT) -> None:
    common_main = repo_root / "mobile/shared/src/commonMain/kotlin"
    glossary_kt = repo_root / GLOSSARY_KT_REL
    if not common_main.is_dir():
        errors.append(
            "[single-enum-source] Expected KMP source directory missing: "
            "mobile/shared/src/commonMain/kotlin"
        )
        return

    kt_files = sorted(common_main.rglob("*.kt"))
    if not kt_files:
        errors.append(
            "[single-enum-source] Expected KMP source directory contains 0 .kt files: "
            "mobile/shared/src/commonMain/kotlin"
        )
        return

    banned_decl = re.compile(
        r"\benum\s+class\s+("
        + "|".join([*CANONICAL_ENUMS, "TargetLanguage"])
        + r")\b"
    )
    for kt_file in kt_files:
        if kt_file.resolve() == glossary_kt.resolve():
            continue
        text = kt_file.read_text(encoding="utf-8")
        for m in banned_decl.finditer(text):
            rel = kt_file.relative_to(repo_root)
            errors.append(
                f"[single-enum-source] Duplicate `enum class {m.group(1)}` in {rel}; "
                "import or typealias from com.wordway.shared.contracts.GlossaryTypes"
            )


def check_glossary_bans(errors: list[str], repo_root: Path = ROOT) -> None:
    server_packages_root = repo_root / "server/packages"
    server_src_dirs = (
        sorted(p for p in server_packages_root.glob("*/src") if p.is_dir())
        if server_packages_root.is_dir()
        else []
    )
    if not server_src_dirs:
        errors.append(
            "[glossary-ban] Expected server/packages/*/src directories missing or empty"
        )

    scan_roots = [
        repo_root / "mobile/shared/src/commonMain",
        repo_root / "mobile/shared/src/jvmMain",
        repo_root / "mobile/shared/src/androidMain",
        repo_root / "mobile/shared/src/iosMain",
        repo_root / "mobile/androidApp/src/main",
        repo_root / "mobile/iosApp/WordwayApp",
        repo_root / "contracts/schemas",
        repo_root / "contracts/openapi",
        *server_src_dirs,
        repo_root / "inference/src",
    ]
    allowed_exts = {".kt", ".sq", ".swift", ".ts", ".py", ".yaml", ".yml", ".json"}
    banned_literals = [
        (
            re.compile(r"\b(?:LanguagePair|languagePair|language_pair)\b"),
            "Use Track languages (GLOSSARY avoids LanguagePair)",
        ),
        (
            re.compile(r"\b(?:UserProfile|AccountProfile|user_profile)\b"),
            "Use Account / AccountSummary (GLOSSARY avoids UserProfile)",
        ),
        (
            re.compile(r"\b(?:Flashcard|VocabularyItem)\b"),
            "Use Card (GLOSSARY avoids Flashcard/VocabularyItem)",
        ),
        (
            re.compile(r"\b(?:is_user_edited|isUserEdited)\b"),
            "Use is_learner_edited / isLearnerEdited (GLOSSARY avoids User)",
        ),
        (
            re.compile(r"\bWORD_CHECK_(?:PASS|FAIL)\b"),
            "WordCheck never produces a Band (GLOSSARY.md)",
        ),
    ]
    # Only ProcessingMode may use "*Mode" / "*_mode" in domain/contract/inference identifiers
    non_processing_camel_mode = re.compile(r"\b([A-Z][A-Za-z0-9]*Mode)\b")
    non_processing_snake_mode = re.compile(r"\b([a-z][a-z0-9_]*_mode)\b")
    allowed_camel_modes = {"ProcessingMode"}
    allowed_snake_modes = {"processing_mode", "journal_mode"}

    for base in scan_roots:
        rel_base = base.relative_to(repo_root).as_posix()
        if not base.is_dir():
            errors.append(f"[glossary-ban] Expected scan directory missing: {rel_base}")
            continue
        matched_files = [
            path
            for path in sorted(base.rglob("*"))
            if path.is_file()
            and path.suffix in allowed_exts
            and "node_modules" not in path.parts
            and "build" not in path.parts
            and ".venv" not in path.parts
        ]
        if not matched_files:
            errors.append(
                f"[glossary-ban] Expected scan directory contains 0 source files: {rel_base}"
            )
            continue
        for path in matched_files:
            rel = path.relative_to(repo_root)
            lines = path.read_text(encoding="utf-8").splitlines()
            for lineno, line in enumerate(lines, start=1):
                for pat, reason in banned_literals:
                    if pat.search(line):
                        errors.append(
                            f"[glossary-ban] {rel}:{lineno}: {reason} -> `{line.strip()}`"
                        )
                for m in non_processing_camel_mode.finditer(line):
                    if m.group(1) not in allowed_camel_modes:
                        errors.append(
                            f"[glossary-ban] {rel}:{lineno}: `{m.group(1)}` "
                            "violates ProcessingMode-only 'mode' rule"
                        )
                for m in non_processing_snake_mode.finditer(line):
                    if m.group(1) not in allowed_snake_modes:
                        errors.append(
                            f"[glossary-ban] {rel}:{lineno}: `{m.group(1)}` "
                            "violates ProcessingMode-only 'mode' rule"
                        )


def check_seam1_no_internal_core_test_calls(errors: list[str], repo_root: Path = ROOT) -> None:
    internal_fun_owners: dict[str, set[str]] = {}
    internal_prop_owners: dict[str, set[str]] = {}
    fun_decl = re.compile(
        r"\binternal\s+(?:suspend\s+)?fun\s+(?:[A-Za-z0-9_<>.,\s]+\.)?(\w+)\s*\("
    )
    prop_decl = re.compile(
        r"\binternal\s+(?:val|var)\s+(?:[A-Za-z0-9_<>.,\s]+\.)?(\w+)\b"
    )

    missing_modules = False
    for rel_module in CORE_PUBLIC_MODULE_FILES:
        module_path = repo_root / rel_module
        if not module_path.is_file():
            missing_modules = True
            errors.append(
                f"[seam1-boundary] Missing expected WordwayCore module file: {rel_module}"
            )
            continue
        module_name = module_path.stem
        text = module_path.read_text(encoding="utf-8")
        for sym in fun_decl.findall(text):
            internal_fun_owners.setdefault(sym, set()).add(module_name)
        for sym in prop_decl.findall(text):
            internal_prop_owners.setdefault(sym, set()).add(module_name)

    if not internal_fun_owners and not internal_prop_owners:
        if not missing_modules:
            errors.append(
                "[seam1-boundary] Found 0 internal functions/properties across WordwayCore "
                "modules; guardrail parser may be stale (fail-closed)"
            )
        return

    test_dirs = (
        repo_root / "mobile/shared/src/commonTest",
        repo_root / "mobile/shared/src/jvmTest",
    )
    fun_pat = (
        re.compile(
            r"\.(" + "|".join(re.escape(f) for f in sorted(internal_fun_owners)) + r")\s*[\(\{]"
        )
        if internal_fun_owners
        else None
    )
    prop_pat = (
        re.compile(
            r"\.(" + "|".join(re.escape(p) for p in sorted(internal_prop_owners)) + r")\b"
        )
        if internal_prop_owners
        else None
    )

    for test_dir in test_dirs:
        rel_dir = test_dir.relative_to(repo_root).as_posix()
        if not test_dir.is_dir():
            errors.append(f"[seam1-boundary] Expected KMP test directory missing: {rel_dir}")
            continue
        test_files = sorted(test_dir.rglob("*Test.kt"))
        if not test_files:
            errors.append(
                f"[seam1-boundary] Expected KMP test directory contains 0 *Test.kt files: {rel_dir}"
            )
            continue
        for kt_file in test_files:
            rel = kt_file.relative_to(repo_root)
            file_lines = kt_file.read_text(encoding="utf-8").splitlines()
            for lineno, line in enumerate(file_lines, start=1):
                if fun_pat:
                    for m in fun_pat.finditer(line):
                        sym = m.group(1)
                        owners = "/".join(sorted(internal_fun_owners[sym]))
                        errors.append(
                            f"[seam1-boundary] {rel}:{lineno}: test calls internal "
                            f"{owners}.{sym}(); drive Seam 1 tests through public APIs"
                        )
                if prop_pat:
                    for m in prop_pat.finditer(line):
                        sym = m.group(1)
                        owners = "/".join(sorted(internal_prop_owners[sym]))
                        errors.append(
                            f"[seam1-boundary] {rel}:{lineno}: test accesses internal "
                            f"{owners}.{sym}; drive Seam 1 tests through public APIs"
                        )


def run_all_checks(repo_root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    check_enum_parity(errors, repo_root=repo_root)
    check_single_enum_source_in_kmp(errors, repo_root=repo_root)
    check_glossary_bans(errors, repo_root=repo_root)
    check_seam1_no_internal_core_test_calls(errors, repo_root=repo_root)
    return errors


def main() -> int:
    errors = run_all_checks(ROOT)
    if errors:
        print("Domain & contract guardrail violations found:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(
        f"Domain guardrails passed: {len(CANONICAL_ENUMS)} canonical enums aligned across "
        "KMP/OpenAPI/TS/Python/SQLDelight, GLOSSARY bans clean (incl. iOS Swift), "
        "Seam 1 public-API boundary intact across all 6 core modules."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
