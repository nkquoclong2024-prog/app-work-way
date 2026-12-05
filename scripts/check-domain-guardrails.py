#!/usr/bin/env python3
"""Deterministic Wordway domain & contract guardrails.

Enforces mechanical invariants that linters alone cannot express:
1. Cross-stack enum parity across KMP GlossaryTypes.kt, OpenAPI specs,
   TypeScript @wordway/contracts types.ts, Python inference contracts.py,
   and SQLDelight CHECK constraints.
2. GLOSSARY.md mechanical bans (_Avoid_ identifiers, non-ProcessingMode "*Mode"
   names, and WordCheck strictly excluded from Band).
3. Single canonical enum source of truth inside mobile/shared (GlossaryTypes.kt).
4. Seam 1 discipline: no *Test.kt file calls internal functions on WordwayCore.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent.parent
GLOSSARY_KT = (
    ROOT
    / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/contracts/GlossaryTypes.kt"
)
TS_TYPES = ROOT / "server/packages/contracts/src/types.ts"
PY_CONTRACTS = ROOT / "inference/src/wordway_inference/contracts.py"
CLOUD_OPENAPI = ROOT / "contracts/openapi/cloud-v1.yaml"
MOMENTS_OPENAPI = ROOT / "contracts/openapi/moments-v1.yaml"
SQL_DIR = ROOT / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db"
WORDWAY_CORE_KT = (
    ROOT / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/WordwayCore.kt"
)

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


def check_enum_parity(errors: list[str]) -> None:
    kt_enums = parse_kotlin_enums(GLOSSARY_KT)
    ts_unions = parse_ts_unions(TS_TYPES)
    py_literals = parse_python_literals(PY_CONTRACTS)
    cloud_enums = parse_openapi_enums(CLOUD_OPENAPI)
    moments_enums = parse_openapi_enums(MOMENTS_OPENAPI)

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
        sql_path = SQL_DIR / filename
        actual = parse_sqldelight_check_in(sql_path, column)
        expected = kt_enums.get(enum_name, [])
        compare_expected = [v.upper() for v in expected] if uppercase_sql else expected
        if actual != compare_expected:
            errors.append(
                f"[enum-parity] {filename} `{column}` CHECK={actual} "
                f"!= canonical `{enum_name}` {compare_expected}"
            )


def check_single_enum_source_in_kmp(errors: list[str]) -> None:
    common_main = ROOT / "mobile/shared/src/commonMain/kotlin"
    banned_decl = re.compile(
        r"\benum\s+class\s+("
        + "|".join(list(CANONICAL_ENUMS) + ["TargetLanguage"])
        + r")\b"
    )
    for kt_file in sorted(common_main.rglob("*.kt")):
        if kt_file.resolve() == GLOSSARY_KT.resolve():
            continue
        text = kt_file.read_text(encoding="utf-8")
        for m in banned_decl.finditer(text):
            rel = kt_file.relative_to(ROOT)
            errors.append(
                f"[single-enum-source] Duplicate `enum class {m.group(1)}` in {rel}; "
                "import or typealias from com.wordway.shared.contracts.GlossaryTypes"
            )


def check_glossary_bans(errors: list[str]) -> None:
    scan_roots = [
        ROOT / "mobile/shared/src/commonMain",
        ROOT / "mobile/shared/src/jvmMain",
        ROOT / "mobile/shared/src/androidMain",
        ROOT / "mobile/shared/src/iosMain",
        ROOT / "mobile/androidApp/src/main",
        ROOT / "contracts/schemas",
        ROOT / "contracts/openapi",
        *(sorted((ROOT / "server/packages").glob("*/src"))),
        ROOT / "inference/src",
    ]
    allowed_exts = {".kt", ".sq", ".ts", ".py", ".yaml", ".yml", ".json"}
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
        if not base.exists():
            continue
        for path in sorted(base.rglob("*")):
            if not path.is_file() or path.suffix not in allowed_exts:
                continue
            if "node_modules" in path.parts or "build" in path.parts or ".venv" in path.parts:
                continue
            rel = path.relative_to(ROOT)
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


def check_seam1_no_internal_core_test_calls(errors: list[str]) -> None:
    core_text = WORDWAY_CORE_KT.read_text(encoding="utf-8")
    internal_funs = re.findall(r"\binternal\s+(?:suspend\s+)?fun\s+(\w+)\s*\(", core_text)
    internal_props = re.findall(r"\binternal\s+(?:val|var)\s+(\w+)\b", core_text)
    if not internal_funs and not internal_props:
        return
    test_dirs = [
        ROOT / "mobile/shared/src/commonTest",
        ROOT / "mobile/shared/src/jvmTest",
    ]
    fun_pat = (
        re.compile(r"\.(" + "|".join(re.escape(f) for f in internal_funs) + r")\s*[\(\{]")
        if internal_funs
        else None
    )
    prop_pat = (
        re.compile(r"\.(" + "|".join(re.escape(p) for p in internal_props) + r")\b")
        if internal_props
        else None
    )
    for test_dir in test_dirs:
        if not test_dir.exists():
            continue
        for kt_file in sorted(test_dir.rglob("*Test.kt")):
            rel = kt_file.relative_to(ROOT)
            file_lines = kt_file.read_text(encoding="utf-8").splitlines()
            for lineno, line in enumerate(file_lines, start=1):
                if fun_pat:
                    m = fun_pat.search(line)
                    if m:
                        errors.append(
                            f"[seam1-boundary] {rel}:{lineno}: test calls internal "
                            f"WordwayCore.{m.group(1)}(); drive Seam 1 tests through public APIs"
                        )
                if prop_pat:
                    m = prop_pat.search(line)
                    if m:
                        errors.append(
                            f"[seam1-boundary] {rel}:{lineno}: test accesses internal "
                            f"WordwayCore.{m.group(1)}; drive Seam 1 tests through public APIs"
                        )


def main() -> int:
    errors: list[str] = []
    check_enum_parity(errors)
    check_single_enum_source_in_kmp(errors)
    check_glossary_bans(errors)
    check_seam1_no_internal_core_test_calls(errors)

    if errors:
        print("Domain & contract guardrail violations found:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(
        f"Domain guardrails passed: {len(CANONICAL_ENUMS)} canonical enums aligned across "
        "KMP/OpenAPI/TS/Python/SQLDelight, GLOSSARY bans clean, Seam 1 public-API boundary intact."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
