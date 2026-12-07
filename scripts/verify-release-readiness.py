#!/usr/bin/env python3
"""Verify Wordway v1.0 release artifacts (PrivacyInfo.xcprivacy, Docker, compose, docs)."""

from __future__ import annotations

import json
import plistlib
import re
import struct
import sys
from pathlib import Path
from typing import Any
from xml.parsers.expat import ExpatError

import yaml

REPO_ROOT = Path(__file__).resolve().parent.parent

REQUIRED_RELEASE_DOCS = (
    "docs/release/google-play-data-safety.md",
    "docs/release/app-store-review-notes.md",
    "docs/release/third-party-licenses.md",
    "docs/release/v1.0-launch-runbook.md",
)

REQUIRED_CONTAINERS = (
    ".dockerignore",
    "infra/docker/server.Dockerfile",
    "infra/docker/server-entrypoint.sh",
    "infra/docker/inference.Dockerfile",
    "inference/requirements.lock",
    "compose.yaml",
    ".env.example",
    "server/migrations/001_moments_init.sql",
    "mobile/androidApp/proguard-rules.pro",
    "mobile/iosApp/project.yml",
    "scripts/setup-production-wizard.sh",
    "THIRD_PARTY_NOTICE.txt",
    "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
    "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt",
)

THIRD_PARTY_NOTICE_PATHS = (
    "THIRD_PARTY_NOTICE.txt",
    "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
    "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt",
)

DOCKERFILE_SCAN_IGNORED_PARTS = frozenset({".git", "node_modules", ".venv", "build", ".gradle"})


def verify_privacy_manifest(repo_root: Path = REPO_ROOT) -> list[str]:
    errors: list[str] = []
    plist_path = repo_root / "mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy"
    if not plist_path.is_file():
        return [f"Missing iOS privacy manifest: {plist_path}"]

    try:
        data: dict[str, Any] = plistlib.loads(plist_path.read_bytes())
    except (plistlib.InvalidFileException, ExpatError, ValueError, TypeError, OSError) as exc:
        return [f"Malformed PrivacyInfo.xcprivacy plist XML: {exc}"]

    if data.get("NSPrivacyTracking") is not False:
        errors.append("PrivacyInfo.xcprivacy must set NSPrivacyTracking = false")
    if data.get("NSPrivacyTrackingDomains") != []:
        errors.append("PrivacyInfo.xcprivacy must declare empty NSPrivacyTrackingDomains")

    apis = data.get("NSPrivacyAccessedAPITypes")
    if not isinstance(apis, list) or len(apis) < 3:
        errors.append("PrivacyInfo.xcprivacy must declare required-reason API categories")
    else:
        categories = {entry.get("NSPrivacyAccessedAPIType") for entry in apis}
        for expected in (
            "NSPrivacyAccessedAPICategoryUserDefaults",
            "NSPrivacyAccessedAPICategoryFileTimestamp",
            "NSPrivacyAccessedAPICategoryDiskSpace",
        ):
            if expected not in categories:
                errors.append(f"PrivacyInfo.xcprivacy missing API category: {expected}")

    collected = data.get("NSPrivacyCollectedDataTypes")
    if not isinstance(collected, list) or len(collected) == 0:
        errors.append("PrivacyInfo.xcprivacy must declare NSPrivacyCollectedDataTypes")
    else:
        for item in collected:
            if item.get("NSPrivacyCollectedDataTypeTracking") is not False:
                errors.append("PrivacyInfo.xcprivacy must never mark collected data as tracking")

    return errors


REQUIRED_DOCKERIGNORE_RULES: tuple[tuple[str, tuple[str, ...]], ...] = (
    (".git", (".git", ".git/")),
    (".env", (".env",)),
    (".env.*", (".env.*",)),
    ("!.env.example", ("!.env.example",)),
    ("mobile/", ("mobile", "mobile/")),
    ("**/node_modules/", ("**/node_modules/", "**/node_modules", "node_modules/", "node_modules")),
    ("**/.venv/", ("**/.venv/", "**/.venv", ".venv/", ".venv")),
    ("**/build/", ("**/build/", "**/build", "build/", "build")),
    ("docs/", ("docs", "docs/")),
    (".agents/", (".agents", ".agents/")),
    ("*.jks", ("*.jks", "**/*.jks")),
    ("*.keystore", ("*.keystore", "**/*.keystore")),
    ("*.p8", ("*.p8", "**/*.p8")),
    ("*.p12", ("*.p12", "**/*.p12")),
)


