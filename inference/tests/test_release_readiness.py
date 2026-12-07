"""Tests validating M6/M7 release-readiness artifacts (PrivacyInfo, compose, wizard, docs)."""

from __future__ import annotations

import importlib.util
import json
import re
import shutil
import struct
import subprocess
import sys
import zlib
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


def _write_minimal_png(path: Path, width: int, height: int, color_type: int = 2) -> None:
    def chunk(tag: bytes, payload: bytes) -> bytes:
        crc = zlib.crc32(tag + payload) & 0xFFFFFFFF
        return struct.pack(">I", len(payload)) + tag + payload + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, color_type, 0, 0, 0)
    idat = zlib.compress(b"\x00" + b"\x00" * (3 if color_type == 2 else 4))
    png_bytes = (
        b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b"")
    )
    path.write_bytes(png_bytes)


def _clone_ios_release_tree(tmp_path: Path) -> Path:
    """Copy only the files inspected by check_ios_bundle_and_store_metadata into tmp_path."""
    rel_paths = [
        "mobile/iosApp/project.yml",
        "mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy",
        "mobile/iosApp/WordwayApp/WordwayMomentWidget.swift",
        "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift",
        "mobile/iosApp/WordwayApp/WordwayAskTabView.swift",
        "mobile/iosApp/WordwayApp/WordwayLivingKit.swift",
        "mobile/iosApp/WordwayApp/IosPlatformAdapters.swift",
        "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt",
        "mobile/androidApp/build.gradle.kts",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt",
        "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
        "docs/release/app-store-review-notes.md",
        "docs/release/google-play-data-safety.md",
        "docs/release/third-party-licenses.md",
        "docs/release/v1.0-launch-runbook.md",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        if src.is_file():
            dst = tmp_path / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dst)

    for rel_dir in (
        "mobile/iosApp/WordwayApp/Fonts",
        "mobile/iosApp/WordwayApp/Assets",
        "mobile/iosApp/WordwayApp/Assets.xcassets",
    ):
        src_dir = REPO_ROOT / rel_dir
        if src_dir.is_dir():
            shutil.copytree(src_dir, tmp_path / rel_dir)

    return tmp_path


def test_ios_bundle_and_store_metadata_passes_repo() -> None:
    verifier = _load_verifier()
    errors = verifier.check_ios_bundle_and_store_metadata(REPO_ROOT)
    assert errors == []


def test_ios_bundle_and_store_metadata_fails_closed_on_missing_tree(tmp_path: Path) -> None:
    verifier = _load_verifier()
    errors = verifier.check_ios_bundle_and_store_metadata(tmp_path)
    assert any("project.yml" in err for err in errors)
    assert any("AppIcon.appiconset" in err for err in errors)
    assert any("WordwayMomentWidget.swift" in err for err in errors)


