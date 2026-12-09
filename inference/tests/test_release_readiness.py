"""Tests validating M6/M7 release-readiness artifacts (PrivacyInfo, compose, wizard, docs)."""

from __future__ import annotations

import importlib.util
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import zlib
from pathlib import Path
from types import ModuleType

import yaml

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT_PATH = REPO_ROOT / "scripts" / "verify-release-readiness.py"
CLEAN_SUBPROCESS_ENV = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "LC_ALL": "C"}


def _load_verifier() -> ModuleType:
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
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )
    assert syntax.returncode == 0, syntax.stderr

    # Default ENV_FILE must be .env.production (never silently overwriting local .env)
    assert 'ENV_FILE="${ENV_FILE:-.env}"' not in wizard_text
    assert 'ENV_FILE="${ENV_FILE:-.env.production}"' in wizard_text
    assert "trap " in wizard_text and "EXIT" in wizard_text and "TERM" in wizard_text
    assert "Replace the example below" not in wizard_text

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
    ):
        assert ios_key in written_keys
        assert f"set_secret {ios_key}" in wizard_text

    assert "APPLE_API_KEY_P8_PATH" in written_keys
    assert "set_secret APPLE_API_KEY_P8_PATH" not in wizard_text
    assert "set_secret APPLE_API_KEY_P8_BASE64" in wizard_text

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
    """Copy only the files inspected by verify_ios_store_metadata into tmp_path."""
    rel_paths = [
        "mobile/iosApp/project.yml",
        "mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy",
        "mobile/iosApp/WordwayApp/WordwayMomentWidget.swift",
        "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift",
        "mobile/iosApp/WordwayApp/WordwayAskTabView.swift",
        "mobile/iosApp/WordwayApp/WordwayLivingKit.swift",
        "mobile/iosApp/WordwayApp/IosPlatformAdapters.swift",
        "mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift",
        "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt",
        "mobile/androidApp/build.gradle.kts",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/MomentsReleaseGate.kt",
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
    errors = verifier.verify_ios_store_metadata(REPO_ROOT)
    assert errors == []


def test_ios_bundle_and_store_metadata_fails_closed_on_missing_tree(tmp_path: Path) -> None:
    verifier = _load_verifier()
    errors = verifier.verify_ios_store_metadata(tmp_path)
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

    # 3. Regress widget containerBackground and phonetic separator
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

    # 7. Regress Release Moments gate on Android & iOS (blindly returning true must fail)
    gradle_path = root / "mobile/androidApp/build.gradle.kts"
    gradle_path.write_text(
        gradle_path.read_text(encoding="utf-8").replace(
            'buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", releaseEnableMoments.toString())',
            'buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", "true")',
        ),
        encoding="utf-8",
    )
    adapters_swift = root / "mobile/iosApp/WordwayApp/IosPlatformAdapters.swift"
    adapters_swift.write_text(
        "static func isMomentsFeatureEnabled() -> Bool {\n"
        "    #if DEBUG\n"
        "    return true\n"
        "    #else\n"
        "    return true\n"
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

    errors = verifier.verify_ios_store_metadata(root)
    assert any("1024x1024 PNG" in err for err in errors)
    assert any("opaque RGB PNG" in err for err in errors)
    assert any("xcodeVersion" in err for err in errors)
    assert any("TARGETED_DEVICE_FAMILY" in err for err in errors)
    assert any("ITSAppUsesNonExemptEncryption" in err for err in errors)
    assert any("WordwayApp/Fonts must use flat" in err for err in errors)
    assert any("WordwayApp/Assets must use flat" in err for err in errors)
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


def test_moments_release_gate_rejects_bypasses_and_ios_spm_dependencies(tmp_path: Path) -> None:
    verifier = _load_verifier()

    # Case 1: Bypassing MomentsReleaseGate, MainActivity wiring, and Gradle config validation
    android_root = _clone_ios_release_tree(tmp_path / "android_bypass")
    gate_kt = (
        android_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/MomentsReleaseGate.kt"
    )
    gate_kt.write_text(
        "object MomentsReleaseGate {\n"
        "    fun isMomentsFeatureEnabled(\n"
        "        flagEnabled: Boolean,\n"
        "        isDebugBuild: Boolean,\n"
        "        momentsBaseUrl: String,\n"
        "        googleWebClientId: String,\n"
        "    ): Boolean = true\n"
        "}\n",
        encoding="utf-8",
    )
    main_kt = android_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
    main_kt.write_text(
        main_kt.read_text(encoding="utf-8").replace(
            "MomentsReleaseGate.isMomentsFeatureEnabled(",
            "bypassedGate(",
        ),
        encoding="utf-8",
    )
    gradle_kt = android_root / "mobile/androidApp/build.gradle.kts"
    gradle_kt.write_text(
        gradle_kt.read_text(encoding="utf-8").replace(
            "val releaseEnableMoments = releaseMomentsRequested && releaseMomentsConfigValid",
            "val releaseEnableMoments = releaseMomentsRequested",
        ),
        encoding="utf-8",
    )
    android_errors = verifier.verify_ios_store_metadata(android_root)
    assert any("MomentsReleaseGate" in err for err in android_errors), android_errors
    assert any("MainActivity.kt" in err for err in android_errors), android_errors
    assert any("releaseMomentsConfigValid" in err for err in android_errors), android_errors

    # Case 2: Bypassing IosMomentsReleaseGate, dropping WORDWAY_GOOGLE_IOS_CLIENT_ID, adding SPM
    ios_root = _clone_ios_release_tree(tmp_path / "ios_bypass")
    crypto_swift = ios_root / "mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift"
    crypto_text = crypto_swift.read_text(encoding="utf-8").replace(
        "return isValidProductionMomentsUrl(momentsBaseUrl) && isValidGoogleIosClientId(googleIosClientId)",
        "return true",
    )
    crypto_text = crypto_text.replace('|| lower.contains("placeholder")', "")
    crypto_swift.write_text(crypto_text, encoding="utf-8")
    proj_yml = ios_root / "mobile/iosApp/project.yml"
    proj_text = proj_yml.read_text(encoding="utf-8").replace(
        'WORDWAY_GOOGLE_IOS_CLIENT_ID: ""',
        'WORDWAY_REMOVED_CLIENT_ID: ""',
    )
    proj_text += (
        "\npackages:\n  GoogleSignIn:\n    url: https://github.com/google/GoogleSignIn-iOS\n"
    )
    proj_yml.write_text(proj_text, encoding="utf-8")
    ios_errors = verifier.verify_ios_store_metadata(ios_root)
    assert any("IosMomentsReleaseGate" in err for err in ios_errors), ios_errors
    assert any("placeholder" in err for err in ios_errors), ios_errors
    assert any("WORDWAY_GOOGLE_IOS_CLIENT_ID" in err for err in ios_errors), ios_errors
    assert any("SPM" in err or "packages" in err for err in ios_errors), ios_errors

    # Case 3: Missing MomentsReleaseGate.kt and IosMomentsAuthCrypto.swift fail closed
    missing_root = _clone_ios_release_tree(tmp_path / "missing_gates")
    (
        missing_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/MomentsReleaseGate.kt"
    ).unlink()
    (missing_root / "mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift").unlink()
    missing_errors = verifier.verify_ios_store_metadata(missing_root)
    assert any("MomentsReleaseGate.kt" in err for err in missing_errors), missing_errors
    assert any("IosMomentsAuthCrypto.swift" in err for err in missing_errors), missing_errors


def _clone_moments_auth_tree(tmp_path: Path) -> Path:
    """Copy all files inspected by verify_moments_native_auth into tmp_path."""
    rel_paths = [
        "mobile/androidApp/build.gradle.kts",
        "mobile/gradle/libs.versions.toml",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidKeystoreTokenStorage.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidGoogleAuthAdapter.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsAuthCoordinator.kt",
        "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
        "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift",
        "mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift",
        "mobile/iosApp/WordwayApp/IosMomentsAuthAdapters.swift",
        "mobile/iosApp/WordwayApp/WordwayStore.swift",
        "mobile/iosApp/WordwayApp/WordwayApp.entitlements",
        "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt",
        "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/2.sqm",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        assert src.is_file(), f"Expected source file missing: {rel}"
        dst = tmp_path / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    return tmp_path


def test_moments_native_auth_passes_repo_and_fails_closed_on_missing_tree(tmp_path: Path) -> None:
    verifier = _load_verifier()
    assert verifier.verify_moments_native_auth(REPO_ROOT) == []

    missing_errors = verifier.verify_moments_native_auth(tmp_path)
    assert any("MomentsScreen.kt" in err for err in missing_errors)
    assert any("AndroidKeystoreTokenStorage.kt" in err for err in missing_errors)
    assert any("AndroidGoogleAuthAdapter.kt" in err for err in missing_errors)
    assert any("WordwayMomentsTabView.swift" in err for err in missing_errors)
    assert any("IosMomentsAuthAdapters.swift" in err for err in missing_errors)
    assert any("WordwayApp.entitlements" in err for err in missing_errors)
    assert any("2.sqm" in err for err in missing_errors)


def test_moments_native_auth_rejects_manual_provider_token_on_android_and_ios(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()

    # Android Case 1: re-introduces legacy Vietnamese prompt "Email hoặc mã xác thực"
    android_label_root = _clone_moments_auth_tree(tmp_path / "android_label")
    moments_kt = (
        android_label_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt"
    )
    moments_kt.write_text(
        moments_kt.read_text(encoding="utf-8") + '\nval label = "Email hoặc mã xác thực"\n',
        encoding="utf-8",
    )
    android_label_errors = verifier.verify_moments_native_auth(android_label_root)
    assert any("MomentsScreen.kt" in err and "providerToken" in err for err in android_label_errors)

    # Android Case 2: re-introduces providerToken WordwayTextField without the old Vietnamese label
    android_field_root = _clone_moments_auth_tree(tmp_path / "android_field")
    moments_kt2 = (
        android_field_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt"
    )
    moments_kt2.write_text(
        moments_kt2.read_text(encoding="utf-8")
        + '\nWordwayTextField(value = providerToken, onValueChange = {}, label = "Token")\n',
        encoding="utf-8",
    )
    android_field_errors = verifier.verify_moments_native_auth(android_field_root)
    assert any("MomentsScreen.kt" in err and "providerToken" in err for err in android_field_errors)

    # iOS Case 1: re-introduces legacy Vietnamese prompt "Email hoặc mã xác thực"
    ios_label_root = _clone_moments_auth_tree(tmp_path / "ios_label")
    moments_swift = ios_label_root / "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift"
    moments_swift.write_text(
        moments_swift.read_text(encoding="utf-8") + '\nlet label = "Email hoặc mã xác thực"\n',
        encoding="utf-8",
    )
    ios_label_errors = verifier.verify_moments_native_auth(ios_label_root)
    assert any(
        "WordwayMomentsTabView.swift" in err and "providerToken" in err for err in ios_label_errors
    )

    # iOS Case 2: re-introduces providerToken WordwayTextField without the old Vietnamese label
    ios_field_root = _clone_moments_auth_tree(tmp_path / "ios_field")
    moments_swift2 = ios_field_root / "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift"
    moments_swift2.write_text(
        moments_swift2.read_text(encoding="utf-8")
        + '\nWordwayTextField(label: "Token", text: $providerToken)\n',
        encoding="utf-8",
    )
    ios_field_errors = verifier.verify_moments_native_auth(ios_field_root)
    assert any(
        "WordwayMomentsTabView.swift" in err and "providerToken" in err for err in ios_field_errors
    )


def test_moments_native_auth_rejects_insecure_storage_and_deprecated_security_crypto(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_moments_auth_tree(tmp_path)

    # Remove kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly from iOS Keychain storage
    crypto_swift = root / "mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift"
    crypto_swift.write_text(
        crypto_swift.read_text(encoding="utf-8").replace(
            "kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly",
            "kSecAttrAccessibleAlways",
        ),
        encoding="utf-8",
    )

    # Add deprecated androidx.security:security-crypto to Android version catalog & Gradle
    catalog = root / "mobile/gradle/libs.versions.toml"
    catalog.write_text(
        catalog.read_text(encoding="utf-8")
        + '\nsecurity-crypto = { module = "androidx.security:security-crypto", version = "1.1.0" }\n',
        encoding="utf-8",
    )
    gradle_kt = root / "mobile/androidApp/build.gradle.kts"
    gradle_kt.write_text(
        gradle_kt.read_text(encoding="utf-8")
        + '\n// implementation("androidx.security:security-crypto:1.1.0")\n',
        encoding="utf-8",
    )

    # Remove AndroidKeyStore / AES/GCM/NoPadding
    keystore_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "AndroidKeystoreTokenStorage.kt"
    )
    keystore_kt.write_text(
        keystore_kt.read_text(encoding="utf-8").replace(
            "AES/GCM/NoPadding", "AES/ECB/PKCS5Padding"
        ),
        encoding="utf-8",
    )

    errors = verifier.verify_moments_native_auth(root)
    assert any("kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly" in err for err in errors), errors
    assert any("security-crypto" in err and "libs.versions.toml" in err for err in errors), errors
    assert any("security-crypto" in err and "build.gradle.kts" in err for err in errors), errors
    assert any("AES/GCM/NoPadding" in err for err in errors), errors


def test_moments_native_auth_rejects_missing_sign_out_apple_android_leak_and_missing_2sqm(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_moments_auth_tree(tmp_path)

    # Remove "Đăng xuất Moments" and leak Apple Sign-In UI on Android
    moments_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt"
    moments_kt.write_text(
        moments_kt.read_text(encoding="utf-8").replace("Đăng xuất Moments", "Đóng phiên")
        + '\nWordwayPrimaryButton(text = "Tiếp tục với Apple", onClick = {})\n',
        encoding="utf-8",
    )

    # Remove "Đăng xuất Moments" on iOS and drop Apple Sign-In entitlement
    moments_swift = root / "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift"
    moments_swift.write_text(
        moments_swift.read_text(encoding="utf-8").replace("Đăng xuất Moments", "Thoát"),
        encoding="utf-8",
    )
    entitlements = root / "mobile/iosApp/WordwayApp/WordwayApp.entitlements"
    entitlements.write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n<plist version="1.0"><dict></dict></plist>\n',
        encoding="utf-8",
    )

    # Delete SQLDelight 2.sqm token scrub migration
    (root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/2.sqm").unlink()

    errors = verifier.verify_moments_native_auth(root)
    assert any("MomentsScreen.kt" in err and "Đăng xuất Moments" in err for err in errors), errors
    assert any("MomentsScreen.kt" in err and "Apple" in err for err in errors), errors
    assert any(
        "WordwayMomentsTabView.swift" in err and "Đăng xuất Moments" in err for err in errors
    ), errors
    assert any("com.apple.developer.applesignin" in err for err in errors), errors
    assert any("2.sqm" in err for err in errors), errors

    # Also verify non-scrubbing 2.sqm fails closed
    root2 = _clone_moments_auth_tree(tmp_path / "bad_2sqm")
    (root2 / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/2.sqm").write_text(
        "SELECT 1;\n",
        encoding="utf-8",
    )
    bad_sqm_errors = verifier.verify_moments_native_auth(root2)
    assert any("2.sqm" in err for err in bad_sqm_errors), bad_sqm_errors


def test_third_party_notices_enforce_android_auth_libs_and_ios_isolation(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_ios_release_tree(tmp_path)

    # Android notice missing AndroidX Credentials / googleid must fail
    android_notice = root / "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    android_notice.write_text(
        "com.google.mediapipe:tasks-vision\nmagic_touch.tflite\n",
        encoding="utf-8",
    )

    # iOS notice leaking Android-only auth tokens must fail
    ios_notice = root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    ios_notice.write_text(
        ios_notice.read_text(encoding="utf-8")
        + "\nAndroidX Credentials\ngoogleid\nCredentialManager\n",
        encoding="utf-8",
    )

    errors = verifier.verify_ios_store_metadata(root)
    assert any("Android THIRD_PARTY_NOTICE.txt" in err and "googleid" in err for err in errors), (
        errors
    )
    assert any("AndroidX Credentials" in err for err in errors), errors
    assert any("googleid" in err and "iOS THIRD_PARTY_NOTICE.txt" in err for err in errors), errors
    assert any("CredentialManager" in err for err in errors), errors


def test_release_docs_reject_missing_moments_native_oauth_disclosures(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_ios_release_tree(tmp_path)

    (root / "docs/release/app-store-review-notes.md").write_text(
        "WORDWAY_ENABLE_MOMENTS=false\nXóa tài khoản Moments\nPOST /api/moments/v1/auth/email-otp/request\n",
        encoding="utf-8",
    )
    (root / "docs/release/google-play-data-safety.md").write_text(
        "Xóa tài khoản Moments\n",
        encoding="utf-8",
    )
    (root / "docs/release/third-party-licenses.md").write_text(
        "com.google.mediapipe:tasks-vision\nmagic_touch.tflite\n",
        encoding="utf-8",
    )
    (root / "docs/release/v1.0-launch-runbook.md").write_text(
        "drainMediaHardDeleteQueue()\n",
        encoding="utf-8",
    )

    errors = verifier.verify_ios_store_metadata(root)
    assert any("app-store-review-notes.md" in err and "Đăng xuất Moments" in err for err in errors)
    assert any("/auth/email-otp/request" in err for err in errors)
    assert any("ASWebAuthenticationSession" in err for err in errors)
    assert any("kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly" in err for err in errors)
    assert any("google-play-data-safety.md" in err and "AndroidKeyStore" in err for err in errors)
    assert any("CredentialManager" in err for err in errors)
    assert any("androidx.credentials" in err for err in errors)
    assert any("AuthenticationServices" in err for err in errors)
    assert any("003_moments_sessions_refresh.sql" in err for err in errors)
    assert any("004_moments_drop_age_gate.sql" in err for err in errors)
    assert any("WORDWAY_GOOGLE_WEB_CLIENT_ID" in err for err in errors)
    assert any("WORDWAY_GOOGLE_IOS_CLIENT_ID" in err for err in errors)


def test_dockerignore_passes_on_repo_and_fails_closed_on_missing_rules(tmp_path: Path) -> None:
    verifier = _load_verifier()
    assert verifier.verify_dockerignore(REPO_ROOT) == []

    missing_errors = verifier.verify_dockerignore(tmp_path)
    assert any(".dockerignore" in err for err in missing_errors)

    # Incomplete .dockerignore missing !.env.example, mobile/, and signing keys must fail closed
    (tmp_path / ".dockerignore").write_text(".git\n.env\n**/node_modules/\n", encoding="utf-8")
    incomplete_errors = verifier.verify_dockerignore(tmp_path)
    assert any(".env.*" in err for err in incomplete_errors)
    assert any("!.env.example" in err for err in incomplete_errors)
    assert any("mobile/" in err for err in incomplete_errors)
    assert any("*.p8" in err for err in incomplete_errors)
    assert any("*.jks" in err for err in incomplete_errors)


def test_docker_hygiene_passes_on_repo_and_fails_closed_on_violations(tmp_path: Path) -> None:
    verifier = _load_verifier()
    assert verifier.verify_docker_hygiene(REPO_ROOT) == []

    # Missing centralized Dockerfiles fails closed
    empty_errors = verifier.verify_docker_hygiene(tmp_path)
    assert any("infra/docker/server.Dockerfile" in err for err in empty_errors)
    assert any("infra/docker/inference.Dockerfile" in err for err in empty_errors)

    # Scattered Dockerfiles + corepack + root USER + sh -c CMD + unpinned lockfile fail closed
    (tmp_path / "server").mkdir()
    (tmp_path / "server" / "Dockerfile").write_text("FROM node:22-slim\n", encoding="utf-8")
    (tmp_path / "infra" / "docker").mkdir(parents=True)
    (tmp_path / "infra" / "docker" / "server.Dockerfile").write_text(
        'FROM node:22-slim\nRUN corepack enable\nUSER root\nCMD ["sh", "-c", "node index.js"]\n',
        encoding="utf-8",
    )
    (tmp_path / "infra" / "docker" / "inference.Dockerfile").write_text(
        "FROM python:3.12-slim\nRUN pip install ./inference\nCMD python -m wordway_inference\n",
        encoding="utf-8",
    )
    (tmp_path / "inference").mkdir()
    (tmp_path / "inference" / "requirements.lock").write_text("fastapi>=0.115\n", encoding="utf-8")

    bad_errors = verifier.verify_docker_hygiene(tmp_path)
    assert any("server/Dockerfile" in err for err in bad_errors)
    assert any("corepack" in err.lower() for err in bad_errors)
    assert any("non-root" in err.lower() for err in bad_errors)
    assert any("exec-form" in err.lower() or "sh -c" in err.lower() for err in bad_errors)
    assert any("requirements.lock" in err for err in bad_errors)


def test_third_party_notice_parity_passes_on_repo_and_fails_closed_on_drift(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    assert verifier.verify_third_party_notice_parity(REPO_ROOT) == []

    missing_errors = verifier.verify_third_party_notice_parity(tmp_path)
    assert len(missing_errors) >= 3

    root_notice = tmp_path / "THIRD_PARTY_NOTICE.txt"
    android_notice = tmp_path / "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    ios_notice = tmp_path / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    android_notice.parent.mkdir(parents=True)
    ios_notice.parent.mkdir(parents=True)

    canonical_core = (
        "AI LEARNING DISCLAIMER\n"
        "Gemma 4 E2B IT & Gemma 4 E4B IT\n"
        "Apache License, Version 2.0\n"
        "kotlinx.coroutines, kotlinx.serialization\n"
        "SQLDelight\n"
    )
    root_notice.write_text(
        canonical_core
        + "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt\n"
        + "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt\n",
        encoding="utf-8",
    )
    android_notice.write_text(canonical_core, encoding="utf-8")
    ios_notice.write_text("Minimal drifted notice\n", encoding="utf-8")

    drift_errors = verifier.verify_third_party_notice_parity(tmp_path)
    assert drift_errors
    assert any("iosApp" in err for err in drift_errors)


def test_privacy_manifest_reports_malformed_xml_error(tmp_path: Path) -> None:
    verifier = _load_verifier()
    plist_path = tmp_path / "mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy"
    plist_path.parent.mkdir(parents=True)
    plist_path.write_text("<plist><unclosed>", encoding="utf-8")

    errors = verifier.verify_privacy_manifest(tmp_path)
    assert len(errors) == 1
    assert "Malformed PrivacyInfo.xcprivacy" in errors[0]


def test_compose_hardening_tags_networks_redis_oidc_and_placeholders(tmp_path: Path) -> None:
    compose_text = (REPO_ROOT / "compose.yaml").read_text(encoding="utf-8")
    assert "wordway-local-pg-pass" not in compose_text

    parsed = yaml.safe_load(compose_text)
    services = parsed["services"]

    for svc_name, svc in services.items():
        image = svc.get("image")
        if isinstance(image, str):
            assert not image.endswith(":latest"), f"{svc_name} must not use mutable :latest tag"
        build = svc.get("build")
        if isinstance(build, dict) and "dockerfile" in build:
            dockerfile_rel = build["dockerfile"]
            assert dockerfile_rel.startswith("infra/docker/"), (
                f"{svc_name} must build from infra/docker/, got {dockerfile_rel}"
            )
            assert (REPO_ROOT / dockerfile_rel).is_file()

    admin_web = services["admin-web"]
    assert set(admin_web["networks"]) == {"internal", "public"}
    assert admin_web["ports"] == ["127.0.0.1:8083:8083"]
    assert "WORDWAY_PLAY_INTEGRITY_CERT_DIGESTS" in admin_web["environment"]
    assert "WORDWAY_ENV" in admin_web["environment"]

    moments_api = services["moments-api"]
    assert "REDIS_URL" in moments_api["environment"]
    assert moments_api["depends_on"]["redis"]["condition"] == "service_healthy"
    for key in (
        "WORDWAY_ENV",
        "WORDWAY_TRUST_PROXY",
        "WORDWAY_TRUSTED_PROXY_HOPS",
        "WORDWAY_MODERATOR_OIDC_JWKS_JSON",
        "WORDWAY_OIDC_ISSUER",
        "WORDWAY_OIDC_AUDIENCE",
        "WORDWAY_OIDC_JWKS_URL",
        "WORDWAY_OIDC_JWKS_JSON",
    ):
        assert key in moments_api["environment"], f"moments-api missing {key}"

    for key in ("WORDWAY_ENV", "WORDWAY_TRUST_PROXY", "WORDWAY_TRUSTED_PROXY_HOPS"):
        assert key in services["cloud-api"]["environment"], f"cloud-api missing {key}"

    # Negative check: verify_deployables rejects :latest image tags and legacy dockerfile paths
    verifier = _load_verifier()
    (tmp_path / "compose.yaml").write_text(
        "services:\n"
        "  minio:\n"
        "    image: minio/minio:latest\n"
        "  inference-worker:\n"
        "    build:\n"
        "      context: .\n"
        "      dockerfile: inference/Dockerfile\n"
        "    networks: [internal]\n"
        "  cloud-api:\n"
        "    build:\n"
        "      context: .\n"
        "      dockerfile: server/Dockerfile\n"
        "  moments-api:\n"
        "    build:\n"
        "      context: .\n"
        "      dockerfile: server/Dockerfile\n"
        "  admin-web:\n"
        "    build:\n"
        "      context: .\n"
        "      dockerfile: server/Dockerfile\n",
        encoding="utf-8",
    )
    bad_errors = verifier.verify_deployables(tmp_path)
    assert any(":latest" in err for err in bad_errors)
    assert any("infra/docker/" in err for err in bad_errors)


def test_env_example_documents_runtime_vars_and_avoids_bypass_placeholders() -> None:
    env_text = (REPO_ROOT / ".env.example").read_text(encoding="utf-8")
    assert "replace-with-" not in env_text
    assert "wordway-local-" not in env_text

    env_keys = {
        line.split("=", 1)[0].strip()
        for line in env_text.splitlines()
        if line.strip() and not line.lstrip().startswith("#") and "=" in line
    }
    for required_key in (
        "WORDWAY_MODULE",
        "HOST",
        "PORT",
        "WORDWAY_TRUST_PROXY",
        "WORDWAY_TRUSTED_PROXY_HOPS",
        "WORDWAY_MODERATOR_OIDC_JWKS_JSON",
        "WORDWAY_PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER",
        "WORDWAY_ALLOW_UNSIGNED_RELEASE",
        "WORDWAY_ATTESTATION_SECRET_DEV",
        "WORDWAY_ENABLE_MOMENTS",
        "WORDWAY_GOOGLE_WEB_CLIENT_ID",
        "WORDWAY_GOOGLE_IOS_CLIENT_ID",
        "WORDWAY_PRIVACY_POLICY_URL",
        "WORDWAY_TERMS_URL",
        "APPLE_API_KEY_P8_BASE64",
    ):
        assert required_key in env_keys, f".env.example missing {required_key}"


def test_gitignore_blocks_mobile_signing_artifacts() -> None:
    gitignore_lines = {
        line.strip()
        for line in (REPO_ROOT / ".gitignore").read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.lstrip().startswith("#")
    }
    for pattern in ("*.jks", "*.keystore", "*.p8", "*.p12"):
        assert pattern in gitignore_lines, f".gitignore missing signing artifact pattern {pattern}"


def test_wizard_write_env_defaults_to_env_production_and_cleans_temp_files(tmp_path: Path) -> None:
    wizard_path = REPO_ROOT / "scripts" / "setup-production-wizard.sh"
    wizard_lines = wizard_path.read_text(encoding="utf-8").splitlines()
    # Strip only the final execution trigger so we can invoke write_env directly in a subshell
    lib_source = "\n".join(wizard_lines[:-1]) + "\n"
    lib_copy = tmp_path / "wizard_lib.sh"
    lib_copy.write_text(lib_source, encoding="utf-8")

    local_env = tmp_path / ".env"
    local_env.write_text("LOCAL_ONLY='keep-me'\n", encoding="utf-8")
    scratch_tmp = tmp_path / "tmpdir"
    scratch_tmp.mkdir()

    env = {**CLEAN_SUBPROCESS_ENV, "TMPDIR": str(scratch_tmp)}
    result = subprocess.run(
        ["bash", "-c", f'source "{lib_copy}" && write_env SAMPLE_KEY "s3cr3t-val"'],
        cwd=tmp_path,
        capture_output=True,
        text=True,
        check=False,
        env=env,
        timeout=15,
    )
    assert result.returncode == 0, result.stderr
    assert local_env.read_text(encoding="utf-8") == "LOCAL_ONLY='keep-me'\n"
    prod_env = tmp_path / ".env.production"
    assert prod_env.is_file()
    assert "SAMPLE_KEY='s3cr3t-val'" in prod_env.read_text(encoding="utf-8")
    assert (prod_env.stat().st_mode & 0o777) == 0o600
    assert list(scratch_tmp.iterdir()) == []


def test_dev_stack_launcher_redacts_non_dev_tokens_and_aligns_minio_url(tmp_path: Path) -> None:
    dev_stack_path = REPO_ROOT / "scripts" / "dev-stack.sh"
    dev_stack_text = dev_stack_path.read_text(encoding="utf-8")

    syntax = subprocess.run(
        ["bash", "-n", str(dev_stack_path)],
        capture_output=True,
        text=True,
        check=False,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )
    assert syntax.returncode == 0, syntax.stderr
    assert "http://127.0.0.1:9000/wordway-moments" in dev_stack_text
    assert "https://cdn.wordway.app" not in dev_stack_text
    assert "_display_token" in dev_stack_text
    assert "_kill_tree" in dev_stack_text

    # Behavioral check on _display_token helper
    helper_check = subprocess.run(
        [
            "bash",
            "-c",
            (
                'eval "$(sed -n "/^_display_token()/,/^}/p" "$1")" && '
                'echo "dev=$(_display_token dev-admin-token)" && '
                'echo "prod=$(_display_token prod-secret-token-xyz)"'
            ),
            "_",
            str(dev_stack_path),
        ],
        capture_output=True,
        text=True,
        check=False,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )
    assert helper_check.returncode == 0, helper_check.stderr
    assert "dev=dev-admin-token" in helper_check.stdout
    assert "prod=<redacted>" in helper_check.stdout
    assert "prod-secret-token-xyz" not in helper_check.stdout

    # Behavioral check: _kill_tree terminates both parent subshell and spawned grandchild process
    child_pid_file = tmp_path / "grandchild.pid"
    tree_check = subprocess.run(
        [
            "bash",
            "-c",
            (
                "set -euo pipefail; "
                'eval "$(sed -n "/^_kill_tree()/,/^}/p" "$1")"; '
                'bash -c \'sleep 30 & echo $! > "$1"; wait\' _ "$2" & '
                "parent_pid=$!; "
                'for _ in 1 2 3 4 5 6 7 8 9 10; do [[ -s "$2" ]] && break; sleep 0.05; done; '
                'grandchild_pid="$(cat "$2")"; '
                '[[ -n "$grandchild_pid" ]] || { echo "missing grandchild pid" >&2; exit 1; }; '
                'kill -0 "$grandchild_pid" 2>/dev/null '
                '|| { echo "grandchild not running" >&2; exit 1; }; '
                '_kill_tree "$parent_pid" TERM; '
                'wait "$parent_pid" 2>/dev/null || true; '
                "sleep 0.1; "
                'if kill -0 "$grandchild_pid" 2>/dev/null; then '
                '  kill -KILL "$grandchild_pid" 2>/dev/null || true; exit 1; '
                "fi"
            ),
            "_",
            str(dev_stack_path),
            str(child_pid_file),
        ],
        capture_output=True,
        text=True,
        check=False,
        env=CLEAN_SUBPROCESS_ENV,
        timeout=15,
    )
    assert tree_check.returncode == 0, tree_check.stderr


def _clone_guided_ux_tree(tmp_path: Path) -> Path:
    """Copy all files inspected by verify_guided_ux_and_audio_parity into tmp_path."""
    rel_paths = [
        "mobile/iosApp/project.yml",
        "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/3.sqm",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayAppShell.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/CompletionCelebrationScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt",
        "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift",
        "mobile/iosApp/WordwayApp/WordwayCompletionCelebrationView.swift",
        "mobile/iosApp/WordwayApp/WordwayTabsView.swift",
        "mobile/iosApp/WordwayApp/WordwayAskTabView.swift",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        assert src.is_file(), f"Expected source file missing: {rel}"
        dst = tmp_path / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)

    for rel_dir in (
        "mobile/androidApp/src/main/res/raw",
        "mobile/iosApp/WordwayApp/Resources/Sounds",
    ):
        src_dir = REPO_ROOT / rel_dir
        assert src_dir.is_dir(), f"Expected sound asset directory missing: {rel_dir}"
        shutil.copytree(src_dir, tmp_path / rel_dir)

    return tmp_path


def test_guided_ux_and_audio_parity_passes_repo_and_fails_closed_on_missing_tree(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    assert verifier.verify_guided_ux_and_audio_parity(REPO_ROOT) == []

    missing_errors = verifier.verify_guided_ux_and_audio_parity(tmp_path)
    assert any("ww_tap.wav" in err for err in missing_errors), missing_errors
    assert any("project.yml" in err for err in missing_errors), missing_errors
    assert any("3.sqm" in err for err in missing_errors), missing_errors
    assert any("OnboardingFlowScreen.kt" in err for err in missing_errors), missing_errors
    assert any("WordwayAppShell.kt" in err for err in missing_errors), missing_errors
    assert any("CompletionCelebrationScreen.kt" in err for err in missing_errors), missing_errors
    assert any("WordwayOnboardingView.swift" in err for err in missing_errors), missing_errors
    assert any("WordwayCompletionCelebrationView.swift" in err for err in missing_errors), (
        missing_errors
    )
    assert any("PacksAndSettingsScreen.kt" in err for err in missing_errors), missing_errors
    assert any("WordwayTabsView.swift" in err for err in missing_errors), missing_errors
    assert any("AskScreen.kt" in err for err in missing_errors), missing_errors
    assert any("WordwayAskTabView.swift" in err for err in missing_errors), missing_errors


def test_guided_ux_and_audio_parity_rejects_audio_asset_regressions(tmp_path: Path) -> None:
    verifier = _load_verifier()

    # Clean clone passes
    clean_root = _clone_guided_ux_tree(tmp_path / "clean")
    assert verifier.verify_guided_ux_and_audio_parity(clean_root) == []

    # Case 1: Missing WAV file on Android & iOS + byte drift across platforms
    drift_root = _clone_guided_ux_tree(tmp_path / "missing_and_drift")
    (drift_root / "mobile/androidApp/src/main/res/raw/ww_lesson_fanfare.wav").unlink()
    (drift_root / "mobile/iosApp/WordwayApp/Resources/Sounds/ww_tap.wav").unlink()
    ios_saved = drift_root / "mobile/iosApp/WordwayApp/Resources/Sounds/ww_card_saved.wav"
    mutated = bytearray(ios_saved.read_bytes())
    mutated[-1] ^= 0xFF
    ios_saved.write_bytes(bytes(mutated))
    drift_errors = verifier.verify_guided_ux_and_audio_parity(drift_root)
    assert any("ww_lesson_fanfare.wav" in err for err in drift_errors), drift_errors
    assert any("ww_tap.wav" in err for err in drift_errors), drift_errors
    assert any("ww_card_saved.wav" in err and "identical" in err for err in drift_errors), (
        drift_errors
    )

    # Case 2: > 500 KB WAV bloat (byte-identical on both platforms to isolate ceiling)
    bloat_root = _clone_guided_ux_tree(tmp_path / "bloat")
    oversized = b"\x00" * (500 * 1024)
    (bloat_root / "mobile/androidApp/src/main/res/raw/ww_upbeat_bgm_loop.wav").write_bytes(
        oversized
    )
    (bloat_root / "mobile/iosApp/WordwayApp/Resources/Sounds/ww_upbeat_bgm_loop.wav").write_bytes(
        oversized
    )
    bloat_errors = verifier.verify_guided_ux_and_audio_parity(bloat_root)
    assert any("500" in err or "512000" in err for err in bloat_errors), bloat_errors

    # Case 3: project.yml drops Resources/Sounds bundle entry
    proj_root = _clone_guided_ux_tree(tmp_path / "no_sounds_bundle")
    proj_yml = proj_root / "mobile/iosApp/project.yml"
    proj_yml.write_text(
        proj_yml.read_text(encoding="utf-8").replace(
            "WordwayApp/Resources/Sounds", "WordwayApp/RemovedSounds"
        ),
        encoding="utf-8",
    )
    proj_errors = verifier.verify_guided_ux_and_audio_parity(proj_root)
    assert any("Resources/Sounds" in err for err in proj_errors), proj_errors


def test_guided_ux_and_audio_parity_rejects_3sqm_and_onboarding_celebration_regressions(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()

    # Case 1: 3.sqm drops existing-user backfill UPDATE
    no_backfill_root = _clone_guided_ux_tree(tmp_path / "no_backfill")
    sqm_path = (
        no_backfill_root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/3.sqm"
    )
    sqm_path.write_text(
        "ALTER TABLE learner_profile ADD COLUMN onboarding_completed INTEGER NOT NULL DEFAULT 0;\n",
        encoding="utf-8",
    )
    no_backfill_errors = verifier.verify_guided_ux_and_audio_parity(no_backfill_root)
    assert any("3.sqm" in err and "active_track_id" in err for err in no_backfill_errors), (
        no_backfill_errors
    )

    # Case 2: 3.sqm missing onboarding_completed completely
    empty_sqm_root = _clone_guided_ux_tree(tmp_path / "empty_sqm")
    (
        empty_sqm_root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/3.sqm"
    ).write_text("SELECT 1;\n", encoding="utf-8")
    empty_sqm_errors = verifier.verify_guided_ux_and_audio_parity(empty_sqm_root)
    assert any("3.sqm" in err and "onboarding_completed" in err for err in empty_sqm_errors), (
        empty_sqm_errors
    )

    # Case 3: Missing onboardingCompleted gate on Android & iOS + missing celebration views
    gate_root = _clone_guided_ux_tree(tmp_path / "missing_gates")
    shell_kt = (
        gate_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayAppShell.kt"
    )
    shell_kt.write_text(
        shell_kt.read_text(encoding="utf-8").replace("onboardingCompleted", "legacyFlag"),
        encoding="utf-8",
    )
    tabs_swift = gate_root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_swift.write_text(
        tabs_swift.read_text(encoding="utf-8").replace("onboardingCompleted", "legacyFlag"),
        encoding="utf-8",
    )
    (
        gate_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt"
    ).unlink()
    (gate_root / "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift").unlink()
    (
        gate_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/CompletionCelebrationScreen.kt"
    ).unlink()
    (gate_root / "mobile/iosApp/WordwayApp/WordwayCompletionCelebrationView.swift").unlink()

    gate_errors = verifier.verify_guided_ux_and_audio_parity(gate_root)
    assert any("OnboardingFlowScreen.kt" in err for err in gate_errors), gate_errors
    assert any("WordwayOnboardingView.swift" in err for err in gate_errors), gate_errors
    assert any(
        "WordwayAppShell.kt" in err and "onboardingCompleted" in err for err in gate_errors
    ), gate_errors
    assert any(
        "WordwayTabsView.swift" in err and "onboardingCompleted" in err for err in gate_errors
    ), gate_errors
    assert any("CompletionCelebrationScreen.kt" in err for err in gate_errors), gate_errors
    assert any("WordwayCompletionCelebrationView.swift" in err for err in gate_errors), gate_errors


def test_guided_ux_and_audio_parity_rejects_settings_5group_regressions(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_guided_ux_tree(tmp_path)

    # Regress iOS Settings: drop withdrawCloudConsent, section heading, recommended badge,
    # updateTrackLevel, setAudioPreferences, and inject stock SwiftUI Link(
    tabs_swift = root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_text = tabs_swift.read_text(encoding="utf-8")
    tabs_text = tabs_text.replace("withdrawCloudConsent", "removedWithdraw")
    tabs_text = tabs_text.replace("Âm thanh & Trải nghiệm", "Âm thanh cũ")
    tabs_text = tabs_text.replace("Khuyên dùng cho máy này", "Gợi ý")
    tabs_text = tabs_text.replace("updateTrackLevel", "removedTrackLevel")
    tabs_text = tabs_text.replace("setAudioPreferences", "removedAudioPrefs")
    privacy_anchor = 'WordwayGhostButton(text: "Chính sách bảo mật", icon: .forward) {'
    assert privacy_anchor in tabs_text, "Expected privacy button anchor in WordwayTabsView.swift"
    tabs_text = tabs_text.replace(
        privacy_anchor,
        f'Link("Chính sách bảo mật", destination: privacyUrl)\n{privacy_anchor}',
    )
    assert 'Link("Chính sách bảo mật"' in tabs_text, (
        "Synthetic Link( regression must be injected into WordwayTabsView.swift"
    )
    tabs_swift.write_text(tabs_text, encoding="utf-8")

    # Regress Android Settings: drop section heading, recommended badge, withdrawCloudConsent,
    # updateTrackLevel, setAudioPreferences
    settings_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    settings_text = settings_kt.read_text(encoding="utf-8")
    settings_text = settings_text.replace("Moments & Quyền riêng tư", "Riêng tư cũ")
    settings_text = settings_text.replace("Khuyên dùng cho máy này", "Gợi ý")
    settings_text = settings_text.replace("withdrawCloudConsent", "removedWithdraw")
    settings_text = settings_text.replace("updateTrackLevel", "removedTrackLevel")
    settings_text = settings_text.replace("setAudioPreferences", "removedAudioPrefs")
    settings_kt.write_text(settings_text, encoding="utf-8")

    errors = verifier.verify_guided_ux_and_audio_parity(root)
    assert any(
        "WordwayTabsView.swift" in err and "withdrawCloudConsent" in err for err in errors
    ), errors
    assert any(
        "WordwayTabsView.swift" in err and "Âm thanh & Trải nghiệm" in err for err in errors
    ), errors
    assert any(
        "WordwayTabsView.swift" in err and "Khuyên dùng cho máy này" in err for err in errors
    ), errors
    assert any("WordwayTabsView.swift" in err and "updateTrackLevel" in err for err in errors), (
        errors
    )
    assert any("WordwayTabsView.swift" in err and "setAudioPreferences" in err for err in errors), (
        errors
    )
    assert any("WordwayTabsView.swift" in err and "Link(" in err for err in errors), errors

    assert any(
        "PacksAndSettingsScreen.kt" in err and "Moments & Quyền riêng tư" in err for err in errors
    ), errors
    assert any(
        "PacksAndSettingsScreen.kt" in err and "Khuyên dùng cho máy này" in err for err in errors
    ), errors
    assert any(
        "PacksAndSettingsScreen.kt" in err and "withdrawCloudConsent" in err for err in errors
    ), errors
    assert any(
        "PacksAndSettingsScreen.kt" in err and "updateTrackLevel" in err for err in errors
    ), errors
    assert any(
        "PacksAndSettingsScreen.kt" in err and "setAudioPreferences" in err for err in errors
    ), errors


def test_guided_ux_and_audio_parity_rejects_camera_ask_input_style_regressions(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_guided_ux_tree(tmp_path)

    ask_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
    ask_kt_text = ask_kt.read_text(encoding="utf-8")
    ask_kt_text = ask_kt_text.replace("AskInputStyle", "RemovedStyle")
    ask_kt_text = ask_kt_text.replace("Hỏi ảnh mới", "Đóng ảnh")
    ask_kt_text = ask_kt_text.replace("Lưu vào Bộ thẻ", "Lưu tạm")
    ask_kt_text = ask_kt_text.replace(
        "WordwayThinkingSphereOverlay", "WordwayThinkingEdgeGlowOverlay"
    )
    ask_kt.write_text(ask_kt_text, encoding="utf-8")

    ask_swift = root / "mobile/iosApp/WordwayApp/WordwayAskTabView.swift"
    ask_swift_text = ask_swift.read_text(encoding="utf-8")
    ask_swift_text = ask_swift_text.replace("AskInputStyle", "RemovedStyle")
    ask_swift_text = ask_swift_text.replace("Hỏi ảnh mới", "Đóng ảnh")
    ask_swift_text = ask_swift_text.replace("Lưu vào Bộ thẻ", "Lưu tạm")
    ask_swift_text = ask_swift_text.replace(
        "WordwayThinkingSphereOverlay", "WordwayThinkingEdgeGlowOverlay"
    )
    ask_swift_text = ask_swift_text.replace("queuedAskCount", "removedQueue")
    ask_swift.write_text(ask_swift_text, encoding="utf-8")

    errors = verifier.verify_guided_ux_and_audio_parity(root)
    assert any("AskScreen.kt" in err and "AskInputStyle" in err for err in errors), errors
    assert any("AskScreen.kt" in err and "Hỏi ảnh mới" in err for err in errors), errors
    assert any("AskScreen.kt" in err and "Lưu vào Bộ thẻ" in err for err in errors), errors
    assert any("AskScreen.kt" in err and "WordwayThinkingSphereOverlay" in err for err in errors), (
        errors
    )
    assert any(
        "AskScreen.kt" in err and "WordwayThinkingEdgeGlowOverlay" in err for err in errors
    ), errors
    assert any("WordwayAskTabView.swift" in err and "AskInputStyle" in err for err in errors), (
        errors
    )
    assert any("WordwayAskTabView.swift" in err and "Hỏi ảnh mới" in err for err in errors), errors
    assert any("WordwayAskTabView.swift" in err and "Lưu vào Bộ thẻ" in err for err in errors), (
        errors
    )
    assert any(
        "WordwayAskTabView.swift" in err and "WordwayThinkingSphereOverlay" in err for err in errors
    ), errors
    assert any(
        "WordwayAskTabView.swift" in err and "WordwayThinkingEdgeGlowOverlay" in err
        for err in errors
    ), errors
    assert any("WordwayAskTabView.swift" in err and "queuedAskCount" in err for err in errors), (
        errors
    )


def _clone_onnx_speech_tree(tmp_path: Path) -> Path:
    """Copy all files inspected by verify_onnx_speech_compliance into tmp_path."""
    rel_paths = [
        "mobile/gradle/libs.versions.toml",
        "mobile/shared/build.gradle.kts",
        "mobile/androidApp/build.gradle.kts",
        "mobile/androidApp/proguard-rules.pro",
        "mobile/iosApp/project.yml",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidOnnxSpeechRuntime.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/Supertonic3OnnxTtsPipeline.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/OnnxAudioFeatureExtractor.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/ZipformerOnnxAsrPipeline.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/WhisperOnnxAsrPipeline.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt",
        "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
        "mobile/iosApp/WordwayApp/IosOnnxSpeechRuntime.swift",
        "mobile/iosApp/WordwayApp/IosPlatformAdapters.swift",
        "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift",
        "mobile/iosApp/WordwayApp/WordwayTabsView.swift",
        "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt",
        "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/WordwayCore.kt",
        "mobile/shared/src/jvmMain/kotlin/com/wordway/shared/db/DatabaseDriverFactory.jvm.kt",
        "mobile/shared/src/androidMain/kotlin/com/wordway/shared/db/DatabaseDriverFactory.android.kt",
        "mobile/shared/src/iosMain/kotlin/com/wordway/shared/db/DatabaseDriverFactory.ios.kt",
        "THIRD_PARTY_NOTICE.txt",
        "docs/release/third-party-licenses.md",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        assert src.is_file(), f"Expected source file missing: {rel}"
        dst = tmp_path / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    return tmp_path


def test_onnx_speech_compliance_passes_repo_and_fails_closed_on_missing_tree(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    assert verifier.verify_onnx_speech_compliance(REPO_ROOT) == []

    missing_errors = verifier.verify_onnx_speech_compliance(tmp_path)
    assert any("libs.versions.toml" in err for err in missing_errors), missing_errors
    assert any("build.gradle.kts" in err for err in missing_errors), missing_errors
    assert any("proguard-rules.pro" in err for err in missing_errors), missing_errors
    assert any("Supertonic3OnnxTtsPipeline.kt" in err for err in missing_errors), missing_errors
    assert any("OnnxAudioFeatureExtractor.kt" in err for err in missing_errors), missing_errors
    assert any("ZipformerOnnxAsrPipeline.kt" in err for err in missing_errors), missing_errors
    assert any("WhisperOnnxAsrPipeline.kt" in err for err in missing_errors), missing_errors
    assert any("AndroidOnnxSpeechRuntime.kt" in err for err in missing_errors), missing_errors
    assert any("project.yml" in err for err in missing_errors), missing_errors
    assert any("IosOnnxSpeechRuntime.swift" in err for err in missing_errors), missing_errors
    assert any("IosPlatformAdapters.swift" in err for err in missing_errors), missing_errors
    assert any("OnboardingFlowScreen.kt" in err for err in missing_errors), missing_errors
    assert any("WordwayOnboardingView.swift" in err for err in missing_errors), missing_errors
    assert any("PacksAndSettingsScreen.kt" in err for err in missing_errors), missing_errors
    assert any("WordwayTabsView.swift" in err for err in missing_errors), missing_errors
    assert any("THIRD_PARTY_NOTICE.txt" in err for err in missing_errors), missing_errors
    assert any("third-party-licenses.md" in err for err in missing_errors), missing_errors


def test_onnx_speech_compliance_rejects_mobile_espeak_in_builds_and_sources(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    clean_root = _clone_onnx_speech_tree(tmp_path / "clean")
    assert verifier.verify_onnx_speech_compliance(clean_root) == []

    # 1. espeak-ng added to libs.versions.toml
    toml_root = _clone_onnx_speech_tree(tmp_path / "espeak_toml")
    toml_path = toml_root / "mobile/gradle/libs.versions.toml"
    toml_path.write_text(
        toml_path.read_text(encoding="utf-8")
        + '\nespeak-ng = { module = "org.example:espeak-ng", version = "1.0.0" }\n',
        encoding="utf-8",
    )
    toml_errors = verifier.verify_onnx_speech_compliance(toml_root)
    assert any("espeak" in err.lower() and "libs.versions.toml" in err for err in toml_errors), (
        toml_errors
    )

    # 2. espeak-ng added to androidApp/build.gradle.kts
    gradle_root = _clone_onnx_speech_tree(tmp_path / "espeak_gradle")
    gradle_path = gradle_root / "mobile/androidApp/build.gradle.kts"
    gradle_path.write_text(
        gradle_path.read_text(encoding="utf-8") + '\n// implementation("org.example:espeak-ng")\n',
        encoding="utf-8",
    )
    gradle_errors = verifier.verify_onnx_speech_compliance(gradle_root)
    assert any("espeak" in err.lower() and "build.gradle.kts" in err for err in gradle_errors), (
        gradle_errors
    )

    # 3. espeak-ng added to iosApp/project.yml
    proj_root = _clone_onnx_speech_tree(tmp_path / "espeak_ios_proj")
    proj_path = proj_root / "mobile/iosApp/project.yml"
    proj_path.write_text(
        proj_path.read_text(encoding="utf-8") + "\n# -lespeak-ng\n",
        encoding="utf-8",
    )
    proj_errors = verifier.verify_onnx_speech_compliance(proj_root)
    assert any("espeak" in err.lower() and "project.yml" in err for err in proj_errors), proj_errors

    # 4. espeak / eSpeak-NG leaked into Android, iOS, and KMP shared production source files
    src_root = _clone_onnx_speech_tree(tmp_path / "espeak_sources")
    android_src = (
        src_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/FakeEspeakBridge.kt"
    )
    android_src.write_text('const val PHONEMIZER = "espeak-ng"\n', encoding="utf-8")
    ios_src = src_root / "mobile/iosApp/WordwayApp/FakeEspeakBridge.swift"
    ios_src.write_text('let phonemizer = "eSpeak"\n', encoding="utf-8")
    shared_src = (
        src_root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/FakeEspeakHelper.kt"
    )
    shared_src.write_text('const val LIB = "libespeak_ng"\n', encoding="utf-8")
    jni_lib = src_root / "mobile/androidApp/src/main/jniLibs/arm64-v8a/libespeak-ng.so"
    jni_lib.parent.mkdir(parents=True, exist_ok=True)
    jni_lib.write_bytes(b"\x7fELF")

    src_errors = verifier.verify_onnx_speech_compliance(src_root)
    assert any("FakeEspeakBridge.kt" in err and "espeak" in err.lower() for err in src_errors), (
        src_errors
    )
    assert any("FakeEspeakBridge.swift" in err and "espeak" in err.lower() for err in src_errors), (
        src_errors
    )
    assert any("FakeEspeakHelper.kt" in err and "espeak" in err.lower() for err in src_errors), (
        src_errors
    )
    assert any("libespeak-ng.so" in err and "espeak" in err.lower() for err in src_errors), (
        src_errors
    )


def test_onnx_speech_compliance_rejects_onnxruntime_android_leak_in_ios_notice(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()

    # Caught by verify_ios_store_metadata via ANDROID_ONLY_NOTICE_TOKENS
    ios_store_root = _clone_ios_release_tree(tmp_path / "ios_store")
    ios_notice_store = ios_store_root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    ios_notice_store.write_text(
        ios_notice_store.read_text(encoding="utf-8")
        + "\ncom.microsoft.onnxruntime:onnxruntime-android\n",
        encoding="utf-8",
    )
    store_errors = verifier.verify_ios_store_metadata(ios_store_root)
    assert any(
        "onnxruntime-android" in err and "iOS THIRD_PARTY_NOTICE.txt" in err for err in store_errors
    ), store_errors

    # Also caught directly by verify_onnx_speech_compliance
    onnx_root = _clone_onnx_speech_tree(tmp_path / "onnx_notice")
    ios_notice_onnx = onnx_root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    ios_notice_onnx.write_text(
        ios_notice_onnx.read_text(encoding="utf-8")
        + "\ncom.microsoft.onnxruntime:onnxruntime-android\n",
        encoding="utf-8",
    )
    onnx_errors = verifier.verify_onnx_speech_compliance(onnx_root)
    assert any(
        "onnxruntime-android" in err and "iOS THIRD_PARTY_NOTICE.txt" in err for err in onnx_errors
    ), onnx_errors


def test_onnx_speech_compliance_rejects_missing_android_runtime_and_ios_backup_exclusion(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_onnx_speech_tree(tmp_path)

    # Remove Android ONNX Runtime dependency and ProGuard keep rule
    toml_path = root / "mobile/gradle/libs.versions.toml"
    toml_path.write_text(
        toml_path.read_text(encoding="utf-8").replace(
            "com.microsoft.onnxruntime:onnxruntime-android", "removed-runtime"
        ),
        encoding="utf-8",
    )
    gradle_path = root / "mobile/androidApp/build.gradle.kts"
    gradle_path.write_text(
        gradle_path.read_text(encoding="utf-8")
        .replace("libs.onnxruntime.android", "libs.removed.runtime")
        .replace('"onnx"', '"removed_ext"'),
        encoding="utf-8",
    )
    proguard_path = root / "mobile/androidApp/proguard-rules.pro"
    proguard_path.write_text(
        proguard_path.read_text(encoding="utf-8").replace("ai.onnxruntime", "removed.runtime"),
        encoding="utf-8",
    )

    # Remove isExcludedFromBackup = true from IosOnnxSpeechRuntime.swift
    runtime_swift = root / "mobile/iosApp/WordwayApp/IosOnnxSpeechRuntime.swift"
    runtime_swift.write_text(
        runtime_swift.read_text(encoding="utf-8").replace(
            "values.isExcludedFromBackup = true",
            "values.isExcludedFromBackup = false",
        ),
        encoding="utf-8",
    )

    # Remove IosZipArchiveExtractor wiring from IosModelPackStorageAdapter
    adapters_swift = root / "mobile/iosApp/WordwayApp/IosPlatformAdapters.swift"
    adapters_swift.write_text(
        adapters_swift.read_text(encoding="utf-8").replace(
            "IosZipArchiveExtractor", "RemovedExtractor"
        ),
        encoding="utf-8",
    )

    # Add third-party SPM package to iOS project.yml
    proj_yml = root / "mobile/iosApp/project.yml"
    proj_yml.write_text(
        proj_yml.read_text(encoding="utf-8")
        + "\npackages:\n  OnnxRuntimeSpm:\n    url: https://example.com/ort\n",
        encoding="utf-8",
    )

    errors = verifier.verify_onnx_speech_compliance(root)
    assert any("onnxruntime-android" in err and "libs.versions.toml" in err for err in errors), (
        errors
    )
    assert any("onnxruntime" in err.lower() and "build.gradle.kts" in err for err in errors), errors
    assert any("noCompress" in err and "onnx" in err for err in errors), errors
    assert any("ai.onnxruntime" in err and "proguard-rules.pro" in err for err in errors), errors
    assert any(
        "isExcludedFromBackup" in err and "IosOnnxSpeechRuntime.swift" in err for err in errors
    ), errors
    assert any(
        "IosZipArchiveExtractor" in err and "IosPlatformAdapters.swift" in err for err in errors
    ), errors
    assert any("SPM" in err and "project.yml" in err for err in errors), errors


def test_onnx_speech_compliance_rejects_missing_settings_speech_packs_and_licenses(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_onnx_speech_tree(tmp_path)

    # Remove speechPackItems and section title from Android Settings
    settings_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    settings_kt.write_text(
        settings_kt.read_text(encoding="utf-8")
        .replace("speechPackItems", "removedSpeechPacks")
        .replace("Giọng nói ngoại tuyến", "Gói cũ"),
        encoding="utf-8",
    )

    # Remove speechPackItems, section title, and speechRecognizer.isAvailable( from iOS Tabs
    tabs_swift = root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_swift.write_text(
        tabs_swift.read_text(encoding="utf-8")
        .replace("speechPackItems", "removedSpeechPacks")
        .replace("Giọng nói ngoại tuyến", "Gói cũ")
        .replace("speechRecognizer.isAvailable(", "legacyOsAsrCheck("),
        encoding="utf-8",
    )

    # Strip Open RAIL-M and NVIDIA Open Model from notices & docs
    root_notice = root / "THIRD_PARTY_NOTICE.txt"
    root_notice.write_text(
        root_notice.read_text(encoding="utf-8")
        .replace("Open RAIL-M", "RemovedLicense")
        .replace("OpenRAIL-M", "RemovedLicense")
        .replace("NVIDIA Open Model", "RemovedNvidiaLicense"),
        encoding="utf-8",
    )
    android_notice = root / "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    android_notice.write_text(
        android_notice.read_text(encoding="utf-8")
        .replace("Open RAIL-M", "RemovedLicense")
        .replace("OpenRAIL-M", "RemovedLicense"),
        encoding="utf-8",
    )
    ios_notice = root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    ios_notice.write_text(
        ios_notice.read_text(encoding="utf-8")
        .replace("Open RAIL-M", "RemovedLicense")
        .replace("OpenRAIL-M", "RemovedLicense"),
        encoding="utf-8",
    )
    licenses_doc = root / "docs/release/third-party-licenses.md"
    licenses_doc.write_text(
        licenses_doc.read_text(encoding="utf-8")
        .replace("Open RAIL-M", "RemovedLicense")
        .replace("OpenRAIL-M", "RemovedLicense")
        .replace("NVIDIA Open Model", "RemovedNvidiaLicense")
        .replace("espeak-ng", "removed-tool"),
        encoding="utf-8",
    )

    errors = verifier.verify_onnx_speech_compliance(root)
    assert any("PacksAndSettingsScreen.kt" in err and "speechPackItems" in err for err in errors), (
        errors
    )
    assert any(
        "PacksAndSettingsScreen.kt" in err and "Giọng nói ngoại tuyến" in err for err in errors
    ), errors
    assert any("WordwayTabsView.swift" in err and "speechPackItems" in err for err in errors), (
        errors
    )
    assert any(
        "WordwayTabsView.swift" in err and "Giọng nói ngoại tuyến" in err for err in errors
    ), errors
    assert any(
        "WordwayTabsView.swift" in err and "speechRecognizer.isAvailable(" in err for err in errors
    ), errors
    assert any("THIRD_PARTY_NOTICE.txt" in err and "Open RAIL-M" in err for err in errors), errors
    assert any("androidApp" in err and "Open RAIL-M" in err for err in errors), errors
    assert any("iosApp" in err and "Open RAIL-M" in err for err in errors), errors
    assert any("THIRD_PARTY_NOTICE.txt" in err and "NVIDIA Open Model" in err for err in errors), (
        errors
    )
    assert any("third-party-licenses.md" in err and "NVIDIA Open Model" in err for err in errors), (
        errors
    )
    assert any("third-party-licenses.md" in err and "espeak-ng" in err for err in errors), errors


def test_onnx_speech_compliance_rejects_missing_pipes_silent_catch_and_mobile_vieneu(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_onnx_speech_tree(tmp_path)

    # 1. Remove a real ONNX pipeline file and strip RmsVadEndpointDetector
    plat_dir = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform"
    (plat_dir / "WhisperOnnxAsrPipeline.kt").unlink()
    feat_kt = plat_dir / "OnnxAudioFeatureExtractor.kt"
    feat_kt.write_text(
        feat_kt.read_text(encoding="utf-8").replace("class RmsVadEndpointDetector", "class OldVad"),
        encoding="utf-8",
    )

    # 2. Inject silent catch (_: Throwable) into AndroidOnnxTtsRunner and AndroidOnnxAsrRunner
    runtime_kt = plat_dir / "AndroidOnnxSpeechRuntime.kt"
    runtime_text = runtime_kt.read_text(encoding="utf-8")
    runtime_text = runtime_text.replace("RmsVadEndpointDetector", "RemovedVad")
    runtime_text = runtime_text.replace("} catch (err: Throwable) {", "} catch (_: Throwable) {")
    runtime_kt.write_text(runtime_text, encoding="utf-8")

    # 3. Strip Settings "Nghe thử" & Onboarding "Giọng nói ngoại tuyến" on both OSes
    settings_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    settings_kt.write_text(
        settings_kt.read_text(encoding="utf-8").replace('"Nghe thử"', '"Phát"'),
        encoding="utf-8",
    )
    onboarding_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt"
    )
    onboarding_kt.write_text(
        onboarding_kt.read_text(encoding="utf-8").replace("Giọng nói ngoại tuyến", "Âm thanh"),
        encoding="utf-8",
    )
    tabs_swift = root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_swift.write_text(
        tabs_swift.read_text(encoding="utf-8").replace('"Nghe thử"', '"Phát"'),
        encoding="utf-8",
    )
    onboarding_swift = root / "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift"
    onboarding_swift.write_text(
        onboarding_swift.read_text(encoding="utf-8").replace("Giọng nói ngoại tuyến", "Âm thanh"),
        encoding="utf-8",
    )

    # 4. Reintroduce removed mobile VieNeu-TTS notice into Android & iOS notices
    android_notice = root / "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    android_notice.write_text(
        android_notice.read_text(encoding="utf-8") + "\n- VieNeu-TTS v3-Nano\n",
        encoding="utf-8",
    )
    ios_notice = root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    ios_notice.write_text(
        ios_notice.read_text(encoding="utf-8") + "\n- tts-vieneu-v3-nano-vi-v1\n",
        encoding="utf-8",
    )

    errors = verifier.verify_onnx_speech_compliance(root)
    assert any("WhisperOnnxAsrPipeline.kt" in err for err in errors), errors
    assert any(
        "OnnxAudioFeatureExtractor.kt" in err and "RmsVadEndpointDetector" in err for err in errors
    ), errors
    assert any(
        "AndroidOnnxSpeechRuntime.kt" in err and "RmsVadEndpointDetector" in err for err in errors
    ), errors
    assert any("AndroidOnnxTtsRunner" in err and "catch (_: Throwable)" in err for err in errors), (
        errors
    )
    assert any("AndroidOnnxAsrRunner" in err and "catch (_: Throwable)" in err for err in errors), (
        errors
    )
    assert any("PacksAndSettingsScreen.kt" in err and "Nghe thử" in err for err in errors), errors
    assert any("WordwayTabsView.swift" in err and "Nghe thử" in err for err in errors), errors
    assert any(
        "OnboardingFlowScreen.kt" in err and "Giọng nói ngoại tuyến" in err for err in errors
    ), errors
    assert any(
        "WordwayOnboardingView.swift" in err and "Giọng nói ngoại tuyến" in err for err in errors
    ), errors
    assert any("androidApp" in err and "VieNeu-TTS" in err for err in errors), errors
    assert any("iosApp" in err and "VieNeu-TTS" in err for err in errors), errors


def _clone_direct_hf_duolingo_ux_tree(tmp_path: Path) -> Path:
    """Copy all files inspected by verify_hf_audio_ux_parity into tmp_path."""
    rel_paths = [
        "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/packs/ModelPackManager.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidSoundEffectsAdapter.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayIcons.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayTheme.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsAuthCoordinator.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/ProgressAndPlayScreen.kt",
        "mobile/iosApp/WordwayApp/IosGuidedUxState.swift",
        "mobile/iosApp/WordwayApp/IosAudioFeedbackAdapter.swift",
        "mobile/iosApp/WordwayApp/WordwayApp.swift",
        "mobile/iosApp/WordwayApp/WordwayIcons.swift",
        "mobile/iosApp/WordwayApp/WordwayTheme.swift",
        "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift",
        "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift",
        "mobile/iosApp/WordwayApp/WordwayAskTabView.swift",
        "mobile/iosApp/WordwayApp/WordwayTabsView.swift",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        assert src.is_file(), f"Expected source file missing: {rel}"
        dst = tmp_path / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    return tmp_path


def test_direct_hf_audio_and_duolingo_ux_passes_repo_and_fails_closed_on_missing_tree(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    assert verifier.verify_hf_audio_ux_parity(REPO_ROOT) == []

    missing_errors = verifier.verify_hf_audio_ux_parity(tmp_path)
    for expected_file in (
        "ModelPackManager.kt",
        "AndroidSoundEffectsAdapter.kt",
        "IosGuidedUxState.swift",
        "IosAudioFeedbackAdapter.swift",
        "MainActivity.kt",
        "WordwayApp.swift",
        "WordwayIcons.kt",
        "WordwayIcons.swift",
        "WordwayTheme.kt",
        "WordwayTheme.swift",
        "MomentsScreen.kt",
        "MomentsAuthCoordinator.kt",
        "WordwayMomentsTabView.swift",
        "OnboardingFlowScreen.kt",
        "WordwayOnboardingView.swift",
        "AskScreen.kt",
        "WordwayAskTabView.swift",
        "ProgressAndPlayScreen.kt",
        "WordwayTabsView.swift",
    ):
        assert any(expected_file in err for err in missing_errors), (expected_file, missing_errors)


def test_direct_hf_speech_packs_rejects_mirror_flag_zip_format_and_pending_checksum(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    clean_root = _clone_direct_hf_duolingo_ux_tree(tmp_path / "clean")
    assert verifier.verify_hf_audio_ux_parity(clean_root) == []

    bad_root = _clone_direct_hf_duolingo_ux_tree(tmp_path / "bad_packs")
    manager_path = (
        bad_root
        / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/packs/ModelPackManager.kt"
    )
    text = manager_path.read_text(encoding="utf-8")

    # 1. Supertonic 3 reverts to requiresCustomMirror = true
    text = text.replace(
        'licenseSpdx = "OpenRAIL-M",\n                requiresCustomMirror = false,',
        'licenseSpdx = "OpenRAIL-M",\n                requiresCustomMirror = true,',
        1,
    )
    # 2. Zipformer VI reverts archiveFormat back to ZIP_ARCHIVE and pending- checksum placeholder
    text = text.replace(
        "packRole = ModelPackRole.SPEECH_ASR,\n"
        "                archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,\n"
        "                extractedSizeBytes = 77_371_172L,",
        "packRole = ModelPackRole.SPEECH_ASR,\n"
        "                archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,\n"
        "                extractedSizeBytes = 77_371_172L,",
        1,
    )
    text = text.replace(
        'checksumSha256 = "ec1df0ccc9265b95bdbe32026cd15c684cf40ec8eeb201e0ba7867b320615ab0",',
        'checksumSha256 = "pending-zipformer-vi-v1",',
        1,
    )
    # 3. Whisper Base empties remoteFiles
    text = text.replace(
        "remoteFiles = whisperBaseRemoteFiles,",
        "remoteFiles = listOf(),",
        1,
    )
    # 4. Reintroducing deleted mobile VieNeu-TTS constant must fail closed
    text += '\nprivate const val SPEECH_TTS_VIENEU_NANO_PACK_ID = "tts-vieneu-v3-nano-vi-v1"\n'
    manager_path.write_text(text, encoding="utf-8")

    errors = verifier.verify_hf_audio_ux_parity(bad_root)
    assert any(
        "tts-supertonic3-multilang-v1" in err and "requiresCustomMirror = false" in err
        for err in errors
    ), errors
    assert any(
        "asr-zipformer-vi-30m-v1" in err and "MULTI_FILE_MANIFEST" in err for err in errors
    ), errors
    assert any("asr-zipformer-vi-30m-v1" in err and "pending-" in err for err in errors), errors
    assert any("asr-whisper-base-multilang-v1" in err and "remoteFiles" in err for err in errors), (
        errors
    )
    assert any("SPEECH_TTS_VIENEU_NANO_PACK_ID" in err for err in errors), errors


def test_gapless_bgm_and_soft_ducking_rejects_zero_ducking_mediaplayer_and_missing_lifecycle(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_direct_hf_duolingo_ux_tree(tmp_path)

    android_audio = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "AndroidSoundEffectsAdapter.kt"
    )
    android_audio.write_text(
        android_audio.read_text(encoding="utf-8")
        .replace(
            "if (track.state == AudioTrack.STATE_UNINITIALIZED)",
            "if (track.state != AudioTrack.STATE_INITIALIZED)",
            1,
        )
        .replace("DEFAULT_BGM_VOLUME: Float = 0.45f", "DEFAULT_BGM_VOLUME: Float = 0.25f")
        .replace("DUCKED_BGM_VOLUME: Float = 0.10f", "DUCKED_BGM_VOLUME: Float = 0.0f")
        .replace("setLoopPoints", "legacyLoop")
        + "\n// MediaPlayer fallback\n",
        encoding="utf-8",
    )

    guided_swift = root / "mobile/iosApp/WordwayApp/IosGuidedUxState.swift"
    guided_swift.write_text(
        guided_swift.read_text(encoding="utf-8")
        .replace("activeBgmVolume: Float = 0.45", "activeBgmVolume: Float = 0.25")
        .replace("duckedBgmVolume: Float = 0.10", "duckedBgmVolume: Float = 0.0"),
        encoding="utf-8",
    )

    ios_audio = root / "mobile/iosApp/WordwayApp/IosAudioFeedbackAdapter.swift"
    ios_audio.write_text(
        ios_audio.read_text(encoding="utf-8").replace(
            "IosSoundResourceCatalog.duckedBgmVolume",
            "0.0",
        ),
        encoding="utf-8",
    )

    main_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
    main_kt.write_text(
        main_kt.read_text(encoding="utf-8").replace("setAppForeground(true)", "noop()"),
        encoding="utf-8",
    )

    app_swift = root / "mobile/iosApp/WordwayApp/WordwayApp.swift"
    app_swift.write_text(
        app_swift.read_text(encoding="utf-8").replace("setAppForeground(true)", "noop()"),
        encoding="utf-8",
    )

    errors = verifier.verify_hf_audio_ux_parity(root)
    assert any("STATE_UNINITIALIZED" in err for err in errors), errors
    assert any("STATE_NO_STATIC_DATA" in err for err in errors), errors
    assert any("DEFAULT_BGM_VOLUME = 0.45f" in err for err in errors), errors
    assert any("DUCKED_BGM_VOLUME = 0.10f" in err for err in errors), errors
    assert any("setLoopPoints" in err for err in errors), errors
    assert any("MediaPlayer" in err for err in errors), errors
    assert any("activeBgmVolume: Float = 0.45" in err for err in errors), errors
    assert any("duckedBgmVolume: Float = 0.10" in err for err in errors), errors
    assert any(
        "IosAudioFeedbackAdapter.swift" in err and "duckedBgmVolume" in err for err in errors
    ), errors
    assert any("MainActivity.kt" in err and "setAppForeground" in err for err in errors), errors
    assert any("WordwayApp.swift" in err and "setAppForeground" in err for err in errors), errors


def test_duolingo_ux_and_navigation_rejects_missing_google_logo_bottom_bar_and_camera_scenario(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_direct_hf_duolingo_ux_tree(tmp_path)

    icons_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayIcons.kt"
    icons_kt.write_text(
        icons_kt.read_text(encoding="utf-8")
        .replace("fun WordwayGoogleLogoIcon(", "fun RemovedGoogleIcon(")
        .replace("fun WordwayFlameIcon(", "fun RemovedFlameIcon(")
        .replace("fun WordwayTabCameraIcon(", "fun RemovedCameraTabIcon("),
        encoding="utf-8",
    )

    icons_swift = root / "mobile/iosApp/WordwayApp/WordwayIcons.swift"
    icons_swift.write_text(
        icons_swift.read_text(encoding="utf-8")
        .replace("struct WordwayGoogleLogoIcon", "struct RemovedGoogleIcon")
        .replace("struct WordwayFlameIcon", "struct RemovedFlameIcon")
        .replace("struct WordwayTabSettingsIcon", "struct RemovedSettingsTabIcon"),
        encoding="utf-8",
    )

    theme_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayTheme.kt"
    theme_kt.write_text(
        theme_kt.read_text(encoding="utf-8").replace(
            "fun WordwayBottomNavBar(", "fun WordwayLegacyPillBar("
        ),
        encoding="utf-8",
    )

    theme_swift = root / "mobile/iosApp/WordwayApp/WordwayTheme.swift"
    theme_swift.write_text(
        theme_swift.read_text(encoding="utf-8").replace(
            "struct WordwayBottomTabBar", "struct WordwayLegacyPillBar"
        ),
        encoding="utf-8",
    )

    moments_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt"
    moments_kt.write_text(
        moments_kt.read_text(encoding="utf-8")
        .replace("WordwayGoogleSignInButton(", "WordwaySecondaryButton(")
        .replace("Đăng nhập hoặc tạo Moments", "Tạo mới"),
        encoding="utf-8",
    )

    moments_swift = root / "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift"
    moments_swift.write_text(
        moments_swift.read_text(encoding="utf-8")
        .replace("WordwayGoogleLogoIcon", "RemovedGoogleLogo")
        .replace("— hoặc —", "or"),
        encoding="utf-8",
    )

    onboarding_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt"
    )
    onboarding_kt.write_text(
        onboarding_kt.read_text(encoding="utf-8").replace("Chạy ngoại tuyến ngay", "Bỏ qua"),
        encoding="utf-8",
    )

    onboarding_swift = root / "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift"
    onboarding_swift.write_text(
        onboarding_swift.read_text(encoding="utf-8").replace(
            "Đã có tài khoản? Đăng nhập", "Quay lại"
        ),
        encoding="utf-8",
    )

    ask_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
    ask_kt.write_text(
        ask_kt.read_text(encoding="utf-8").replace('label = "Thư viện"', 'label = "Tình huống"')
        + '\nprivate const val LEAKED_SHEET = "Hội thoại tình huống"\n',
        encoding="utf-8",
    )

    ask_swift = root / "mobile/iosApp/WordwayApp/WordwayAskTabView.swift"
    ask_swift.write_text(
        ask_swift.read_text(encoding="utf-8").replace(
            'Text("Thư viện")',
            'Text("Tình huống")',
        )
        + '\nprivate let leakedSheet = "Hội thoại tình huống"\n',
        encoding="utf-8",
    )

    play_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/ProgressAndPlayScreen.kt"
    )
    play_kt.write_text(
        play_kt.read_text(encoding="utf-8")
        + '\nprivate const val LEAKED_SCENARIO = "Hội thoại tình huống"\n'
        + "private fun ScenarioConversationOverlay() = Unit\n",
        encoding="utf-8",
    )

    tabs_swift = root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_swift.write_text(
        tabs_swift.read_text(encoding="utf-8")
        + '\nprivate let leakedScenario = "Hội thoại tình huống"\n'
        + "private var showScenarioSheet = false\n",
        encoding="utf-8",
    )

    errors = verifier.verify_hf_audio_ux_parity(root)
    assert any("WordwayIcons.kt" in err and "WordwayGoogleLogoIcon" in err for err in errors), (
        errors
    )
    assert any("WordwayIcons.kt" in err and "WordwayFlameIcon" in err for err in errors), errors
    assert any("WordwayIcons.kt" in err and "WordwayTabCameraIcon" in err for err in errors), errors
    assert any("WordwayIcons.swift" in err and "WordwayGoogleLogoIcon" in err for err in errors), (
        errors
    )
    assert any("WordwayIcons.swift" in err and "WordwayFlameIcon" in err for err in errors), errors
    assert any("WordwayIcons.swift" in err and "WordwayTabSettingsIcon" in err for err in errors), (
        errors
    )
    assert any("WordwayTheme.kt" in err and "WordwayBottomNavBar" in err for err in errors), errors
    assert any("WordwayTheme.swift" in err and "WordwayBottomTabBar" in err for err in errors), (
        errors
    )
    assert any("MomentsScreen.kt" in err and "WordwayGoogle" in err for err in errors), errors
    assert any(
        "MomentsScreen.kt" in err and "Đăng nhập hoặc tạo Moments" in err for err in errors
    ), errors
    assert any(
        "WordwayMomentsTabView.swift" in err and "WordwayGoogleLogoIcon" in err for err in errors
    ), errors
    assert any("WordwayMomentsTabView.swift" in err and "— hoặc —" in err for err in errors), errors
    assert any(
        "OnboardingFlowScreen.kt" in err and "Chạy ngoại tuyến ngay" in err for err in errors
    ), errors
    assert any(
        "WordwayOnboardingView.swift" in err and "Đã có tài khoản? Đăng nhập" in err
        for err in errors
    ), errors
    assert any("AskScreen.kt" in err and "Tình huống" in err for err in errors), errors
    assert any("AskScreen.kt" in err and "Hội thoại tình huống" in err for err in errors), errors
    assert any("WordwayAskTabView.swift" in err and "Tình huống" in err for err in errors), errors
    assert any(
        "WordwayAskTabView.swift" in err and "Hội thoại tình huống" in err for err in errors
    ), errors
    assert any(
        "ProgressAndPlayScreen.kt" in err and "Hội thoại tình huống" in err for err in errors
    ), errors
    assert any(
        "ProgressAndPlayScreen.kt" in err and "ScenarioConversationOverlay" in err for err in errors
    ), errors
    assert any(
        "WordwayTabsView.swift" in err and "Hội thoại tình huống" in err for err in errors
    ), errors
    assert any("WordwayTabsView.swift" in err and "showScenarioSheet" in err for err in errors), (
        errors
    )


def test_moments_auth_rejects_reintroduced_age_gate_and_missing_unified_ui(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_moments_auth_tree(tmp_path)

    moments_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt"
    moments_kt.write_text(
        moments_kt.read_text(encoding="utf-8")
        .replace("Đăng nhập hoặc tạo Moments", "Đăng ký cũ")
        .replace("Email của bạn", "Địa chỉ")
        .replace("Gửi mã", "Yêu cầu")
        .replace('"Tiếp tục"', '"Gửi đi"')
        + '\nval dob = "date_of_birth"\nval err = "AGE_GATE_UNDER_16"\nval tab = MomentsAuthTab\n',
        encoding="utf-8",
    )

    coord_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsAuthCoordinator.kt"
    )
    coord_kt.write_text(
        coord_kt.read_text(encoding="utf-8").replace("signInWithProvider(", "legacySignUp(")
        + "\nfun validateSignUpEligibility() = Unit\n",
        encoding="utf-8",
    )

    moments_swift = root / "mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift"
    moments_swift.write_text(
        moments_swift.read_text(encoding="utf-8")
        .replace("Đăng nhập hoặc tạo Moments", "Đăng ký cũ")
        .replace("Email của bạn", "Địa chỉ")
        .replace("Gửi mã", "Yêu cầu")
        .replace('"Tiếp tục"', '"Gửi đi"')
        + '\nlet dob = "date_of_birth"\nlet err = "AGE_GATE_UNDER_16"\n',
        encoding="utf-8",
    )

    errors = verifier.verify_moments_native_auth(root)
    assert any(
        "MomentsScreen.kt" in err and "Đăng nhập hoặc tạo Moments" in err for err in errors
    ), errors
    assert any("MomentsScreen.kt" in err and "Email của bạn" in err for err in errors), errors
    assert any("MomentsScreen.kt" in err and "Gửi mã" in err for err in errors), errors
    assert any("MomentsScreen.kt" in err and '"Tiếp tục"' in err for err in errors), errors
    assert any("MomentsScreen.kt" in err and "date_of_birth" in err for err in errors), errors
    assert any("MomentsScreen.kt" in err and "AGE_GATE_UNDER_16" in err for err in errors), errors
    assert any("MomentsScreen.kt" in err and "MomentsAuthTab" in err for err in errors), errors
    assert any(
        "MomentsAuthCoordinator.kt" in err and "signInWithProvider(" in err for err in errors
    ), errors
    assert any(
        "MomentsAuthCoordinator.kt" in err and "validateSignUpEligibility" in err for err in errors
    ), errors
    assert any(
        "WordwayMomentsTabView.swift" in err and "Đăng nhập hoặc tạo Moments" in err
        for err in errors
    ), errors
    assert any("WordwayMomentsTabView.swift" in err and "date_of_birth" in err for err in errors), (
        errors
    )
    assert any(
        "WordwayMomentsTabView.swift" in err and "AGE_GATE_UNDER_16" in err for err in errors
    ), errors


def _clone_unified_ux_tree(tmp_path: Path) -> Path:
    """Copy all files inspected by verify_unified_ux_parity into tmp_path."""
    rel_paths = [
        "server/migrations/004_moments_drop_age_gate.sql",
        "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/5.sqm",
        "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/6.sqm",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayAppShell.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/CollectionScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayPhotoCropSheet.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayLivingKit.kt",
        "mobile/iosApp/WordwayApp/WordwayTheme.swift",
        "mobile/iosApp/WordwayApp/WordwayTabsView.swift",
        "mobile/iosApp/WordwayApp/WordwayPhotoCropSheet.swift",
        "mobile/iosApp/WordwayApp/IosGuidedUxState.swift",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        assert src.is_file(), f"Expected source file missing: {rel}"
        dst = tmp_path / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    return tmp_path


def test_unified_ux_parity_passes_repo_and_fails_closed_on_missing_tree(tmp_path: Path) -> None:
    verifier = _load_verifier()
    assert verifier.verify_unified_ux_parity(REPO_ROOT) == []

    missing_errors = verifier.verify_unified_ux_parity(tmp_path)
    for expected_file in (
        "004_moments_drop_age_gate.sql",
        "5.sqm",
        "6.sqm",
        "mobile/shared/src/commonMain",
        "WordwayAppShell.kt",
        "CollectionScreen.kt",
        "WordwayPhotoCropSheet.kt",
        "WordwayLivingKit.kt",
        "WordwayTheme.swift",
        "WordwayTabsView.swift",
        "WordwayPhotoCropSheet.swift",
        "IosGuidedUxState.swift",
    ):
        assert any(expected_file in err for err in missing_errors), (expected_file, missing_errors)


def test_unified_ux_parity_rejects_migration_and_nav_detail_regressions(tmp_path: Path) -> None:
    verifier = _load_verifier()
    clean_root = _clone_unified_ux_tree(tmp_path / "clean")
    assert verifier.verify_unified_ux_parity(clean_root) == []

    root = _clone_unified_ux_tree(tmp_path / "regressed")
    (root / "server/migrations/004_moments_drop_age_gate.sql").write_text(
        "SELECT 1;\n", encoding="utf-8"
    )
    (root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/5.sqm").write_text(
        "SELECT 1;\n", encoding="utf-8"
    )
    (root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/6.sqm").write_text(
        "SELECT 1;\n", encoding="utf-8"
    )
    (
        root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/ScenarioSessions.sq"
    ).write_text("CREATE TABLE scenario_sessions (id TEXT);\n", encoding="utf-8")
    readded_catalog = (
        root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/scenarios/"
        "CuratedScenarioCatalog.kt"
    )
    readded_catalog.parent.mkdir(parents=True, exist_ok=True)
    readded_catalog.write_text("object CuratedScenarioCatalog\n", encoding="utf-8")

    shell_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayAppShell.kt"
    shell_kt.write_text(
        shell_kt.read_text(encoding="utf-8")
        .replace('"Học tập"', '"Ôn tập"')
        .replace('"Cài đặt"', '"Khác"')
        .replace("BackHandler", "RemovedBack")
        .replace("CAMERA_HERO_BUTTON_SIZE_DP", "LEGACY_BUTTON_DP"),
        encoding="utf-8",
    )

    coll_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/CollectionScreen.kt"
    coll_kt.write_text(
        coll_kt.read_text(encoding="utf-8")
        .replace("CardPhotoZoomOverlay", "RemovedZoom")
        .replace('"Gửi bạn"', '"Chia sẻ"')
        .replace('"Đổi ảnh"', '"Ảnh cũ"'),
        encoding="utf-8",
    )

    crop_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayPhotoCropSheet.kt"
    )
    crop_kt.write_text(
        crop_kt.read_text(encoding="utf-8").replace("Tách nhãn dán vật thể", "Cắt thường"),
        encoding="utf-8",
    )

    living_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayLivingKit.kt"
    )
    living_kt.write_text(
        living_kt.read_text(encoding="utf-8")
        .replace("fun WordwayThinkingSphereOverlay(", "fun WordwayThinkingEdgeGlowOverlay(")
        .replace("projectFibonacciSphereDots", "removedProjectDots"),
        encoding="utf-8",
    )

    theme_swift = root / "mobile/iosApp/WordwayApp/WordwayTheme.swift"
    theme_swift.write_text(
        theme_swift.read_text(encoding="utf-8")
        .replace('"Học tập"', '"Ôn tập"')
        .replace('"Cài đặt"', '"Khác"')
        .replace("struct WordwayPhotoZoomLightbox", "struct RemovedLightbox")
        .replace("struct WordwayThinkingSphereOverlay", "struct WordwayThinkingEdgeGlowOverlay")
        .replace("WordwayHeroCameraButtonStyle", "RemovedCameraStyle"),
        encoding="utf-8",
    )

    tabs_swift = root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_swift.write_text(
        tabs_swift.read_text(encoding="utf-8")
        .replace('"Học tập"', '"Ôn tập"')
        .replace('"Cài đặt"', '"Khác"')
        .replace('"Gửi bạn"', '"Chia sẻ"')
        .replace('"Đổi ảnh"', '"Ảnh cũ"')
        .replace("WordwayPhotoZoomLightbox", "RemovedLightbox")
        .replace("IosPreOnboardingAuthFlow", "RemovedFlow"),
        encoding="utf-8",
    )

    crop_swift = root / "mobile/iosApp/WordwayApp/WordwayPhotoCropSheet.swift"
    crop_swift.write_text(
        crop_swift.read_text(encoding="utf-8").replace("Tách nhãn dán vật thể", "Cắt thường"),
        encoding="utf-8",
    )

    guided_swift = root / "mobile/iosApp/WordwayApp/IosGuidedUxState.swift"
    guided_swift.write_text(
        guided_swift.read_text(encoding="utf-8")
        .replace("struct IosPreOnboardingAuthFlow", "struct RemovedPreOnboardingFlow")
        .replace("IosFibonacciSphereProjector", "RemovedProjector"),
        encoding="utf-8",
    )

    errors = verifier.verify_unified_ux_parity(root)
    assert any("accounts_age_16_plus_check" in err for err in errors), errors
    assert any("date_of_birth DROP NOT NULL" in err for err in errors), errors
    assert any("5.sqm" in err and "total_xp" in err for err in errors), errors
    assert any("6.sqm" in err and "scenario_sessions" in err for err in errors), errors
    assert any("ScenarioSessions.sq" in err for err in errors), errors
    assert any("CuratedScenarioCatalog.kt" in err for err in errors), errors
    assert any("WordwayAppShell.kt" in err and "Học tập" in err for err in errors), errors
    assert any("WordwayAppShell.kt" in err and "Cài đặt" in err for err in errors), errors
    assert any("WordwayAppShell.kt" in err and "BackHandler" in err for err in errors), errors
    assert any(
        "WordwayAppShell.kt" in err and "CAMERA_HERO_BUTTON_SIZE_DP" in err for err in errors
    ), errors
    assert any("CollectionScreen.kt" in err and "CardPhotoZoomOverlay" in err for err in errors), (
        errors
    )
    assert any("CollectionScreen.kt" in err and "Gửi bạn" in err for err in errors), errors
    assert any("CollectionScreen.kt" in err and "Đổi ảnh" in err for err in errors), errors
    assert any(
        "WordwayPhotoCropSheet.kt" in err and "Tách nhãn dán vật thể" in err for err in errors
    ), errors
    assert any(
        "WordwayLivingKit.kt" in err and "WordwayThinkingSphereOverlay" in err for err in errors
    ), errors
    assert any(
        "WordwayLivingKit.kt" in err and "projectFibonacciSphereDots" in err for err in errors
    ), errors
    assert any(
        "WordwayLivingKit.kt" in err and "WordwayThinkingEdgeGlowOverlay" in err for err in errors
    ), errors
    assert any("WordwayTheme.swift" in err and "Học tập" in err for err in errors), errors
    assert any(
        "WordwayTheme.swift" in err and "WordwayPhotoZoomLightbox" in err for err in errors
    ), errors
    assert any(
        "WordwayTheme.swift" in err and "WordwayThinkingSphereOverlay" in err for err in errors
    ), errors
    assert any(
        "WordwayTheme.swift" in err and "WordwayThinkingEdgeGlowOverlay" in err for err in errors
    ), errors
    assert any(
        "WordwayTheme.swift" in err and "WordwayHeroCameraButtonStyle" in err for err in errors
    ), errors
    assert any("WordwayTabsView.swift" in err and "Gửi bạn" in err for err in errors), errors
    assert any("WordwayTabsView.swift" in err and "Đổi ảnh" in err for err in errors), errors
    assert any(
        "WordwayTabsView.swift" in err and "IosPreOnboardingAuthFlow" in err for err in errors
    ), errors
    assert any(
        "WordwayPhotoCropSheet.swift" in err and "Tách nhãn dán vật thể" in err for err in errors
    ), errors
    assert any(
        "IosGuidedUxState.swift" in err and "IosPreOnboardingAuthFlow" in err for err in errors
    ), errors
    assert any(
        "IosGuidedUxState.swift" in err and "IosFibonacciSphereProjector" in err for err in errors
    ), errors


def test_espeak_guard_allows_benign_english_identifiers_while_blocking_real_espeak(
    tmp_path: Path,
) -> None:
    """Regression test (#116): camelCase identifiers like exampleSpeaking must not false-positive."""
    verifier = _load_verifier()
    root = _clone_onnx_speech_tree(tmp_path)

    benign_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/BenignSpeakerUi.kt"
    benign_kt.write_text(
        "val exampleSpeaking = true\nval useSpeaker = false\nval activeSpeakingKey = null\n",
        encoding="utf-8",
    )
    assert verifier.verify_onnx_speech_compliance(root) == []

    for token in ("eSpeak", "espeak-ng", "FakeEspeakBridge", "-lespeak-ng", "libespeak.so"):
        assert verifier.ESPEAK_FORBIDDEN_PATTERN.search(token) is not None, token
    for benign in ("exampleSpeaking", "useSpeaker", "activeSpeaking", "voiceSpeaker"):
        assert verifier.ESPEAK_FORBIDDEN_PATTERN.search(benign) is None, benign


def _clone_adr0014_tree(tmp_path: Path) -> Path:
    """Copy all files inspected by verify_adr0014_parity into tmp_path."""
    rel_paths = [
        "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/WordwayDisplayLabels.kt",
        "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ProficiencyScale.kt",
        "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/speech/TtsOrchestrator.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidCameraController.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidOnnxSpeechRuntime.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/Supertonic3OnnxTtsPipeline.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt",
        "mobile/iosApp/WordwayApp/IosGuidedUxState.swift",
        "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift",
        "mobile/iosApp/WordwayApp/WordwayTabsView.swift",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        assert src.is_file(), f"Expected source file missing: {rel}"
        dst = tmp_path / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    return tmp_path


def test_adr0014_parity_passes_repo_and_fails_closed_on_missing_tree(tmp_path: Path) -> None:
    verifier = _load_verifier()
    assert verifier.verify_adr0014_parity(REPO_ROOT) == []

    missing_errors = verifier.verify_adr0014_parity(tmp_path)
    for expected_file in (
        "WordwayDisplayLabels.kt",
        "ProficiencyScale.kt",
        "TtsOrchestrator.kt",
        "AndroidCameraController.kt",
        "AskScreen.kt",
        "AndroidOnnxSpeechRuntime.kt",
        "Supertonic3OnnxTtsPipeline.kt",
        "OnboardingFlowScreen.kt",
        "PacksAndSettingsScreen.kt",
        "IosGuidedUxState.swift",
        "WordwayOnboardingView.swift",
        "WordwayTabsView.swift",
    ):
        assert any(expected_file in err for err in missing_errors), (expected_file, missing_errors)


def test_adr0014_rejects_gemma4_thinking_label_and_missing_kmp_scale_or_tts_cancellation(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    clean_root = _clone_adr0014_tree(tmp_path / "clean")
    assert verifier.verify_adr0014_parity(clean_root) == []

    root = _clone_adr0014_tree(tmp_path / "regressed")
    labels_kt = (
        root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/WordwayDisplayLabels.kt"
    )
    labels_kt.write_text(
        labels_kt.read_text(encoding="utf-8")
        .replace(
            '"Đang phân tích ảnh trên máy..."',
            '"Gemma 4 đang phân tích ảnh trên máy..."',
        )
        .replace(
            "TargetLanguage.FR,\n        )",
            "TargetLanguage.FR,\n            TargetLanguage.ZH,\n        )",
        ),
        encoding="utf-8",
    )

    scale_kt = (
        root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ProficiencyScale.kt"
    )
    scale_kt.write_text(
        scale_kt.read_text(encoding="utf-8")
        .replace('"JLPT"', '"CEFR_ALT"')
        .replace('"TOPIK"', '"CEFR_ALT"')
        .replace('"TOPIK 5–6"', '"C1"'),
        encoding="utf-8",
    )

    tts_kt = (
        root
        / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/speech/TtsOrchestrator.kt"
    )
    tts_kt.write_text(
        tts_kt.read_text(encoding="utf-8")
        .replace("fun claimPlaybackGeneration(", "fun removedClaim(")
        .replace("suspend fun runSingleFlight(", "suspend fun removedSingleFlight(")
        .replace("isSynthesizing", "removedSynthFlag"),
        encoding="utf-8",
    )

    errors = verifier.verify_adr0014_parity(root)
    assert any("WordwayDisplayLabels.kt" in err and "Gemma 4" in err for err in errors), errors
    assert any("TargetLanguage.ZH" in err for err in errors), errors
    assert any("ProficiencyScale.kt" in err and '"JLPT"' in err for err in errors), errors
    assert any("ProficiencyScale.kt" in err and '"TOPIK"' in err for err in errors), errors
    assert any("ProficiencyScale.kt" in err and '"TOPIK 5–6"' in err for err in errors), errors
    assert any(
        "TtsOrchestrator.kt" in err and "claimPlaybackGeneration" in err for err in errors
    ), errors
    assert any("TtsOrchestrator.kt" in err and "runSingleFlight" in err for err in errors), errors
    assert any("TtsOrchestrator.kt" in err and "isSynthesizing" in err for err in errors), errors


def test_adr0014_rejects_surfaceview_camera_and_missing_fast_tts_or_cjk_chunking(
    tmp_path: Path,
) -> None:
    verifier = _load_verifier()
    root = _clone_adr0014_tree(tmp_path)

    camera_kt = (
        root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidCameraController.kt"
    )
    camera_kt.write_text(
        camera_kt.read_text(encoding="utf-8")
        .replace('"COMPATIBLE"', '"PERFORMANCE"')
        .replace("fun capturePreviewSnapshotBitmap(", "fun removedSnapshot("),
        encoding="utf-8",
    )

    ask_kt = root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
    ask_kt.write_text(
        ask_kt.read_text(encoding="utf-8").replace(
            "capturePreviewSnapshotBitmap(", "removedSnapshot("
        ),
        encoding="utf-8",
    )

    runtime_kt = (
        root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidOnnxSpeechRuntime.kt"
    )
    runtime_kt.write_text(
        runtime_kt.read_text(encoding="utf-8")
        .replace("OptLevel.ALL_OPT", "OptLevel.BASIC_OPT")
        .replace("OrtProvider.XNNPACK", "OrtProvider.CPU")
        .replace("TtsPcmLruCache", "RemovedPcmCache")
        .replace("AtomicLong", "AtomicBoolean")
        .replace(
            "track.state == AudioTrack.STATE_UNINITIALIZED",
            "track.state != AudioTrack.STATE_INITIALIZED",
        ),
        encoding="utf-8",
    )

    supertonic_kt = (
        root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/Supertonic3OnnxTtsPipeline.kt"
    )
    supertonic_kt.write_text(
        supertonic_kt.read_text(encoding="utf-8")
        .replace("resolveDiffusionSteps", "removedStepCount")
        .replace("。", ".")
        .replace("！", "!")
        .replace("？", "?")
        .replace("、", ","),
        encoding="utf-8",
    )

    errors = verifier.verify_adr0014_parity(root)
    assert any("AndroidCameraController.kt" in err and "PERFORMANCE" in err for err in errors), (
        errors
    )
    assert any("AndroidCameraController.kt" in err and "COMPATIBLE" in err for err in errors), (
        errors
    )
    assert any(
        "AndroidCameraController.kt" in err and "capturePreviewSnapshotBitmap" in err
        for err in errors
    ), errors
    assert any("AskScreen.kt" in err and "capturePreviewSnapshotBitmap" in err for err in errors), (
        errors
    )
    assert any("AndroidOnnxSpeechRuntime.kt" in err and "ALL_OPT" in err for err in errors), errors
    assert any("AndroidOnnxSpeechRuntime.kt" in err and "XNNPACK" in err for err in errors), errors
    assert any("playStaticTrack()" in err and "STATE_UNINITIALIZED" in err for err in errors), (
        errors
    )
    assert any(
        "AndroidOnnxSpeechRuntime.kt" in err and "TtsPcmLruCache" in err for err in errors
    ), errors
    assert any("AndroidOnnxSpeechRuntime.kt" in err and "AtomicLong" in err for err in errors), (
        errors
    )
    assert any(
        "Supertonic3OnnxTtsPipeline.kt" in err and "resolveDiffusionSteps" in err for err in errors
    ), errors
    assert any("Supertonic3OnnxTtsPipeline.kt" in err and "。" in err for err in errors), errors
    assert any("Supertonic3OnnxTtsPipeline.kt" in err and "、" in err for err in errors), errors


def test_adr0014_rejects_zh_exposure_in_android_and_ios_language_pickers(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_adr0014_tree(tmp_path)

    onboarding_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt"
    )
    onboarding_kt.write_text(
        onboarding_kt.read_text(encoding="utf-8").replace(
            "WordwayDisplayLabels.supportedV1TargetLanguages",
            "TargetLanguage.entries",
        ),
        encoding="utf-8",
    )

    settings_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    settings_kt.write_text(
        settings_kt.read_text(encoding="utf-8").replace(
            "WordwayDisplayLabels.supportedV1TargetLanguages",
            "TargetLanguage.entries",
        ),
        encoding="utf-8",
    )

    guided_swift = root / "mobile/iosApp/WordwayApp/IosGuidedUxState.swift"
    guided_swift.write_text(
        guided_swift.read_text(encoding="utf-8")
        .replace("[.en, .ja, .ko, .fr]", "[.en, .ja, .ko, .zh, .fr]")
        .replace("enum IosProficiencyScale", "enum RemovedScale")
        .replace("defaultPointCount: Int = 144", "defaultPointCount: Int = 180"),
        encoding="utf-8",
    )

    onboarding_swift = root / "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift"
    onboarding_swift.write_text(
        onboarding_swift.read_text(encoding="utf-8").replace(
            "IosOnboardingLanguage.supportedV1Languages",
            "IosOnboardingLanguage.allCases",
        ),
        encoding="utf-8",
    )

    tabs_swift = root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_swift.write_text(
        tabs_swift.read_text(encoding="utf-8").replace(
            "WordwayDisplayLabels.shared.supportedV1TargetLanguages",
            "[.en, .ja, .ko, .zh, .fr]",
        ),
        encoding="utf-8",
    )

    errors = verifier.verify_adr0014_parity(root)
    assert any(
        "OnboardingFlowScreen.kt" in err and "supportedV1TargetLanguages" in err for err in errors
    ), errors
    assert any("OnboardingFlowScreen.kt" in err and "ZH" in err for err in errors), errors
    assert any(
        "PacksAndSettingsScreen.kt" in err and "supportedV1TargetLanguages" in err for err in errors
    ), errors
    assert any("PacksAndSettingsScreen.kt" in err and "ZH" in err for err in errors), errors
    assert any("IosGuidedUxState.swift" in err and ".zh" in err for err in errors), errors
    assert any(
        "IosGuidedUxState.swift" in err and "IosProficiencyScale" in err for err in errors
    ), errors
    assert any("IosGuidedUxState.swift" in err and "144" in err for err in errors), errors
    assert any(
        "WordwayOnboardingView.swift" in err and "supportedV1Languages" in err for err in errors
    ), errors
    assert any("WordwayOnboardingView.swift" in err and "allCases" in err for err in errors), errors
    assert any(
        "WordwayTabsView.swift" in err and "supportedV1TargetLanguages" in err for err in errors
    ), errors
    assert any("WordwayTabsView.swift" in err and ".zh" in err for err in errors), errors


def _clone_adr0015_tree(tmp_path: Path) -> Path:
    """Copy all files inspected by verify_adr0015_parity into tmp_path."""
    rel_paths = [
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "GoogleAiEdgeLiteRtAdapter.kt",
        "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/engine/"
        "LiteRtBilingualPromptCodec.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "AndroidMagicTouchStickerProcessor.kt",
        "mobile/gradle/libs.versions.toml",
        "mobile/androidApp/build.gradle.kts",
        "mobile/androidApp/src/main/AndroidManifest.xml",
        "THIRD_PARTY_NOTICE.txt",
        "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
        "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt",
        "docs/release/third-party-licenses.md",
        "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ask/AskSession.kt",
        "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt",
        "mobile/iosApp/WordwayApp/WordwayTabsView.swift",
        "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/7.sqm",
    ]
    for rel in rel_paths:
        src = REPO_ROOT / rel
        assert src.is_file(), f"Expected source file missing: {rel}"
        dst = tmp_path / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    return tmp_path


def test_adr0015_missing_fails(tmp_path: Path) -> None:
    verifier = _load_verifier()
    assert verifier.verify_adr0015_parity(REPO_ROOT) == []

    missing_errors = verifier.verify_adr0015_parity(tmp_path)
    for expected in (
        "GoogleAiEdgeLiteRtAdapter.kt",
        "LiteRtBilingualPromptCodec.kt",
        "AndroidMagicTouchStickerProcessor.kt",
        "libs.versions.toml",
        "build.gradle.kts",
        "AndroidManifest.xml",
        "THIRD_PARTY_NOTICE.txt",
        "third-party-licenses.md",
        "mobile/androidApp/src/main",
        "mobile/iosApp/WordwayApp",
        "AskSession.kt",
        "PacksAndSettingsScreen.kt",
        "WordwayTabsView.swift",
        "7.sqm",
    ):
        assert any(expected in err for err in missing_errors), (expected, missing_errors)


def test_adr0015_gpu_and_prompt(tmp_path: Path) -> None:
    verifier = _load_verifier()
    clean_root = _clone_adr0015_tree(tmp_path / "clean")
    assert verifier.verify_adr0015_parity(clean_root) == []

    root = _clone_adr0015_tree(tmp_path / "regressed")
    adapter_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "GoogleAiEdgeLiteRtAdapter.kt"
    )
    adapter_text = adapter_kt.read_text(encoding="utf-8")
    adapter_text = (
        adapter_text.replace('"ranchu",', '"mt67", "mali-g57",').replace(
            "BackendStrategy.GPU,\n                        BackendStrategy.CPU_WITH_AUDIO,",
            "BackendStrategy.CPU_WITH_AUDIO,\n                        BackendStrategy.GPU,",
        )
        + '\nprivate fun runAtLowerThreadPriority() { File("/vendor/lib64/libOpenCL.so") }\n'
    )
    adapter_kt.write_text(adapter_text, encoding="utf-8")

    codec_kt = (
        root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/engine/"
        "LiteRtBilingualPromptCodec.kt"
    )
    codec_text = codec_kt.read_text(encoding="utf-8")
    codec_text = (
        codec_text.replace(
            'lines.add("Example:")',
            'lines.add("NEXT: <follow up>")\n        lines.add("Example:")',
        )
        .replace("emitCardImmediately = true", "emitCardImmediately = false")
        .replace(
            "EngineAskEvent.CardCandidatesReady(\n"
            "                                    askId = request.askId,\n"
            "                                    responseId = responseId,\n"
            "                                    candidates = deduped,\n"
            "                                ),",
            "",
        )
    )
    codec_kt.write_text(codec_text, encoding="utf-8")

    errors = verifier.verify_adr0015_parity(root)
    assert any("runAtLowerThreadPriority" in err for err in errors), errors
    assert any("libOpenCL.so" in err for err in errors), errors
    assert any("mt67" in err for err in errors), errors
    assert any("mali-g57" in err for err in errors), errors
    assert any('"ranchu"' in err for err in errors), errors
    assert any("BackendStrategy.GPU" in err for err in errors), errors
    assert any("NEXT:" in err for err in errors), errors
    assert any("CardCandidatesReady" in err for err in errors), errors
    assert any("emitCardImmediately = true" in err for err in errors), errors


def test_adr0015_mlkit_stickers(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_adr0015_tree(tmp_path / "mlkit_regressed")

    proc_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "AndroidMagicTouchStickerProcessor.kt"
    )
    proc_text = proc_kt.read_text(encoding="utf-8")
    proc_text = (
        proc_text.replace("SubjectSegmentation.getClient(", "LegacySeg.getClient(")
        .replace("segmentWithMlKit(", "legacySegment(")
        .replace(
            "MagicTouchStickerCompositor.resolveForegroundConfidenceMask(",
            "bypassPolarityGuard(",
        )
        + "\nprivate var initFailed = false\n"
    )
    proc_kt.write_text(proc_text, encoding="utf-8")

    catalog_toml = root / "mobile/gradle/libs.versions.toml"
    catalog_toml.write_text(
        catalog_toml.read_text(encoding="utf-8").replace(
            "play-services-mlkit-subject-segmentation", "removed-seg-dep"
        ),
        encoding="utf-8",
    )
    gradle_kt = root / "mobile/androidApp/build.gradle.kts"
    gradle_kt.write_text(
        gradle_kt.read_text(encoding="utf-8").replace(
            "libs.mlkit.subject.segmentation", "libs.removed.seg.dep"
        ),
        encoding="utf-8",
    )
    manifest_xml = root / "mobile/androidApp/src/main/AndroidManifest.xml"
    manifest_xml.write_text(
        manifest_xml.read_text(encoding="utf-8").replace("subject_segmentation", "removed_dep"),
        encoding="utf-8",
    )

    for rel in (
        "THIRD_PARTY_NOTICE.txt",
        "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
        "docs/release/third-party-licenses.md",
    ):
        doc_path = root / rel
        doc_path.write_text(
            doc_path.read_text(encoding="utf-8").replace(
                "play-services-mlkit-subject-segmentation", "removed-seg-notice"
            ),
            encoding="utf-8",
        )

    ios_notice = root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    ios_notice.write_text(
        ios_notice.read_text(encoding="utf-8") + "\nplay-services-mlkit-subject-segmentation\n",
        encoding="utf-8",
    )

    errors = verifier.verify_adr0015_parity(root)
    assert any("SubjectSegmentation" in err for err in errors), errors
    assert any("segmentWithMlKit" in err for err in errors), errors
    assert any("resolveForegroundConfidenceMask" in err for err in errors), errors
    assert any("initFailed" in err for err in errors), errors
    assert any(
        "libs.versions.toml" in err and "play-services-mlkit-subject-segmentation" in err
        for err in errors
    ), errors
    assert any(
        "build.gradle.kts" in err and "libs.mlkit.subject.segmentation" in err for err in errors
    ), errors
    assert any("AndroidManifest.xml" in err and "subject_segmentation" in err for err in errors), (
        errors
    )
    assert any("THIRD_PARTY_NOTICE.txt" in err and "missing" in err for err in errors), errors
    assert any("third-party-licenses.md" in err and "missing" in err for err in errors), errors
    assert any(
        "iOS THIRD_PARTY_NOTICE.txt" in err and "play-services-mlkit-subject-segmentation" in err
        for err in errors
    ), errors

    # Also verify verify_ios_store_metadata catches Android-only ML Kit leak via ANDROID_ONLY_NOTICE_TOKENS
    ios_store_root = _clone_ios_release_tree(tmp_path / "ios_store_mlkit")
    store_ios_notice = ios_store_root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    store_ios_notice.write_text(
        store_ios_notice.read_text(encoding="utf-8")
        + "\ncom.google.android.gms:play-services-mlkit-subject-segmentation\n",
        encoding="utf-8",
    )
    store_errors = verifier.verify_ios_store_metadata(ios_store_root)
    assert any(
        "play-services-mlkit-subject-segmentation" in err and "iOS THIRD_PARTY_NOTICE.txt" in err
        for err in store_errors
    ), store_errors


def test_adr0015_tts_and_copy(tmp_path: Path) -> None:
    verifier = _load_verifier()
    root = _clone_adr0015_tree(tmp_path / "tts_copy_regressed")

    settings_kt = (
        root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    settings_kt.write_text(
        settings_kt.read_text(encoding="utf-8").replace("setTtsAutoPlay(", "setTtsPreferences(")
        + '\nprivate const val LEGACY_SPEED = "Tốc độ đọc TTS"\n'
        + "private fun WordwayTurtleSlowButton() = Unit\n"
        + "private fun WordwayTurtleGlyph() = Unit\n"
        + 'private const val LEGACY_ONNX = "Gói giọng nói ngoại tuyến (ONNX)"\n'
        + 'private const val LEGACY_ASR = "Giọng nói ngoại tuyến (TTS & ASR)"\n'
        + 'private const val LEGACY_ENGINE = "ONNX Supertonic 3"\n',
        encoding="utf-8",
    )

    ask_kt = root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ask/AskSession.kt"
    ask_kt.write_text(
        ask_kt.read_text(encoding="utf-8")
        + '\nprivate const val LEGACY_STICKER = "sticker MagicTouch"\n',
        encoding="utf-8",
    )

    tabs_swift = root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    tabs_swift.write_text(
        tabs_swift.read_text(encoding="utf-8").replace("setTtsAutoPlay(", "setTtsPreferences(")
        + '\nprivate let legacySpeed = "Tốc độ đọc TTS"\n'
        + "private struct WordwayTurtleSlowButton {}\n"
        + "private struct WordwayTurtleGlyph {}\n"
        + 'private let legacyFsrs = "Tiến độ ôn tập FSRS"\n'
        + 'private let legacyOnnx = "Gói giọng nói ngoại tuyến (ONNX)"\n'
        + 'private let legacyAsr = "Giọng nói ngoại tuyến (TTS & ASR)"\n',
        encoding="utf-8",
    )

    mig_7 = root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/7.sqm"
    mig_7.write_text("SELECT 1;\n", encoding="utf-8")

    errors = verifier.verify_adr0015_parity(root)
    for token in (
        "Tốc độ đọc TTS",
        "WordwayTurtleSlowButton",
        "WordwayTurtleGlyph",
        "setTtsPreferences",
        "Gói giọng nói ngoại tuyến (ONNX)",
        "Giọng nói ngoại tuyến (TTS & ASR)",
    ):
        assert any("PacksAndSettingsScreen.kt" in err and token in err for err in errors), (
            token,
            errors,
        )
        assert any("WordwayTabsView.swift" in err and token in err for err in errors), (
            token,
            errors,
        )
    assert any(
        "PacksAndSettingsScreen.kt" in err and "ONNX Supertonic 3" in err for err in errors
    ), errors
    assert any("AskSession.kt" in err and "sticker MagicTouch" in err for err in errors), errors
    assert any("WordwayTabsView.swift" in err and "Tiến độ ôn tập FSRS" in err for err in errors), (
        errors
    )
    assert any("PacksAndSettingsScreen.kt" in err and "setTtsAutoPlay" in err for err in errors), (
        errors
    )
    assert any("WordwayTabsView.swift" in err and "setTtsAutoPlay" in err for err in errors), errors
    assert any("7.sqm" in err and "tts_speech_rate" in err for err in errors), errors