def verify_dockerignore(repo_root: Path = REPO_ROOT) -> list[str]:
    dockerignore_path = repo_root / ".dockerignore"
    if not dockerignore_path.is_file() or dockerignore_path.stat().st_size == 0:
        return ["Missing or empty root .dockerignore (rules/github-vps-deploy.md #9)"]

    entries = {
        line.strip()
        for line in dockerignore_path.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.lstrip().startswith("#")
    }
    errors: list[str] = []
    for label, accepted in REQUIRED_DOCKERIGNORE_RULES:
        if not any(rule in entries for rule in accepted):
            errors.append(f".dockerignore missing required exclusion rule: {label}")
    return errors


def _validate_dockerfile_content(rel_path: str, text: str) -> list[str]:
    errors: list[str] = []
    if re.search(r"\bcorepack\b", text, flags=re.IGNORECASE):
        errors.append(f"{rel_path} must not use banned corepack (rules/general.md #18)")

    non_root_users = re.findall(r"^\s*USER\s+(\S+)", text, flags=re.MULTILINE)
    if not non_root_users or non_root_users[-1].lower() in {"root", "0", "0:0"}:
        errors.append(f"{rel_path} must run as a non-root USER (rules/github-vps-deploy.md #10)")

    if "--chown=" not in text:
        errors.append(f"{rel_path} must set --chown on runtime COPY instructions")

    cmd_lines = re.findall(r"^\s*CMD\s+(.+)$", text, flags=re.MULTILINE)
    if not cmd_lines:
        errors.append(f"{rel_path} must declare an exec-form CMD")
    else:
        final_cmd = cmd_lines[-1].strip()
        if not final_cmd.startswith("["):
            errors.append(f"{rel_path} must use exec-form CMD [...] (found: {final_cmd})")
        elif re.search(r'"(?:/bin/)?(?:sh|bash)"\s*,\s*"-c"', final_cmd):
            errors.append(f"{rel_path} must not wrap CMD in sh -c (found: {final_cmd})")

    return errors


def verify_docker_hygiene(repo_root: Path = REPO_ROOT) -> list[str]:
    errors: list[str] = []

    for candidate in sorted(repo_root.rglob("*Dockerfile*")):
        if not candidate.is_file():
            continue
        rel = candidate.relative_to(repo_root)
        if any(part in DOCKERFILE_SCAN_IGNORED_PARTS for part in rel.parts):
            continue
        is_dockerfile = candidate.name == "Dockerfile" or candidate.name.endswith(".Dockerfile")
        if is_dockerfile and rel.parts[:2] != ("infra", "docker"):
            errors.append(
                f"Scattered Dockerfile outside infra/docker/: {rel.as_posix()} "
                "(rules/github-vps-deploy.md #9)"
            )

    server_df = repo_root / "infra/docker/server.Dockerfile"
    inference_df = repo_root / "infra/docker/inference.Dockerfile"

    for rel_str, path in (
        ("infra/docker/server.Dockerfile", server_df),
        ("infra/docker/inference.Dockerfile", inference_df),
    ):
        if not path.is_file() or path.stat().st_size == 0:
            errors.append(f"Missing or empty centralized Dockerfile: {rel_str}")
            continue
        text = path.read_text(encoding="utf-8")
        errors.extend(_validate_dockerfile_content(rel_str, text))
        if rel_str.endswith("server.Dockerfile") and "packageManager" not in text:
            errors.append(
                f"{rel_str} must derive pnpm version from server/package.json#packageManager"
            )
        if rel_str.endswith("inference.Dockerfile") and "requirements.lock" not in text:
            errors.append(f"{rel_str} must install pinned dependencies from requirements.lock")

    lock_path = repo_root / "inference/requirements.lock"
    if not lock_path.is_file() or lock_path.stat().st_size == 0:
        errors.append("Missing or empty pinned Python lockfile: inference/requirements.lock")
    else:
        pinned_count = 0
        for lineno, raw_line in enumerate(
            lock_path.read_text(encoding="utf-8").splitlines(), start=1
        ):
            line = raw_line.strip()
            if not line or line.startswith("#"):
                continue
            pinned_count += 1
            if "==" not in line:
                errors.append(
                    f"inference/requirements.lock:{lineno} must pin an exact == version: {line}"
                )
        if pinned_count == 0:
            errors.append("inference/requirements.lock contains zero pinned dependencies")

    return errors