def test_ios_bundle_and_store_metadata_rejects_regressions(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_ios_release_tree(tmp_path)

    # 1. Non-1024 or RGBA AppIcon rejected
    icon_dir = root / "mobile/iosApp/WordwayApp/Assets.xcassets/AppIcon.appiconset"
    icon_dir.mkdir(parents=True, exist_ok=True)
    (icon_dir / "Contents.json").write_text(
        json.dumps(
            {
                "images": [
                    {
                        "filename": "AppIcon-1024.png",
                        "idiom": "universal",
                        "platform": "ios",
                        "size": "1024x1024",
                    }
                ],
                "info": {"author": "xcode", "version": 1},
            }
        ),
        encoding="utf-8",
    )
    _write_minimal_png(icon_dir / "AppIcon-1024.png", width=512, height=512, color_type=6)

    # 2. Regress project.yml to folder refs, iPad family, missing export compliance, old Xcode
    proj_path = root / "mobile/iosApp/project.yml"
    proj_text = proj_path.read_text(encoding="utf-8")
    proj_text = proj_text.replace('xcodeVersion: "16.2"', 'xcodeVersion: "15.4"')
    proj_text = proj_text.replace('TARGETED_DEVICE_FAMILY: "1"', 'TARGETED_DEVICE_FAMILY: "1,2"')
    proj_text = proj_text.replace(
        "ITSAppUsesNonExemptEncryption: false",
        "ITSAppUsesNonExemptEncryption: true",
    )
    proj_text = proj_text.replace("type: group", "type: folder")
    proj_path.write_text(proj_text, encoding="utf-8")

    # 3. Regress WordwayCheckboxRow to invalid isChecked:
    moments_swift = root / "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift"
    moments_swift.write_text(
        moments_swift.read_text(encoding="utf-8").replace(
            "checked: $attested16Plus",
            "isChecked: $attested16Plus",
        ),
        encoding="utf-8",
    )

    # 4. Regress widget containerBackground and phonetic separator
    widget_swift = root / "mobile/iosApp/WordwayApp/WordwayMomentWidget.swift"
    widget_swift.write_text(
        'struct WordwayMomentWidgetView { let s = "\\(payload.sense) • \\(payload.phonetic)" }',
        encoding="utf-8",
    )

    # 5. Regress PrivacyInfo.xcprivacy removing NSPrivacyCollectedDataTypeName
    plist_path = root / "mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy"
    plist_path.write_text(
        plist_path.read_text(encoding="utf-8").replace(
            "NSPrivacyCollectedDataTypeName",
            "NSPrivacyRemoved",
        ),
        encoding="utf-8",
    )

    # 6. Regress Cloud consent gate on iOS & Android
    ask_swift = root / "mobile/iosApp/WordwayApp/WordwayAskTabView.swift"
    ask_swift.write_text(
        "func cloudFallbackOnboardingButton() { recordConsent(x) }",
        encoding="utf-8",
    )
    ask_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
    ask_kt.write_text(
        "private fun FirstRunOfflineModelOnboardingCard() { recordConsent(x) }",
        encoding="utf-8",
    )

    # 7. Regress Release Moments lock on Android & iOS
    gradle_path = root / "mobile/androidApp/build.gradle.kts"
    gradle_path.write_text(
        gradle_path.read_text(encoding="utf-8").replace(
            'buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", "false")',
            'buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", "true")',
        ),
        encoding="utf-8",
    )
    adapters_swift = root / "mobile/iosApp/WordwayApp/IosPlatformAdapters.swift"
    adapters_swift.write_text(
        "static func isMomentsFeatureEnabled() -> Bool {\n"
        "    resolveConfigValue()\n"
        "    #if DEBUG\n"
        "    return true\n"
        "    #else\n"
        "    return false\n"
        "    #endif\n"
        "}\n",
        encoding="utf-8",
    )

    # 8. Regress iOS notice adding Android-only SDK & Android notice missing MagicTouch
    ios_notice = root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    ios_notice.write_text(
        ios_notice.read_text(encoding="utf-8") + "\ncom.google.mlkit:face-detection\n",
        encoding="utf-8",
    )
    android_notice = root / "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    android_notice.write_text("Minimal notice without MediaPipe", encoding="utf-8")

    # 9. Regress docs: FCM row, stale Ktor, stale queue symbol
    data_safety = root / "docs/release/google-play-data-safety.md"
    data_safety.write_text(
        data_safety.read_text(encoding="utf-8")
        + "\n| **Device or other IDs** | FCM Push Token | Yes |\n",
        encoding="utf-8",
    )
    licenses_doc = root / "docs/release/third-party-licenses.md"
    licenses_doc.write_text("Kotlin Multiplatform, Ktor", encoding="utf-8")
    runbook_doc = root / "docs/release/v1.0-launch-runbook.md"
    runbook_doc.write_text("draining mediaHardDeleteQueue", encoding="utf-8")

    errors = verifier.check_ios_bundle_and_store_metadata(root)
    assert any("1024x1024 PNG" in err for err in errors)
    assert any("opaque RGB PNG" in err for err in errors)
    assert any("xcodeVersion" in err for err in errors)
    assert any("TARGETED_DEVICE_FAMILY" in err for err in errors)
    assert any("ITSAppUsesNonExemptEncryption" in err for err in errors)
    assert any("WordwayApp/Fonts must use flat" in err for err in errors)
    assert any("WordwayApp/Assets must use flat" in err for err in errors)
    assert any("isChecked:" in err for err in errors)
    assert any(".containerBackground" in err for err in errors)
    assert any("payload.phonetic" in err for err in errors)
    assert any("NSPrivacyCollectedDataTypeName" in err for err in errors)
    assert any("cloudFallbackOnboardingButton" in err for err in errors)
    assert any("FirstRunOfflineModelOnboardingCard" in err for err in errors)
    assert any("build.gradle.kts release buildType" in err for err in errors)
    assert any("isMomentsFeatureEnabled" in err for err in errors)
    assert any("com.google.mlkit:face-detection" in err for err in errors)
    assert any("Android THIRD_PARTY_NOTICE.txt" in err for err in errors)
    assert any("FCM Push Token" in err for err in errors)
    assert any("stale Ktor" in err for err in errors)
    assert any("drainMediaHardDeleteQueue()" in err for err in errors)
