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