SHARED_THIRD_PARTY_NOTICE_MARKERS = (
    "AI LEARNING DISCLAIMER",
    "Gemma 4 E2B IT & Gemma 4 E4B IT",
    "Apache License, Version 2.0",
    "kotlinx.coroutines, kotlinx.serialization",
    "SQLDelight",
)


def verify_third_party_notice_parity(repo_root: Path = REPO_ROOT) -> list[str]:
    errors: list[str] = []
    texts: dict[str, str] = {}
    for rel in THIRD_PARTY_NOTICE_PATHS:
        path = repo_root / rel
        if not path.is_file() or path.stat().st_size == 0:
            errors.append(f"Missing or empty third-party notice file: {rel}")
            continue
        texts[rel] = path.read_text(encoding="utf-8")

    for rel, text in texts.items():
        for marker in SHARED_THIRD_PARTY_NOTICE_MARKERS:
            if marker not in text:
                errors.append(
                    f"THIRD_PARTY_NOTICE.txt missing shared attribution '{marker}': {rel}"
                )

    root_text = texts.get("THIRD_PARTY_NOTICE.txt")
    if root_text is not None:
        for rel in THIRD_PARTY_NOTICE_PATHS[1:]:
            if rel not in root_text:
                errors.append(f"Root THIRD_PARTY_NOTICE.txt must reference platform notice: {rel}")

    return errors


def verify_deployables(repo_root: Path = REPO_ROOT) -> list[str]:
    errors: list[str] = []
    for rel in REQUIRED_CONTAINERS:
        path = repo_root / rel
        if not path.is_file() or path.stat().st_size == 0:
            errors.append(f"Missing or empty container artifact: {rel}")

    compose_path = repo_root / "compose.yaml"
    if compose_path.is_file():
        parsed = yaml.safe_load(compose_path.read_text(encoding="utf-8"))
        services = parsed.get("services") if isinstance(parsed, dict) else None
        if not isinstance(services, dict):
            errors.append("compose.yaml must declare top-level services mapping")
        else:
            for svc in ("inference-worker", "cloud-api", "moments-api", "admin-web"):
                if svc not in services:
                    errors.append(f"compose.yaml missing service: {svc}")
            for svc_name, svc_cfg in services.items():
                if not isinstance(svc_cfg, dict):
                    continue
                image = svc_cfg.get("image")
                if isinstance(image, str) and image.endswith(":latest"):
                    errors.append(
                        f"compose.yaml service '{svc_name}' uses mutable :latest image tag: {image}"
                    )
                build = svc_cfg.get("build")
                if isinstance(build, dict):
                    dockerfile = build.get("dockerfile")
                    if isinstance(dockerfile, str) and not dockerfile.startswith("infra/docker/"):
                        errors.append(
                            f"compose.yaml service '{svc_name}' must build from infra/docker/ "
                            f"(found: {dockerfile})"
                        )
            worker = services.get("inference-worker", {})
            if isinstance(worker, dict):
                if "ports" in worker:
                    errors.append("inference-worker must NOT publish public host ports (ADR-0001)")
                nets = worker.get("networks", [])
                if "public" in nets:
                    errors.append("inference-worker must stay on internal network only (ADR-0001)")

    return errors


def verify_release_docs(repo_root: Path = REPO_ROOT) -> list[str]:
    errors: list[str] = []
    for rel in REQUIRED_RELEASE_DOCS:
        path = repo_root / rel
        if not path.is_file() or len(path.read_text(encoding="utf-8").strip()) < 200:
            errors.append(f"Missing or incomplete release doc: {rel}")

    licenses_path = repo_root / "docs/release/third-party-licenses.md"
    if licenses_path.is_file():
        text = licenses_path.read_text(encoding="utf-8")
        if "espeak-ng" not in text or "GPLv3" not in text:
            errors.append("third-party-licenses.md must document espeak-ng GPLv3 server isolation")
        if "Apache 2.0" not in text:
            errors.append("third-party-licenses.md must include Apache 2.0 attribution")

    return errors


# ---------------------------------------------------------------------------
# iOS Bundle, Store Metadata, AppIcon, Widget & v1.0 Release Gate Checks (#83)
# ---------------------------------------------------------------------------

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
ANDROID_ONLY_NOTICE_TOKENS = (
    "com.google.mlkit:face-detection",
    "com.google.android.play:integrity",
    "com.google.ai.edge.litertlm",
    "com.google.mediapipe:tasks-vision",
    "Jetpack Compose",
    "CameraX",
)


def _parse_version_tuple(raw: Any) -> tuple[int, ...] | None:
    if raw is None:
        return None
    parts = str(raw).strip().split(".")
    if not parts or not all(part.isdigit() for part in parts):
        return None
    return tuple(int(part) for part in parts)


def _read_png_ihdr(path: Path) -> tuple[int, int, int] | None:
    raw = path.read_bytes()
    if len(raw) < 29 or raw[:8] != PNG_SIGNATURE or raw[12:16] != b"IHDR":
        return None
    width, height = struct.unpack(">II", raw[16:24])
    color_type = raw[25]
    return width, height, color_type


def _extract_brace_block(text: str, marker: str) -> str | None:
    start = text.find(marker)
    if start == -1:
        return None
    brace_start = text.find("{", start)
    if brace_start == -1:
        return None
    depth = 0
    for idx in range(brace_start, len(text)):
        ch = text[idx]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[brace_start : idx + 1]
    return None


def _check_ios_project_and_assets(repo_root: Path, errors: list[str]) -> None:
    project_yml = repo_root / "mobile/iosApp/project.yml"
    if not project_yml.is_file():
        errors.append("Missing mobile/iosApp/project.yml")
        return

    try:
        proj = yaml.safe_load(project_yml.read_text(encoding="utf-8"))
    except (yaml.YAMLError, OSError) as exc:
        errors.append(f"Malformed mobile/iosApp/project.yml: {exc}")
        return

    if not isinstance(proj, dict):
        errors.append("mobile/iosApp/project.yml must parse to a YAML mapping")
        return

    options = proj.get("options") if isinstance(proj.get("options"), dict) else {}
    xcode_ver = _parse_version_tuple(options.get("xcodeVersion"))
    if xcode_ver is None or xcode_ver < (16, 2):
        errors.append(
            "mobile/iosApp/project.yml options.xcodeVersion must be >= 16.2 "
            f"(got {options.get('xcodeVersion')!r})"
        )

    top_settings = proj.get("settings") if isinstance(proj.get("settings"), dict) else {}
    base_settings = top_settings.get("base") if isinstance(top_settings.get("base"), dict) else {}
    configs = top_settings.get("configs") if isinstance(top_settings.get("configs"), dict) else {}
    release_cfg = configs.get("Release") if isinstance(configs.get("Release"), dict) else {}
    if str(base_settings.get("WORDWAY_ENABLE_MOMENTS", "")).lower() != "false":
        errors.append(
            "mobile/iosApp/project.yml settings.base.WORDWAY_ENABLE_MOMENTS must be 'false'"
        )
    if str(release_cfg.get("WORDWAY_ENABLE_MOMENTS", "")).lower() != "false":
        errors.append(
            "mobile/iosApp/project.yml settings.configs.Release.WORDWAY_ENABLE_MOMENTS "
            "must be 'false'"
        )

    targets = proj.get("targets") if isinstance(proj.get("targets"), dict) else {}
    app_target = targets.get("WordwayApp") if isinstance(targets.get("WordwayApp"), dict) else {}
    app_settings = (
        app_target.get("settings", {}).get("base", {})
        if isinstance(app_target.get("settings"), dict)
        else {}
    )
    if str(app_settings.get("TARGETED_DEVICE_FAMILY", "")) != "1":
        errors.append(
            "mobile/iosApp/project.yml WordwayApp TARGETED_DEVICE_FAMILY "
            "must be '1' (iPhone-only v1.0)"
        )
    if app_settings.get("ASSETCATALOG_COMPILER_APPICON_NAME") != "AppIcon":
        errors.append(
            "mobile/iosApp/project.yml WordwayApp must set "
            "ASSETCATALOG_COMPILER_APPICON_NAME: AppIcon"
        )

    info_props = (
        app_target.get("info", {}).get("properties", {})
        if isinstance(app_target.get("info"), dict)
        else {}
    )
    if info_props.get("ITSAppUsesNonExemptEncryption") is not False:
        errors.append(
            "mobile/iosApp/project.yml WordwayApp info.properties must set "
            "ITSAppUsesNonExemptEncryption: false"
        )

    sources = app_target.get("sources") if isinstance(app_target.get("sources"), list) else []
    source_by_path: dict[str, dict[str, Any]] = {
        entry["path"]: entry
        for entry in sources
        if isinstance(entry, dict) and isinstance(entry.get("path"), str)
    }

    fonts_entry = source_by_path.get("WordwayApp/Fonts")
    if not fonts_entry or fonts_entry.get("type") != "group":
        errors.append(
            "mobile/iosApp/project.yml WordwayApp/Fonts must use flat 'type: group' for UIAppFonts"
        )

    assets_entry = source_by_path.get("WordwayApp/Assets")
    if not assets_entry or assets_entry.get("type") != "group":
        errors.append(
            "mobile/iosApp/project.yml WordwayApp/Assets must use flat 'type: group' "
            "for Bundle.main lookup"
        )

    xcassets_entry = source_by_path.get("WordwayApp/Assets.xcassets")
    if not xcassets_entry or xcassets_entry.get("buildPhase") != "resources":
        errors.append(
            "mobile/iosApp/project.yml WordwayApp must include "
            "WordwayApp/Assets.xcassets in resources"
        )

    ui_app_fonts = info_props.get("UIAppFonts")
    fonts_dir = repo_root / "mobile/iosApp/WordwayApp/Fonts"
    if not isinstance(ui_app_fonts, list) or len(ui_app_fonts) == 0:
        errors.append("mobile/iosApp/project.yml must declare UIAppFonts")
    else:
        for font_name in ui_app_fonts:
            if not isinstance(font_name, str) or "/" in font_name:
                errors.append(
                    f"UIAppFonts entry must be a flat filename matching type: group: {font_name!r}"
                )
            elif not (fonts_dir / font_name).is_file():
                errors.append(f"Missing iOS custom font referenced by UIAppFonts: {font_name}")

    living_kit = repo_root / "mobile/iosApp/WordwayApp/WordwayLivingKit.swift"
    assets_dir = repo_root / "mobile/iosApp/WordwayApp/Assets"
    if not living_kit.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/WordwayLivingKit.swift")
    else:
        pose_names = re.findall(
            r'case\s+\w+\s*=\s*"(mascot_[a-z0-9_]+)"',
            living_kit.read_text(encoding="utf-8"),
        )
        if len(pose_names) < 11:
            errors.append(
                "Expected at least 11 WordwayMascotPose cases in WordwayLivingKit.swift "
                f"(found {len(pose_names)})"
            )
        for pose in pose_names:
            if not (assets_dir / f"{pose}.png").is_file():
                errors.append(
                    f"Missing iOS Bé Cam mascot asset for pose '{pose}': "
                    f"WordwayApp/Assets/{pose}.png"
                )

    widget_target = (
        targets.get("WordwayMomentWidgetExtension")
        if isinstance(targets.get("WordwayMomentWidgetExtension"), dict)
        else {}
    )
    widget_settings = (
        widget_target.get("settings", {}).get("base", {})
        if isinstance(widget_target.get("settings"), dict)
        else {}
    )
    if str(widget_settings.get("TARGETED_DEVICE_FAMILY", "")) != "1":
        errors.append(
            "mobile/iosApp/project.yml WordwayMomentWidgetExtension "
            "TARGETED_DEVICE_FAMILY must be '1'"
        )
    widget_sources = (
        widget_target.get("sources") if isinstance(widget_target.get("sources"), list) else []
    )
    widget_source_paths = {
        entry["path"]
        for entry in widget_sources
        if isinstance(entry, dict) and isinstance(entry.get("path"), str)
    }
    if "WordwayApp/WordwayColors.swift" not in widget_source_paths:
        errors.append(
            "mobile/iosApp/project.yml WordwayMomentWidgetExtension must include "
            "WordwayApp/WordwayColors.swift"
        )


def _check_ios_app_icon(repo_root: Path, errors: list[str]) -> None:
    xcassets_dir = repo_root / "mobile/iosApp/WordwayApp/Assets.xcassets"
    root_contents = xcassets_dir / "Contents.json"
    appicon_dir = xcassets_dir / "AppIcon.appiconset"
    appicon_contents = appicon_dir / "Contents.json"

    if not root_contents.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/Assets.xcassets/Contents.json")
    else:
        try:
            json.loads(root_contents.read_text(encoding="utf-8"))
        except (json.JSONDecodeError, OSError) as exc:
            errors.append(f"Malformed Assets.xcassets/Contents.json: {exc}")

    if not appicon_contents.is_file():
        errors.append(
            "Missing mobile/iosApp/WordwayApp/Assets.xcassets/AppIcon.appiconset/Contents.json"
        )
        return

    try:
        manifest = json.loads(appicon_contents.read_text(encoding="utf-8"))
    except (json.JSONDecodeError, OSError) as exc:
        errors.append(f"Malformed AppIcon.appiconset/Contents.json: {exc}")
        return

    images = manifest.get("images") if isinstance(manifest, dict) else None
    ios_1024 = [
        img
        for img in (images if isinstance(images, list) else [])
        if isinstance(img, dict)
        and img.get("platform") == "ios"
        and img.get("size") == "1024x1024"
        and isinstance(img.get("filename"), str)
    ]
    if not ios_1024:
        errors.append(
            "AppIcon.appiconset/Contents.json must declare a 1024x1024 ios icon entry with filename"
        )
        return

    icon_file = appicon_dir / ios_1024[0]["filename"]
    if not icon_file.is_file():
        errors.append(f"Missing iOS AppIcon PNG: {icon_file.relative_to(repo_root)}")
        return

    ihdr = _read_png_ihdr(icon_file)
    if ihdr is None:
        errors.append(f"Invalid PNG header in iOS AppIcon: {icon_file.relative_to(repo_root)}")
        return
    width, height, color_type = ihdr
    if (width, height) != (1024, 1024):
        errors.append(f"iOS AppIcon must be 1024x1024 PNG (got {width}x{height})")
    if color_type != 2:
        errors.append(
            "iOS AppIcon must be opaque RGB PNG without alpha channel "
            f"(color_type=2, got {color_type})"
        )


def _check_ios_privacy_widget_and_swift(repo_root: Path, errors: list[str]) -> None:
    plist_path = repo_root / "mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy"
    if plist_path.is_file():
        try:
            data: dict[str, Any] = plistlib.loads(plist_path.read_bytes())
        except (plistlib.InvalidFileException, ValueError, OSError):
            data = {}
        collected = data.get("NSPrivacyCollectedDataTypes")
        name_entries = [
            item
            for item in (collected if isinstance(collected, list) else [])
            if isinstance(item, dict)
            and item.get("NSPrivacyCollectedDataType") == "NSPrivacyCollectedDataTypeName"
        ]
        if not name_entries:
            errors.append(
                "PrivacyInfo.xcprivacy must declare NSPrivacyCollectedDataTypeName "
                "for Moments displayName"
            )
        else:
            entry = name_entries[0]
            purposes = entry.get("NSPrivacyCollectedDataTypePurposes")
            if (
                entry.get("NSPrivacyCollectedDataTypeLinked") is not True
                or entry.get("NSPrivacyCollectedDataTypeTracking") is not False
                or not isinstance(purposes, list)
                or "NSPrivacyCollectedDataTypePurposeAppFunctionality" not in purposes
            ):
                errors.append(
                    "PrivacyInfo.xcprivacy NSPrivacyCollectedDataTypeName must be "
                    "linked, non-tracking, AppFunctionality"
                )

    widget_path = repo_root / "mobile/iosApp/WordwayApp/WordwayMomentWidget.swift"
    if not widget_path.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/WordwayMomentWidget.swift")
    else:
        widget_text = widget_path.read_text(encoding="utf-8")
        if ".containerBackground(WordwayColors.sunlitCream, for: .widget)" not in widget_text:
            errors.append(
                "WordwayMomentWidget.swift must declare "
                ".containerBackground(WordwayColors.sunlitCream, for: .widget)"
            )
        if re.search(r'"\\\(payload\.sense\)\s*[•·]\s*\\\(payload\.phonetic\)"', widget_text):
            errors.append(
                "WordwayMomentWidget.swift must omit trailing separator "
                "when payload.phonetic is empty"
            )

    ios_dir = repo_root / "mobile/iosApp/WordwayApp"
    swift_files = sorted(ios_dir.glob("*.swift")) if ios_dir.is_dir() else []
    if not swift_files:
        errors.append("Missing Swift sources under mobile/iosApp/WordwayApp/")
    else:
        for swift_file in swift_files:
            content = swift_file.read_text(encoding="utf-8")
            if re.search(r"WordwayCheckboxRow\([^)]*\bisChecked\s*:", content):
                errors.append(
                    f"{swift_file.name} calls WordwayCheckboxRow with invalid "
                    "'isChecked:' label (must be 'checked:')"
                )

    ask_swift = ios_dir / "WordwayAskTabView.swift"
    if not ask_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/WordwayAskTabView.swift")
    else:
        block = _extract_brace_block(
            ask_swift.read_text(encoding="utf-8"),
            "func cloudFallbackOnboardingButton()",
        )
        if block is None:
            errors.append("WordwayAskTabView.swift missing cloudFallbackOnboardingButton()")
        elif "recordConsent(" in block:
            errors.append(
                "WordwayAskTabView.swift cloudFallbackOnboardingButton() must open "
                "Cloud disclosure dialog instead of calling recordConsent directly"
            )

    adapters_swift = ios_dir / "IosPlatformAdapters.swift"
    if not adapters_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosPlatformAdapters.swift")
    else:
        block = _extract_brace_block(
            adapters_swift.read_text(encoding="utf-8"),
            "static func isMomentsFeatureEnabled(",
        )
        debug_idx = block.find("#if DEBUG") if block else -1
        resolve_idx = block.find("resolveConfigValue(") if block else -1
        if (
            block is None
            or debug_idx == -1
            or (resolve_idx != -1 and resolve_idx < debug_idx)
            or not re.search(r"#else\s+(?://[^\n]*\n\s*)*return false", block)
        ):
            errors.append(
                "IosPlatformAdapters.swift isMomentsFeatureEnabled must gate env/plist "
                "lookup inside #if DEBUG and return false in Release"
            )


def _check_android_release_and_docs_sync(repo_root: Path, errors: list[str]) -> None:
    gradle_path = repo_root / "mobile/androidApp/build.gradle.kts"
    if not gradle_path.is_file():
        errors.append("Missing mobile/androidApp/build.gradle.kts")
    else:
        release_block = _extract_brace_block(
            gradle_path.read_text(encoding="utf-8"),
            'getByName("release")',
        )
        locked_line = 'buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", "false")'
        if release_block is None or locked_line not in release_block:
            errors.append(
                "mobile/androidApp/build.gradle.kts release buildType must lock "
                'WORDWAY_ENABLE_MOMENTS to "false"'
            )

    ask_kt = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
    if not ask_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
        )
    else:
        block = _extract_brace_block(
            ask_kt.read_text(encoding="utf-8"),
            "private fun FirstRunOfflineModelOnboardingCard(",
        )
        if block is None:
            errors.append("AskScreen.kt missing FirstRunOfflineModelOnboardingCard")
        elif "recordConsent(" in block:
            errors.append(
                "AskScreen.kt FirstRunOfflineModelOnboardingCard must open "
                "Cloud disclosure dialog instead of calling recordConsent directly"
            )

    data_safety = repo_root / "docs/release/google-play-data-safety.md"
    if data_safety.is_file():
        ds_text = data_safety.read_text(encoding="utf-8")
        if "| **Device or other IDs** | FCM Push Token |" in ds_text:
            errors.append("google-play-data-safety.md must remove unwired FCM Push Token row")
        if "Xóa hồ sơ Moments" in ds_text or "Xóa tài khoản Moments" not in ds_text:
            errors.append("google-play-data-safety.md must use canonical 'Xóa tài khoản Moments'")

    review_notes = repo_root / "docs/release/app-store-review-notes.md"
    if review_notes.is_file():
        rn_text = review_notes.read_text(encoding="utf-8")
        if "WORDWAY_ENABLE_MOMENTS=false" not in rn_text:
            errors.append(
                "app-store-review-notes.md must document WORDWAY_ENABLE_MOMENTS=false for v1.0"
            )
        if "Xóa hồ sơ Moments" in rn_text or "Xóa tài khoản Moments" not in rn_text:
            errors.append("app-store-review-notes.md must use canonical 'Xóa tài khoản Moments'")

    licenses_doc = repo_root / "docs/release/third-party-licenses.md"
    if licenses_doc.is_file():
        lic_text = licenses_doc.read_text(encoding="utf-8")
        if re.search(r"\bKtor\b", lic_text):
            errors.append("third-party-licenses.md must remove stale Ktor entry")
        has_mediapipe = "com.google.mediapipe:tasks-vision" in lic_text
        has_magic_touch = "magic_touch.tflite" in lic_text
        if not has_mediapipe or not has_magic_touch:
            errors.append(
                "third-party-licenses.md must document com.google.mediapipe:tasks-vision "
                "and magic_touch.tflite"
            )

    runbook_doc = repo_root / "docs/release/v1.0-launch-runbook.md"
    if runbook_doc.is_file():
        rb_text = runbook_doc.read_text(encoding="utf-8")
        if "drainMediaHardDeleteQueue()" not in rb_text:
            errors.append("v1.0-launch-runbook.md must reference drainMediaHardDeleteQueue()")

    android_notice = repo_root / "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    if android_notice.is_file():
        an_text = android_notice.read_text(encoding="utf-8")
        has_mediapipe = "com.google.mediapipe:tasks-vision" in an_text
        has_magic_touch = "magic_touch.tflite" in an_text
        if not has_mediapipe or not has_magic_touch:
            errors.append(
                "Android THIRD_PARTY_NOTICE.txt must include com.google.mediapipe:tasks-vision "
                "and magic_touch.tflite"
            )

    ios_notice = repo_root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    if ios_notice.is_file():
        in_text = ios_notice.read_text(encoding="utf-8")
        for forbidden in ANDROID_ONLY_NOTICE_TOKENS:
            if forbidden in in_text:
                errors.append(
                    f"iOS THIRD_PARTY_NOTICE.txt must not list Android-only SDK/library: "
                    f"{forbidden}"
                )


def check_ios_bundle_and_store_metadata(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify iOS AppIcon, bundle layout, store metadata, widget, consent gate, and notices."""
    errors: list[str] = []
    _check_ios_project_and_assets(repo_root, errors)
    _check_ios_app_icon(repo_root, errors)
    _check_ios_privacy_widget_and_swift(repo_root, errors)
    _check_android_release_and_docs_sync(repo_root, errors)
    return errors


def verify_all(repo_root: Path = REPO_ROOT) -> list[str]:
    return [
        *verify_privacy_manifest(repo_root),
        *verify_dockerignore(repo_root),
        *verify_docker_hygiene(repo_root),
        *verify_deployables(repo_root),
        *verify_third_party_notice_parity(repo_root),
        *verify_release_docs(repo_root),
        *check_ios_bundle_and_store_metadata(repo_root),
    ]


def main() -> int:
    errors = verify_all(REPO_ROOT)
    if errors:
        for err in errors:
            print(f"ERROR: {err}", file=sys.stderr)
        return 1
    print(
        "Release readiness checks passed: PrivacyInfo.xcprivacy valid, "
        "compose.yaml & Dockerfiles verified, store/license/runbook docs intact."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
