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
    "server/migrations/002_moments_hardening.sql",
    "server/migrations/003_moments_sessions_refresh.sql",
    "server/migrations/004_moments_drop_age_gate.sql",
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
    "play-services-mlkit-subject-segmentation",
    "com.google.android.play:integrity",
    "com.google.ai.edge.litertlm",
    "com.google.mediapipe:tasks-vision",
    "onnxruntime-android",
    "Jetpack Compose",
    "CameraX",
    "AndroidX Credentials",
    "androidx.credentials",
    "googleid",
    "CredentialManager",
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


def _extract_paren_block(text: str, start_idx: int) -> str | None:
    """Extract balanced `(...)` block starting from first `(` at or after `start_idx`."""
    paren_start = text.find("(", start_idx)
    if paren_start == -1:
        return None
    depth = 0
    in_string = False
    escaped = False
    idx = paren_start
    length = len(text)
    while idx < length:
        ch = text[idx]
        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            idx += 1
            continue
        if ch == "/" and idx + 1 < length and text[idx + 1] == "/":
            newline_idx = text.find("\n", idx + 2)
            if newline_idx == -1:
                break
            idx = newline_idx + 1
            continue
        if ch == '"':
            in_string = True
        elif ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return text[paren_start : idx + 1]
        idx += 1
    return None


def _extract_function_body(text: str, marker: str) -> str | None:
    """Extract balanced `{...}` body for a function declaration starting at `marker`."""
    start = text.find(marker)
    if start == -1:
        return None
    paren_start = text.find("(", start)
    if paren_start == -1:
        return None
    paren_depth = 0
    paren_end = -1
    for idx in range(paren_start, len(text)):
        ch = text[idx]
        if ch == "(":
            paren_depth += 1
        elif ch == ")":
            paren_depth -= 1
            if paren_depth == 0:
                paren_end = idx
                break
    if paren_end == -1:
        return None
    brace_start = text.find("{", paren_end)
    if brace_start == -1:
        return None
    between = text[paren_end + 1 : brace_start]
    if "=" in between or re.search(r"\b(?:fun|func)\b", between):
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


def _extract_class_body(text: str, marker: str) -> str | None:
    """Extract balanced `{...}` body for a class declaration, skipping constructor parens."""
    start = text.find(marker)
    if start == -1:
        return None
    idx = start + len(marker)
    next_paren = text.find("(", idx)
    next_brace = text.find("{", idx)
    if next_brace == -1:
        return None
    if next_paren != -1 and next_paren < next_brace:
        ctor_block = _extract_paren_block(text, next_paren)
        if ctor_block is None:
            return None
        brace_start = text.find("{", next_paren + len(ctor_block))
    else:
        brace_start = next_brace
    if brace_start == -1:
        return None
    depth = 0
    for pos in range(brace_start, len(text)):
        ch = text[pos]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[brace_start : pos + 1]
    return None


def _as_dict(value: Any) -> dict[str, Any]:
    return value if isinstance(value, dict) else {}


def _as_list(value: Any) -> list[Any]:
    return value if isinstance(value, list) else []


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

    options = _as_dict(proj.get("options"))
    xcode_ver = _parse_version_tuple(options.get("xcodeVersion"))
    if xcode_ver is None or xcode_ver < (16, 2):
        errors.append(
            "mobile/iosApp/project.yml options.xcodeVersion must be >= 16.2 "
            f"(got {options.get('xcodeVersion')!r})"
        )

    top_settings = _as_dict(proj.get("settings"))
    base_settings = _as_dict(top_settings.get("base"))
    configs = _as_dict(top_settings.get("configs"))
    release_cfg = _as_dict(configs.get("Release"))
    if str(base_settings.get("WORDWAY_ENABLE_MOMENTS", "")).lower() != "false":
        errors.append(
            "mobile/iosApp/project.yml settings.base.WORDWAY_ENABLE_MOMENTS must be 'false'"
        )
    if str(release_cfg.get("WORDWAY_ENABLE_MOMENTS", "")).lower() != "false":
        errors.append(
            "mobile/iosApp/project.yml settings.configs.Release.WORDWAY_ENABLE_MOMENTS "
            "must be 'false'"
        )
    if "WORDWAY_GOOGLE_IOS_CLIENT_ID" not in base_settings:
        errors.append(
            "mobile/iosApp/project.yml settings.base must expose WORDWAY_GOOGLE_IOS_CLIENT_ID"
        )

    packages = proj.get("packages")
    if packages:
        errors.append(
            "mobile/iosApp/project.yml must keep zero third-party SPM packages (ADR-0009)"
        )

    targets = _as_dict(proj.get("targets"))
    for target_name, target_cfg in targets.items():
        for dep in _as_list(_as_dict(target_cfg).get("dependencies")):
            if isinstance(dep, dict) and "package" in dep:
                errors.append(
                    f"mobile/iosApp/project.yml target '{target_name}' must not link "
                    f"third-party SPM package {dep.get('package')!r} (ADR-0009)"
                )
    app_target = _as_dict(targets.get("WordwayApp"))
    app_settings = _as_dict(_as_dict(app_target.get("settings")).get("base"))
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

    info_props = _as_dict(_as_dict(app_target.get("info")).get("properties"))
    if info_props.get("ITSAppUsesNonExemptEncryption") is not False:
        errors.append(
            "mobile/iosApp/project.yml WordwayApp info.properties must set "
            "ITSAppUsesNonExemptEncryption: false"
        )
    if info_props.get("WORDWAY_GOOGLE_IOS_CLIENT_ID") != "$(WORDWAY_GOOGLE_IOS_CLIENT_ID)":
        errors.append(
            "mobile/iosApp/project.yml WordwayApp info.properties must wire "
            "WORDWAY_GOOGLE_IOS_CLIENT_ID: $(WORDWAY_GOOGLE_IOS_CLIENT_ID)"
        )

    sources = _as_list(app_target.get("sources"))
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

    widget_target = _as_dict(targets.get("WordwayMomentWidgetExtension"))
    widget_settings = _as_dict(_as_dict(widget_target.get("settings")).get("base"))
    if str(widget_settings.get("TARGETED_DEVICE_FAMILY", "")) != "1":
        errors.append(
            "mobile/iosApp/project.yml WordwayMomentWidgetExtension "
            "TARGETED_DEVICE_FAMILY must be '1'"
        )
    widget_sources = _as_list(widget_target.get("sources"))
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


def _verify_ios_privacy_widget(repo_root: Path, errors: list[str]) -> None:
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
        block = _extract_function_body(
            adapters_swift.read_text(encoding="utf-8"),
            "static func isMomentsFeatureEnabled(",
        )
        debug_idx = block.find("#if DEBUG") if block else -1
        else_idx = block.find("#else", debug_idx) if block and debug_idx != -1 else -1
        endif_idx = block.find("#endif", else_idx) if block and else_idx != -1 else -1
        resolve_idx = block.find("resolveConfigValue(") if block else -1
        release_branch = (
            block[else_idx:endif_idx] if block and else_idx != -1 and endif_idx != -1 else ""
        )
        if (
            block is None
            or debug_idx == -1
            or else_idx == -1
            or endif_idx == -1
            or (resolve_idx != -1 and resolve_idx < debug_idx)
            or re.search(r"\breturn\s+true\b", release_branch)
            or "IosMomentsReleaseGate.isReleaseMomentsAllowed(" not in release_branch
            or "WORDWAY_ENABLE_MOMENTS" not in release_branch
            or "WORDWAY_MOMENTS_BASE_URL" not in release_branch
            or "WORDWAY_GOOGLE_IOS_CLIENT_ID" not in release_branch
        ):
            errors.append(
                "IosPlatformAdapters.swift isMomentsFeatureEnabled must gate Release "
                "via IosMomentsReleaseGate.isReleaseMomentsAllowed with "
                "WORDWAY_ENABLE_MOMENTS, WORDWAY_MOMENTS_BASE_URL, and WORDWAY_GOOGLE_IOS_CLIENT_ID"
            )

    crypto_swift = ios_dir / "IosMomentsAuthCrypto.swift"
    if not crypto_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift")
    else:
        crypto_text = crypto_swift.read_text(encoding="utf-8")
        gate_body = _extract_function_body(crypto_text, "static func isReleaseMomentsAllowed(")
        if (
            "enum IosMomentsReleaseGate" not in crypto_text
            or gate_body is None
            or re.search(r"\breturn\s+true\b", gate_body)
            or '== "true"' not in gate_body
            or "return false" not in gate_body
            or not re.search(
                r"isValidProductionMomentsUrl\(\s*momentsBaseUrl\s*\)\s*&&\s*"
                r"isValidGoogleIosClientId\(\s*googleIosClientId\s*\)",
                gate_body,
            )
        ):
            errors.append(
                "IosMomentsAuthCrypto.swift IosMomentsReleaseGate.isReleaseMomentsAllowed must "
                "fail closed unless requestedFlag == 'true' AND production Moments URL + Google "
                "iOS Client ID are valid"
            )
        url_body = _extract_function_body(crypto_text, "static func isValidProductionMomentsUrl(")
        if url_body is None or '"https"' not in url_body or '"localhost"' not in crypto_text:
            errors.append(
                "IosMomentsAuthCrypto.swift IosMomentsReleaseGate.isValidProductionMomentsUrl "
                "must enforce non-local https://"
            )
        scheme_body = _extract_function_body(crypto_text, "static func reversedClientIdScheme(")
        if scheme_body is None or any(
            token not in scheme_body
            for token in ('"replace-with-"', '"dev-"', '"placeholder"', '"example"')
        ):
            errors.append(
                "IosMomentsAuthCrypto.swift reversedClientIdScheme must reject "
                "replace-with-, dev-, placeholder, and example client IDs"
            )


def _verify_android_moments_release_gate(repo_root: Path, errors: list[str]) -> None:
    gradle_path = repo_root / "mobile/androidApp/build.gradle.kts"
    if not gradle_path.is_file():
        errors.append("Missing mobile/androidApp/build.gradle.kts")
    else:
        gradle_text = gradle_path.read_text(encoding="utf-8")
        release_block = _extract_brace_block(gradle_text, 'getByName("release")')
        conditional_line = (
            'buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", releaseEnableMoments.toString())'
        )
        if (
            release_block is None
            or conditional_line not in release_block
            or 'buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", "true")' in release_block
        ):
            errors.append(
                "mobile/androidApp/build.gradle.kts release buildType must bind "
                "WORDWAY_ENABLE_MOMENTS to fail-closed releaseEnableMoments"
            )
        if '"WORDWAY_GOOGLE_WEB_CLIENT_ID"' not in gradle_text:
            errors.append(
                "mobile/androidApp/build.gradle.kts must declare WORDWAY_GOOGLE_WEB_CLIENT_ID"
            )
        if (
            'val enableMomentsOverride = resolveConfigValue("WORDWAY_ENABLE_MOMENTS")'
            not in gradle_text
            or 'val releaseMomentsRequested = enableMomentsOverride.equals("true", ignoreCase = true)'
            not in gradle_text
            or "val releaseEnableMoments = releaseMomentsRequested && releaseMomentsConfigValid"
            not in gradle_text
            or "isValidReleaseMomentsUrl(configuredMomentsBaseUrl)" not in gradle_text
            or "isValidReleaseGoogleClientId(configuredGoogleWebClientId)" not in gradle_text
            or "releaseMomentsRequested && !releaseMomentsConfigValid" not in gradle_text
        ):
            errors.append(
                "mobile/androidApp/build.gradle.kts must default release WORDWAY_ENABLE_MOMENTS "
                "to false and validate releaseMomentsConfigValid against WORDWAY_MOMENTS_BASE_URL "
                "and WORDWAY_GOOGLE_WEB_CLIENT_ID"
            )

    gate_kt = (
        repo_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/MomentsReleaseGate.kt"
    )
    if not gate_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
            "MomentsReleaseGate.kt"
        )
    else:
        gate_text = gate_kt.read_text(encoding="utf-8")
        gate_body = _extract_function_body(gate_text, "fun isMomentsFeatureEnabled(")
        if (
            "object MomentsReleaseGate" not in gate_text
            or gate_body is None
            or re.search(r"\breturn\s+true\b", gate_body)
            or not re.search(
                r"return\s+flagEnabled\s*&&\s*isValidProductionMomentsUrl\(\s*momentsBaseUrl\s*\)"
                r"\s*&&\s*isValidGoogleWebClientId\(\s*googleWebClientId\s*\)",
                gate_body,
                flags=re.DOTALL,
            )
        ):
            errors.append(
                "MomentsReleaseGate.kt isMomentsFeatureEnabled must fail closed on release "
                "unless flagEnabled && isValidProductionMomentsUrl && isValidGoogleWebClientId"
            )

    main_kt = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
    if not main_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
        )
    else:
        main_text = main_kt.read_text(encoding="utf-8")
        if (
            "MomentsReleaseGate.isMomentsFeatureEnabled(" not in main_text
            or "BuildConfig.WORDWAY_ENABLE_MOMENTS" not in main_text
            or "BuildConfig.WORDWAY_MOMENTS_BASE_URL" not in main_text
            or "BuildConfig.WORDWAY_GOOGLE_WEB_CLIENT_ID" not in main_text
            or "enableMoments = momentsFeatureEnabled" not in main_text
        ):
            errors.append(
                "MainActivity.kt must route enableMoments through "
                "MomentsReleaseGate.isMomentsFeatureEnabled"
            )


def _verify_android_release_docs(repo_root: Path, errors: list[str]) -> None:
    _verify_android_moments_release_gate(repo_root, errors)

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
    if not data_safety.is_file():
        errors.append("Missing docs/release/google-play-data-safety.md")
    else:
        ds_text = data_safety.read_text(encoding="utf-8")
        if "| **Device or other IDs** | FCM Push Token |" in ds_text:
            errors.append("google-play-data-safety.md must remove unwired FCM Push Token row")
        if "Xóa hồ sơ Moments" in ds_text or "Xóa tài khoản Moments" not in ds_text:
            errors.append("google-play-data-safety.md must use canonical 'Xóa tài khoản Moments'")
        for required_token in ("Đăng xuất Moments", "CredentialManager", "AndroidKeyStore"):
            if required_token not in ds_text:
                errors.append(
                    f"google-play-data-safety.md must document {required_token} (ADR-0009)"
                )

    review_notes = repo_root / "docs/release/app-store-review-notes.md"
    if not review_notes.is_file():
        errors.append("Missing docs/release/app-store-review-notes.md")
    else:
        rn_text = review_notes.read_text(encoding="utf-8")
        if "WORDWAY_ENABLE_MOMENTS=false" not in rn_text:
            errors.append(
                "app-store-review-notes.md must document WORDWAY_ENABLE_MOMENTS=false for v1.0"
            )
        if "WORDWAY_ENABLE_MOMENTS=true" not in rn_text:
            errors.append(
                "app-store-review-notes.md must document fail-closed opt-in "
                "WORDWAY_ENABLE_MOMENTS=true"
            )
        if "Xóa hồ sơ Moments" in rn_text or "Xóa tài khoản Moments" not in rn_text:
            errors.append("app-store-review-notes.md must use canonical 'Xóa tài khoản Moments'")
        if "/auth/email-otp/request" in rn_text:
            errors.append(
                "app-store-review-notes.md must reference POST /api/moments/v1/auth/email-otp "
                "(not /auth/email-otp/request)"
            )
        for required_token in (
            "Đăng xuất Moments",
            "ASWebAuthenticationSession",
            "kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly",
        ):
            if required_token not in rn_text:
                errors.append(
                    f"app-store-review-notes.md must document {required_token} (ADR-0009)"
                )

    licenses_doc = repo_root / "docs/release/third-party-licenses.md"
    if not licenses_doc.is_file():
        errors.append("Missing docs/release/third-party-licenses.md")
    else:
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
        for required_token in (
            "androidx.credentials",
            "com.google.android.libraries.identity.googleid:googleid",
            "AuthenticationServices",
        ):
            if required_token not in lic_text:
                errors.append(f"third-party-licenses.md must document {required_token} (ADR-0009)")

    runbook_doc = repo_root / "docs/release/v1.0-launch-runbook.md"
    if not runbook_doc.is_file():
        errors.append("Missing docs/release/v1.0-launch-runbook.md")
    else:
        rb_text = runbook_doc.read_text(encoding="utf-8")
        if "drainMediaHardDeleteQueue()" not in rb_text:
            errors.append("v1.0-launch-runbook.md must reference drainMediaHardDeleteQueue()")
        for required_token in (
            "003_moments_sessions_refresh.sql",
            "004_moments_drop_age_gate.sql",
            "WORDWAY_GOOGLE_WEB_CLIENT_ID",
            "WORDWAY_GOOGLE_IOS_CLIENT_ID",
        ):
            if required_token not in rb_text:
                errors.append(
                    f"v1.0-launch-runbook.md must document {required_token} (ADR-0009, ADR-0012)"
                )

    android_notice = repo_root / "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    if not android_notice.is_file():
        errors.append("Missing mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt")
    else:
        an_text = android_notice.read_text(encoding="utf-8")
        has_mediapipe = "com.google.mediapipe:tasks-vision" in an_text
        has_magic_touch = "magic_touch.tflite" in an_text
        if not has_mediapipe or not has_magic_touch:
            errors.append(
                "Android THIRD_PARTY_NOTICE.txt must include com.google.mediapipe:tasks-vision "
                "and magic_touch.tflite"
            )
        has_credentials = "AndroidX Credentials" in an_text and "androidx.credentials" in an_text
        has_googleid = "googleid" in an_text
        if not has_credentials or not has_googleid:
            errors.append(
                "Android THIRD_PARTY_NOTICE.txt must include AndroidX Credentials "
                "(androidx.credentials) and Google Identity Services (googleid)"
            )

    ios_notice = repo_root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    if not ios_notice.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt")
    else:
        in_text = ios_notice.read_text(encoding="utf-8")
        for forbidden in ANDROID_ONLY_NOTICE_TOKENS:
            if forbidden in in_text:
                errors.append(
                    f"iOS THIRD_PARTY_NOTICE.txt must not list Android-only SDK/library: "
                    f"{forbidden}"
                )


FORBIDDEN_AGE_GATE_TOKENS: tuple[str, ...] = (
    "date_of_birth",
    "AGE_GATE_UNDER_16",
    "MomentsAuthTab",
    "Đăng ký (16+)",
    "Tạo tài khoản Moments (16+)",
    "validateSignUpEligibility",
)


def _verify_android_moments_auth(repo_root: Path, errors: list[str]) -> None:
    moments_kt = (
        repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt"
    )
    if not moments_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsScreen.kt"
        )
    else:
        screen_text = moments_kt.read_text(encoding="utf-8")
        if (
            "Email hoặc mã xác thực" in screen_text
            or re.search(r"WordwayTextField\([^)]*\bproviderToken\b", screen_text, flags=re.DOTALL)
            or re.search(r"\bvar\s+providerToken\b", screen_text)
        ):
            errors.append(
                "MomentsScreen.kt must not render manual providerToken text input "
                "('Email hoặc mã xác thực' or providerToken WordwayTextField)"
            )
        for required_label in (
            "Đăng nhập hoặc tạo Moments",
            "Email của bạn",
            "Gửi mã",
            '"Tiếp tục"',
            "Tiếp tục với Google",
            "Đăng xuất Moments",
            "Xóa tài khoản Moments",
        ):
            if required_label not in screen_text:
                errors.append(
                    f"MomentsScreen.kt missing required auth UI element: {required_label}"
                )
        if "— hoặc —" not in screen_text and 'text = "hoặc"' not in screen_text:
            errors.append("MomentsScreen.kt missing horizontal '— hoặc —' auth divider")
        if (
            "WordwayGoogleSignInButton(" not in screen_text
            and "WordwayGoogleLogoIcon(" not in screen_text
        ):
            errors.append(
                "MomentsScreen.kt must render WordwayGoogleSignInButton / WordwayGoogleLogoIcon"
            )
        for forbidden_age in FORBIDDEN_AGE_GATE_TOKENS:
            if forbidden_age in screen_text:
                errors.append(
                    f"MomentsScreen.kt must not contain removed age-gate/split-tab token: "
                    f"{forbidden_age}"
                )
        for forbidden_apple in (
            "Tiếp tục với Apple",
            "Đăng nhập với Apple",
            "Đăng nhập bằng Apple",
            "MomentAuthProvider.APPLE",
        ):
            if forbidden_apple in screen_text:
                errors.append(
                    f"MomentsScreen.kt must not render Apple Sign-In UI on Android: "
                    f"{forbidden_apple}"
                )

    coord_kt = (
        repo_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/MomentsAuthCoordinator.kt"
    )
    if not coord_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/ui/"
            "MomentsAuthCoordinator.kt"
        )
    else:
        coord_text = coord_kt.read_text(encoding="utf-8")
        for required_token in (
            "signInWithProvider(",
            "submitGoogle(",
            "requestEmailOtp(",
            "submitEmailOtp(",
        ):
            if required_token not in coord_text:
                errors.append(
                    f"MomentsAuthCoordinator.kt missing required auth flow token: {required_token}"
                )
        for forbidden_age in FORBIDDEN_AGE_GATE_TOKENS:
            if forbidden_age in coord_text:
                errors.append(
                    f"MomentsAuthCoordinator.kt must not contain removed age-gate/split-tab token: "
                    f"{forbidden_age}"
                )
        if "MomentAuthProvider.APPLE" in coord_text:
            errors.append("MomentsAuthCoordinator.kt must not expose MomentAuthProvider.APPLE")

    keystore_kt = (
        repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "AndroidKeystoreTokenStorage.kt"
    )
    if not keystore_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
            "AndroidKeystoreTokenStorage.kt"
        )
    else:
        ks_text = keystore_kt.read_text(encoding="utf-8")
        for required_token in (
            "SecureTokenStoragePort",
            '"AndroidKeyStore"',
            '"AES/GCM/NoPadding"',
        ):
            if required_token not in ks_text:
                errors.append(
                    f"AndroidKeystoreTokenStorage.kt missing required Keystore token: "
                    f"{required_token}"
                )

    google_kt = (
        repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "AndroidGoogleAuthAdapter.kt"
    )
    if not google_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
            "AndroidGoogleAuthAdapter.kt"
        )
    else:
        google_text = google_kt.read_text(encoding="utf-8")
        for required_token in ("CredentialManager", "GetGoogleIdOption", '"SHA-256"'):
            if required_token not in google_text:
                errors.append(
                    f"AndroidGoogleAuthAdapter.kt missing required Credential Manager token: "
                    f"{required_token}"
                )

    main_kt = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
    if not main_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
        )
    else:
        main_text = main_kt.read_text(encoding="utf-8")
        for required_wiring in (
            "AndroidKeystoreTokenStorage(",
            "secureTokenStorage =",
            "AndroidGoogleAuthAdapter(",
        ):
            if required_wiring not in main_text:
                errors.append(f"MainActivity.kt missing native Moments wiring: {required_wiring}")

    catalog_path = repo_root / "mobile/gradle/libs.versions.toml"
    if not catalog_path.is_file():
        errors.append("Missing mobile/gradle/libs.versions.toml")
    else:
        catalog_text = catalog_path.read_text(encoding="utf-8")
        if re.search(r"security[-.]crypto", catalog_text, flags=re.IGNORECASE):
            errors.append(
                "mobile/gradle/libs.versions.toml must not include deprecated "
                "androidx.security:security-crypto (ADR-0009)"
            )
        for required_dep in (
            "androidx.credentials:credentials",
            "com.google.android.libraries.identity.googleid:googleid",
        ):
            if required_dep not in catalog_text:
                errors.append(f"mobile/gradle/libs.versions.toml missing {required_dep}")

    gradle_path = repo_root / "mobile/androidApp/build.gradle.kts"
    if not gradle_path.is_file():
        errors.append("Missing mobile/androidApp/build.gradle.kts")
    else:
        gradle_text = gradle_path.read_text(encoding="utf-8")
        if re.search(r"security[-.]crypto", gradle_text, flags=re.IGNORECASE):
            errors.append(
                "mobile/androidApp/build.gradle.kts must not include deprecated "
                "androidx.security:security-crypto (ADR-0009)"
            )


def _verify_ios_moments_auth(repo_root: Path, errors: list[str]) -> None:
    ios_dir = repo_root / "mobile/iosApp/WordwayApp"

    moments_swift = ios_dir / "WordwayMomentsTabView.swift"
    if not moments_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/WordwayMomentsTabView.swift")
    else:
        tab_text = moments_swift.read_text(encoding="utf-8")
        if (
            "Email hoặc mã xác thực" in tab_text
            or re.search(r"WordwayTextField\([^)]*\bproviderToken\b", tab_text, flags=re.DOTALL)
            or re.search(r"@State[^\n]*\bproviderToken\b", tab_text)
        ):
            errors.append(
                "WordwayMomentsTabView.swift must not render manual providerToken text input "
                "('Email hoặc mã xác thực' or providerToken WordwayTextField)"
            )
        for required_label in (
            "Đăng nhập hoặc tạo Moments",
            "Email của bạn",
            "Gửi mã",
            '"Tiếp tục"',
            "— hoặc —",
            "WordwayGoogleLogoIcon",
            "Tiếp tục với Google",
            "Tiếp tục với Apple",
            "Đăng xuất Moments",
            "Xóa tài khoản Moments",
            "signInWithProvider(",
        ):
            if required_label not in tab_text:
                errors.append(
                    f"WordwayMomentsTabView.swift missing required auth UI element: "
                    f"{required_label}"
                )
        for forbidden_age in FORBIDDEN_AGE_GATE_TOKENS:
            if forbidden_age in tab_text:
                errors.append(
                    f"WordwayMomentsTabView.swift must not contain removed age-gate/split-tab "
                    f"token: {forbidden_age}"
                )

    crypto_swift = ios_dir / "IosMomentsAuthCrypto.swift"
    if not crypto_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift")
    else:
        crypto_text = crypto_swift.read_text(encoding="utf-8")
        for required_token in (
            "class IosKeychainTokenStore",
            "kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly",
            "SecItemAdd",
            "SecItemCopyMatching",
            "SecItemUpdate",
            "SecItemDelete",
            '"code_challenge_method"',
            '"S256"',
        ):
            if required_token not in crypto_text:
                errors.append(
                    f"IosMomentsAuthCrypto.swift missing required Keychain/PKCE token: "
                    f"{required_token}"
                )

    auth_adapters_swift = ios_dir / "IosMomentsAuthAdapters.swift"
    if not auth_adapters_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosMomentsAuthAdapters.swift")
    else:
        adapters_text = auth_adapters_swift.read_text(encoding="utf-8")
        for required_token in (
            "class IosKeychainSecureTokenBridge",
            "IosSecureTokenStorageBridge",
            "class IosAppleSignInAdapter",
            "ASAuthorizationAppleIDProvider",
            "class IosGoogleSignInAdapter",
            "ASWebAuthenticationSession",
            "IosGoogleOAuthPkceHelper",
        ):
            if required_token not in adapters_text:
                errors.append(
                    f"IosMomentsAuthAdapters.swift missing required native auth adapter token: "
                    f"{required_token}"
                )

    store_swift = ios_dir / "WordwayStore.swift"
    if not store_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/WordwayStore.swift")
    else:
        store_text = store_swift.read_text(encoding="utf-8")
        if (
            "IosKeychainSecureTokenBridge()" not in store_text
            or "secureTokenStorageBridge:" not in store_text
        ):
            errors.append(
                "WordwayStore.swift must wire IosKeychainSecureTokenBridge into "
                "secureTokenStorageBridge:"
            )

    entitlements_path = ios_dir / "WordwayApp.entitlements"
    if not entitlements_path.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/WordwayApp.entitlements")
    else:
        try:
            entitlements_data: Any = plistlib.loads(entitlements_path.read_bytes())
        except (plistlib.InvalidFileException, ExpatError, ValueError, TypeError, OSError) as exc:
            errors.append(f"Malformed mobile/iosApp/WordwayApp/WordwayApp.entitlements: {exc}")
        else:
            if not isinstance(entitlements_data, dict) or not entitlements_data.get(
                "com.apple.developer.applesignin"
            ):
                errors.append(
                    "WordwayApp.entitlements must declare com.apple.developer.applesignin "
                    "for native Sign in with Apple"
                )


def _verify_sqldelight_token_scrub(repo_root: Path, errors: list[str]) -> None:
    migration_2 = repo_root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/2.sqm"
    if not migration_2.is_file():
        errors.append(
            "Missing SQLDelight token-scrub migration: "
            "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/2.sqm"
        )
        return
    sql = migration_2.read_text(encoding="utf-8")
    has_update = re.search(r"\bUPDATE\s+moments_account\s+SET\b", sql, flags=re.IGNORECASE)
    scrubs_access = re.search(r"\baccess_token\s*=\s*NULL\b", sql, flags=re.IGNORECASE)
    scrubs_refresh = re.search(r"\brefresh_token\s*=\s*NULL\b", sql, flags=re.IGNORECASE)
    if not has_update or not scrubs_access or not scrubs_refresh:
        errors.append(
            "SQLDelight 2.sqm migration must scrub plaintext tokens "
            "(UPDATE moments_account SET access_token = NULL, refresh_token = NULL)"
        )


def verify_moments_native_auth(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify native Moments OAuth, hardware-backed token storage, and zero plaintext SQLite tokens."""
    errors: list[str] = []
    _verify_android_moments_auth(repo_root, errors)
    _verify_ios_moments_auth(repo_root, errors)
    _verify_sqldelight_token_scrub(repo_root, errors)
    return errors


def verify_ios_store_metadata(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify iOS AppIcon, bundle layout, store metadata, widget, consent gate, and notices."""
    errors: list[str] = []
    _check_ios_project_and_assets(repo_root, errors)
    _check_ios_app_icon(repo_root, errors)
    _verify_ios_privacy_widget(repo_root, errors)
    _verify_android_release_docs(repo_root, errors)
    return errors


# ---------------------------------------------------------------------------
# Spec A (#109): Guided Onboarding, Audio Assets, 5-Group Settings & 3-Style Camera
# ---------------------------------------------------------------------------

REQUIRED_SOUND_ASSETS = (
    "ww_tap.wav",
    "ww_correct_1.wav",
    "ww_correct_2.wav",
    "ww_correct_3.wav",
    "ww_wrong_soft.wav",
    "ww_card_saved.wav",
    "ww_onboarding_welcome.wav",
    "ww_lesson_fanfare.wav",
    "ww_upbeat_bgm_loop.wav",
)
MAX_SOUND_ASSETS_BYTES_PER_PLATFORM = 500 * 1024
REQUIRED_SETTINGS_SECTION_HEADINGS = (
    "Học tập",
    "Âm thanh & Trải nghiệm",
    "AI & Gói ngoại tuyến",
    "Moments & Quyền riêng tư",
    "Thông tin & Pháp lý",
)
REQUIRED_SETTINGS_PARITY_TOKENS = (
    "Khuyên dùng cho máy này",
    "withdrawCloudConsent",
    "updateTrackLevel",
    "setAudioPreferences",
)


def _verify_audio_assets_and_ios_bundle(repo_root: Path, errors: list[str]) -> None:
    android_raw_dir = repo_root / "mobile/androidApp/src/main/res/raw"
    ios_sounds_dir = repo_root / "mobile/iosApp/WordwayApp/Resources/Sounds"

    for filename in REQUIRED_SOUND_ASSETS:
        android_path = android_raw_dir / filename
        ios_path = ios_sounds_dir / filename
        android_ok = android_path.is_file() and android_path.stat().st_size > 0
        ios_ok = ios_path.is_file() and ios_path.stat().st_size > 0

        if not android_ok:
            errors.append(
                f"Missing or empty Android sound asset: mobile/androidApp/src/main/res/raw/{filename}"
            )
        if not ios_ok:
            errors.append(
                "Missing or empty iOS sound asset: "
                f"mobile/iosApp/WordwayApp/Resources/Sounds/{filename}"
            )
        if android_ok and ios_ok and android_path.read_bytes() != ios_path.read_bytes():
            errors.append(
                f"Android and iOS copies of {filename} must be byte-identical across platforms"
            )

    if android_raw_dir.is_dir():
        android_total = sum(p.stat().st_size for p in android_raw_dir.glob("*.wav") if p.is_file())
        if android_total >= MAX_SOUND_ASSETS_BYTES_PER_PLATFORM:
            errors.append(
                f"Android sound assets total {android_total} bytes, exceeding strict "
                f"500 KiB ({MAX_SOUND_ASSETS_BYTES_PER_PLATFORM} bytes) ceiling"
            )

    if ios_sounds_dir.is_dir():
        ios_total = sum(p.stat().st_size for p in ios_sounds_dir.glob("*.wav") if p.is_file())
        if ios_total >= MAX_SOUND_ASSETS_BYTES_PER_PLATFORM:
            errors.append(
                f"iOS sound assets total {ios_total} bytes, exceeding strict "
                f"500 KiB ({MAX_SOUND_ASSETS_BYTES_PER_PLATFORM} bytes) ceiling"
            )

    project_yml = repo_root / "mobile/iosApp/project.yml"
    if not project_yml.is_file():
        errors.append("Missing mobile/iosApp/project.yml for Resources/Sounds bundle check")
        return

    try:
        proj = yaml.safe_load(project_yml.read_text(encoding="utf-8"))
    except (yaml.YAMLError, OSError) as exc:
        errors.append(f"Malformed mobile/iosApp/project.yml: {exc}")
        return

    app_target = _as_dict(_as_dict(proj).get("targets")).get("WordwayApp")
    sources = _as_list(_as_dict(app_target).get("sources"))
    sounds_entry = next(
        (
            entry
            for entry in sources
            if isinstance(entry, dict) and entry.get("path") == "WordwayApp/Resources/Sounds"
        ),
        None,
    )
    sounds_includes = sounds_entry.get("includes") if isinstance(sounds_entry, dict) else None
    has_wav_include = sounds_includes is None or (
        isinstance(sounds_includes, list) and "*.wav" in sounds_includes
    )
    if (
        sounds_entry is None
        or sounds_entry.get("type") != "group"
        or sounds_entry.get("buildPhase") != "resources"
        or not has_wav_include
    ):
        errors.append(
            "mobile/iosApp/project.yml WordwayApp must bundle WordwayApp/Resources/Sounds "
            "with type: group, buildPhase: resources, and '*.wav' includes"
        )


def _verify_sqldelight_onboarding_migration(repo_root: Path, errors: list[str]) -> None:
    migration_3 = repo_root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/3.sqm"
    if not migration_3.is_file():
        errors.append(
            "Missing SQLDelight onboarding migration: "
            "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/3.sqm"
        )
        return

    sql = migration_3.read_text(encoding="utf-8")
    if not re.search(
        r"\bALTER\s+TABLE\s+learner_profile\s+ADD\s+COLUMN\s+onboarding_completed\b",
        sql,
        flags=re.IGNORECASE,
    ):
        errors.append("SQLDelight 3.sqm must add onboarding_completed column to learner_profile")
    if not re.search(
        r"\bUPDATE\s+learner_profile\s+SET\s+onboarding_completed\s*=\s*1\s+"
        r"WHERE\s+active_track_id\s+IS\s+NOT\s+NULL\b",
        sql,
        flags=re.IGNORECASE,
    ):
        errors.append(
            "SQLDelight 3.sqm must backfill existing learners with "
            "'UPDATE learner_profile SET onboarding_completed = 1 "
            "WHERE active_track_id IS NOT NULL'"
        )


def _verify_onboarding_and_celebration_parity(repo_root: Path, errors: list[str]) -> None:
    android_ui_dir = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui"
    ios_dir = repo_root / "mobile/iosApp/WordwayApp"

    onboarding_kt = android_ui_dir / "OnboardingFlowScreen.kt"
    if not onboarding_kt.is_file():
        errors.append(
            "Missing Android onboarding wizard: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt"
        )
    elif "fun OnboardingFlowScreen(" not in onboarding_kt.read_text(encoding="utf-8"):
        errors.append("OnboardingFlowScreen.kt must declare fun OnboardingFlowScreen(")

    shell_kt = android_ui_dir / "WordwayAppShell.kt"
    if not shell_kt.is_file():
        errors.append(
            "Missing Android app shell: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/WordwayAppShell.kt"
        )
    else:
        shell_text = shell_kt.read_text(encoding="utf-8")
        if "onboardingCompleted" not in shell_text or "OnboardingFlowScreen(" not in shell_text:
            errors.append(
                "WordwayAppShell.kt must gate OnboardingFlowScreen( via onboardingCompleted"
            )

    celebration_kt = android_ui_dir / "CompletionCelebrationScreen.kt"
    if not celebration_kt.is_file():
        errors.append(
            "Missing Android completion celebration screen: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/"
            "CompletionCelebrationScreen.kt"
        )
    elif "fun CompletionCelebrationScreen(" not in celebration_kt.read_text(encoding="utf-8"):
        errors.append(
            "CompletionCelebrationScreen.kt must declare fun CompletionCelebrationScreen("
        )

    onboarding_swift = ios_dir / "WordwayOnboardingView.swift"
    if not onboarding_swift.is_file():
        errors.append(
            "Missing iOS onboarding wizard: mobile/iosApp/WordwayApp/WordwayOnboardingView.swift"
        )
    elif "struct WordwayOnboardingView" not in onboarding_swift.read_text(encoding="utf-8"):
        errors.append("WordwayOnboardingView.swift must declare struct WordwayOnboardingView")

    tabs_swift = ios_dir / "WordwayTabsView.swift"
    if not tabs_swift.is_file():
        errors.append("Missing iOS tabs shell: mobile/iosApp/WordwayApp/WordwayTabsView.swift")
    else:
        tabs_text = tabs_swift.read_text(encoding="utf-8")
        root_block = _extract_brace_block(tabs_text, "struct WordwayRootView")
        if (
            root_block is None
            or "onboardingCompleted" not in root_block
            or "WordwayOnboardingView(" not in root_block
        ):
            errors.append(
                "WordwayTabsView.swift WordwayRootView must gate WordwayOnboardingView( "
                "via onboardingCompleted"
            )

    celebration_swift = ios_dir / "WordwayCompletionCelebrationView.swift"
    if not celebration_swift.is_file():
        errors.append(
            "Missing iOS completion celebration view: "
            "mobile/iosApp/WordwayApp/WordwayCompletionCelebrationView.swift"
        )
    elif "struct WordwayCompletionCelebrationView" not in celebration_swift.read_text(
        encoding="utf-8"
    ):
        errors.append(
            "WordwayCompletionCelebrationView.swift must declare "
            "struct WordwayCompletionCelebrationView"
        )


def _verify_settings_5group_parity(repo_root: Path, errors: list[str]) -> None:
    settings_kt = (
        repo_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    if not settings_kt.is_file():
        errors.append(
            "Missing Android Settings screen: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
        )
    else:
        android_text = settings_kt.read_text(encoding="utf-8")
        for heading in REQUIRED_SETTINGS_SECTION_HEADINGS:
            if heading not in android_text:
                errors.append(
                    f"PacksAndSettingsScreen.kt missing 5-group Settings section: {heading}"
                )
        for token in REQUIRED_SETTINGS_PARITY_TOKENS:
            if token not in android_text:
                errors.append(f"PacksAndSettingsScreen.kt missing Settings parity control: {token}")

    tabs_swift = repo_root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    if not tabs_swift.is_file():
        return

    tabs_text = tabs_swift.read_text(encoding="utf-8")
    settings_block = _extract_brace_block(tabs_text, "struct PacksSettingsTabView")
    packs_section_block = _extract_brace_block(tabs_text, "struct ModelPackSettingsSectionView")
    if settings_block is None:
        errors.append("WordwayTabsView.swift missing struct PacksSettingsTabView")
        return

    ios_settings_text = settings_block + "\n" + (packs_section_block or "")
    for heading in REQUIRED_SETTINGS_SECTION_HEADINGS:
        if heading not in ios_settings_text:
            errors.append(
                f"WordwayTabsView.swift PacksSettingsTabView missing 5-group Settings section: "
                f"{heading}"
            )
    for token in REQUIRED_SETTINGS_PARITY_TOKENS:
        if token not in ios_settings_text:
            errors.append(
                f"WordwayTabsView.swift PacksSettingsTabView missing Settings parity control: "
                f"{token}"
            )
    if re.search(r"(?<![A-Za-z0-9_])Link\s*\(", ios_settings_text):
        errors.append(
            "WordwayTabsView.swift PacksSettingsTabView must not use stock SwiftUI Link( "
            "(use WordwayGhostButton + openURL instead)"
        )


def _verify_camera_ask_input_style_parity(repo_root: Path, errors: list[str]) -> None:
    ask_kt = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
    if not ask_kt.is_file():
        errors.append(
            "Missing Android Camera Ask screen: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/AskScreen.kt"
        )
    else:
        android_ask = ask_kt.read_text(encoding="utf-8")
        if "AskInputStyle" not in android_ask:
            errors.append("AskScreen.kt must reference canonical AskInputStyle 3-style selector")
        for label in ("Hỏi ảnh mới", "Lưu vào Bộ thẻ", "WordwayThinkingSphereOverlay"):
            if label not in android_ask:
                errors.append(f"AskScreen.kt missing required camera UX element: {label}")
        if "WordwayThinkingEdgeGlowOverlay" in android_ask:
            errors.append(
                "AskScreen.kt must not reference deleted WordwayThinkingEdgeGlowOverlay (ADR-0013)"
            )

    ask_swift = repo_root / "mobile/iosApp/WordwayApp/WordwayAskTabView.swift"
    if not ask_swift.is_file():
        errors.append(
            "Missing iOS Camera Ask view: mobile/iosApp/WordwayApp/WordwayAskTabView.swift"
        )
    else:
        ios_ask = ask_swift.read_text(encoding="utf-8")
        if "AskInputStyle" not in ios_ask:
            errors.append(
                "WordwayAskTabView.swift must reference canonical AskInputStyle 3-style selector"
            )
        for label in ("Hỏi ảnh mới", "Lưu vào Bộ thẻ", "WordwayThinkingSphereOverlay"):
            if label not in ios_ask:
                errors.append(
                    f"WordwayAskTabView.swift missing required camera UX element: {label}"
                )
        if "WordwayThinkingEdgeGlowOverlay" in ios_ask:
            errors.append(
                "WordwayAskTabView.swift must not reference deleted "
                "WordwayThinkingEdgeGlowOverlay (ADR-0013)"
            )
        if "queuedAskCount" not in ios_ask:
            errors.append(
                "WordwayAskTabView.swift must surface queuedAskCount badge for Cloud offline parity"
            )


def verify_guided_ux_and_audio_parity(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify Spec A (#109) audio assets, 3.sqm onboarding backfill, 5-group Settings, and 3-style Camera."""
    errors: list[str] = []
    _verify_audio_assets_and_ios_bundle(repo_root, errors)
    _verify_sqldelight_onboarding_migration(repo_root, errors)
    _verify_onboarding_and_celebration_parity(repo_root, errors)
    _verify_settings_5group_parity(repo_root, errors)
    _verify_camera_ask_input_style_parity(repo_root, errors)
    return errors


# ---------------------------------------------------------------------------
# Spec B (#110): Zero-espeak Mobile Guard, ONNX Speech Runtimes & License Parity
# ---------------------------------------------------------------------------

ESPEAK_FORBIDDEN_PATTERN = re.compile(
    r"(?i:espeak[-_]?ng)"
    r"|(?:(?<![A-Za-z0-9])|(?i:\blib)|-l)(?i:espeak)(?![a-z])"
    r"|E[sS]peak(?![a-z])"
    r"|ESPEAK(?![A-Z])"
)
OPEN_RAIL_M_PATTERN = re.compile(r"Open\s*RAIL-M")

MOBILE_ESPEAK_BUILD_FILES = (
    "mobile/gradle/libs.versions.toml",
    "mobile/shared/build.gradle.kts",
    "mobile/androidApp/build.gradle.kts",
    "mobile/androidApp/proguard-rules.pro",
    "mobile/iosApp/project.yml",
)

MOBILE_ESPEAK_PROD_DIRS = (
    "mobile/androidApp/src/main",
    "mobile/iosApp/WordwayApp",
    "mobile/shared/src/commonMain",
    "mobile/shared/src/jvmMain",
    "mobile/shared/src/androidMain",
    "mobile/shared/src/iosMain",
)

MOBILE_TEXT_SCAN_SUFFIXES = frozenset(
    {
        ".kt",
        ".kts",
        ".java",
        ".swift",
        ".m",
        ".mm",
        ".h",
        ".hpp",
        ".c",
        ".cc",
        ".cpp",
        ".sq",
        ".sqm",
        ".xml",
        ".json",
        ".yaml",
        ".yml",
        ".toml",
        ".plist",
        ".entitlements",
        ".xcprivacy",
        ".xcconfig",
        ".pro",
        ".txt",
        ".md",
        ".cmake",
        ".gradle",
        ".properties",
        ".pbxproj",
        ".modulemap",
    }
)

MOBILE_TEXT_SCAN_FILENAMES = frozenset({"CMakeLists.txt", "Podfile", "Package.swift"})
MOBILE_SCAN_IGNORED_PARTS = frozenset({"build", ".gradle", ".git", ".venv"})

REQUIRED_SPEECH_NOTICE_TOKENS = (
    "Supertone/supertonic-3",
    "zipformer",
    "Whisper-base",
    "ONNX Runtime",
)

ANDROID_ONNX_PIPE_SPECS: tuple[tuple[str, tuple[str, ...]], ...] = (
    (
        "Supertonic3OnnxTtsPipeline.kt",
        ("class Supertonic3OnnxTtsPipeline", "object Supertonic3TextProcessor"),
    ),
    (
        "OnnxAudioFeatureExtractor.kt",
        ("object OnnxAudioFeatureExtractor", "class RmsVadEndpointDetector"),
    ),
    ("ZipformerOnnxAsrPipeline.kt", ("class ZipformerOnnxAsrPipeline",)),
    ("WhisperOnnxAsrPipeline.kt", ("class WhisperOnnxAsrPipeline",)),
)
SILENT_THROW_CATCH_RE = re.compile(r"catch\s*\(\s*_\s*:\s*Throwable\s*\)")

SPEECH_SETTINGS_HEADING = "Giọng nói ngoại tuyến"
ONBOARDING_SPEECH_HEADING = "Giọng nói ngoại tuyến"


def _verify_zero_mobile_espeak(repo_root: Path, errors: list[str]) -> None:
    for rel in MOBILE_ESPEAK_BUILD_FILES:
        path = repo_root / rel
        if not path.is_file():
            errors.append(f"Missing mobile build file for zero-espeak guard: {rel}")
            continue
        text = path.read_text(encoding="utf-8")
        match = ESPEAK_FORBIDDEN_PATTERN.search(text)
        if match is not None:
            errors.append(
                f"Forbidden GPLv3 espeak reference in mobile build file {rel}: {match.group(0)!r}"
            )

    for rel_dir in MOBILE_ESPEAK_PROD_DIRS:
        base = repo_root / rel_dir
        if not base.is_dir():
            errors.append(f"Missing mobile production directory for zero-espeak guard: {rel_dir}")
            continue
        all_paths = [
            path
            for path in sorted(base.rglob("*"))
            if not any(part in MOBILE_SCAN_IGNORED_PARTS for part in path.relative_to(base).parts)
        ]
        scannable_files: list[Path] = []
        for path in all_paths:
            rel_path = path.relative_to(repo_root).as_posix()
            name_match = ESPEAK_FORBIDDEN_PATTERN.search(path.name)
            if name_match is not None:
                errors.append(
                    f"Forbidden GPLv3 espeak artifact in mobile production tree {rel_path}: "
                    f"{name_match.group(0)!r}"
                )
            if path.is_file() and (
                path.suffix.lower() in MOBILE_TEXT_SCAN_SUFFIXES
                or path.name in MOBILE_TEXT_SCAN_FILENAMES
            ):
                scannable_files.append(path)
        if not scannable_files:
            errors.append(f"Mobile production directory contains 0 scannable files: {rel_dir}")
            continue
        for path in scannable_files:
            rel_file = path.relative_to(repo_root).as_posix()
            try:
                text = path.read_text(encoding="utf-8")
            except (UnicodeDecodeError, OSError) as exc:
                errors.append(f"Unreadable mobile source file {rel_file}: {exc}")
                continue
            match = ESPEAK_FORBIDDEN_PATTERN.search(text)
            if match is not None:
                errors.append(
                    f"Forbidden GPLv3 espeak reference in mobile production source {rel_file}: "
                    f"{match.group(0)!r}"
                )


def _verify_android_onnx_speech(repo_root: Path, errors: list[str]) -> None:
    catalog_path = repo_root / "mobile/gradle/libs.versions.toml"
    if not catalog_path.is_file():
        errors.append("Missing mobile/gradle/libs.versions.toml for ONNX Runtime check")
    else:
        catalog_text = catalog_path.read_text(encoding="utf-8")
        if "com.microsoft.onnxruntime:onnxruntime-android" not in catalog_text:
            errors.append(
                "mobile/gradle/libs.versions.toml must declare MIT "
                "com.microsoft.onnxruntime:onnxruntime-android (ADR-0010)"
            )

    gradle_path = repo_root / "mobile/androidApp/build.gradle.kts"
    if not gradle_path.is_file():
        errors.append("Missing mobile/androidApp/build.gradle.kts for ONNX Runtime check")
    else:
        gradle_text = gradle_path.read_text(encoding="utf-8")
        if (
            "libs.onnxruntime.android" not in gradle_text
            and "com.microsoft.onnxruntime:onnxruntime-android" not in gradle_text
        ):
            errors.append(
                "mobile/androidApp/build.gradle.kts must depend on libs.onnxruntime.android "
                "(ADR-0010)"
            )
        if not re.search(r'noCompress[^\n]*"onnx"', gradle_text):
            errors.append(
                'mobile/androidApp/build.gradle.kts androidResources.noCompress must include "onnx"'
            )

    proguard_path = repo_root / "mobile/androidApp/proguard-rules.pro"
    if not proguard_path.is_file():
        errors.append("Missing mobile/androidApp/proguard-rules.pro for ONNX Runtime check")
    else:
        proguard_text = proguard_path.read_text(encoding="utf-8")
        if not re.search(r"-keep\s+class\s+ai\.onnxruntime\.\*", proguard_text):
            errors.append(
                "mobile/androidApp/proguard-rules.pro must include '-keep class ai.onnxruntime.**' "
                "keep rule"
            )

    _check_android_onnx_pipes(repo_root, errors)


def _check_android_onnx_pipes(repo_root: Path, errors: list[str]) -> None:
    platform_dir = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform"
    for filename, required_tokens in ANDROID_ONNX_PIPE_SPECS:
        pipe_path = platform_dir / filename
        if not pipe_path.is_file():
            errors.append(
                f"Missing Android multi-model ONNX speech pipeline: "
                f"mobile/androidApp/src/main/kotlin/com/wordway/android/platform/{filename}"
            )
            continue
        pipe_text = pipe_path.read_text(encoding="utf-8")
        for token in required_tokens:
            if token not in pipe_text:
                errors.append(f"{filename} missing required ONNX pipeline symbol: {token}")
        if SILENT_THROW_CATCH_RE.search(pipe_text):
            errors.append(
                f"{filename} must not silently swallow errors via catch (_: Throwable) (ADR-0013)"
            )

    runtime_path = platform_dir / "AndroidOnnxSpeechRuntime.kt"
    if not runtime_path.is_file():
        errors.append(
            "Missing Android ONNX speech runtime: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
            "AndroidOnnxSpeechRuntime.kt"
        )
        return

    runtime_text = runtime_path.read_text(encoding="utf-8")
    if "RmsVadEndpointDetector" not in runtime_text:
        errors.append(
            "AndroidOnnxSpeechRuntime.kt must wire RmsVadEndpointDetector for ASR endpointing"
        )
    for runner_cls, entry_method, required_refs in (
        (
            "class AndroidOnnxTtsRunner",
            "override suspend fun speak(",
            ("Supertonic3OnnxTtsPipeline", "logOnnxSpeechWarning("),
        ),
        (
            "class AndroidOnnxAsrRunner",
            "override suspend fun listenOnce(",
            ("ZipformerOnnxAsrPipeline", "WhisperOnnxAsrPipeline", "logOnnxSpeechWarning("),
        ),
    ):
        runner_block = _extract_class_body(runtime_text, runner_cls)
        if runner_block is None:
            errors.append(f"AndroidOnnxSpeechRuntime.kt missing {runner_cls}")
            continue
        for ref in required_refs:
            if ref not in runner_block:
                errors.append(
                    f"AndroidOnnxSpeechRuntime.kt {runner_cls} missing required pipeline ref: {ref}"
                )
        entry_body = _extract_function_body(runner_block, entry_method)
        if entry_body is None:
            errors.append(f"AndroidOnnxSpeechRuntime.kt {runner_cls} missing {entry_method}")
            continue
        if SILENT_THROW_CATCH_RE.search(runner_block):
            errors.append(
                f"AndroidOnnxSpeechRuntime.kt {runner_cls} must not silently swallow "
                "OrtException via catch (_: Throwable) (ADR-0013)"
            )


def _verify_ios_onnx_speech(repo_root: Path, errors: list[str]) -> None:
    project_yml = repo_root / "mobile/iosApp/project.yml"
    if not project_yml.is_file():
        errors.append("Missing mobile/iosApp/project.yml for iOS zero-SPM ONNX check")
    else:
        try:
            proj = yaml.safe_load(project_yml.read_text(encoding="utf-8"))
        except (yaml.YAMLError, OSError) as exc:
            errors.append(f"Malformed mobile/iosApp/project.yml: {exc}")
        else:
            if not isinstance(proj, dict):
                errors.append("mobile/iosApp/project.yml must parse to a YAML mapping")
            else:
                if proj.get("packages"):
                    errors.append(
                        "mobile/iosApp/project.yml must keep zero third-party SPM packages "
                        "(ADR-0009, ADR-0010)"
                    )
                for target_name, target_cfg in _as_dict(proj.get("targets")).items():
                    for dep in _as_list(_as_dict(target_cfg).get("dependencies")):
                        if isinstance(dep, dict) and "package" in dep:
                            errors.append(
                                f"mobile/iosApp/project.yml target '{target_name}' must not link "
                                f"SPM package {dep.get('package')!r}"
                            )

    runtime_swift = repo_root / "mobile/iosApp/WordwayApp/IosOnnxSpeechRuntime.swift"
    if not runtime_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosOnnxSpeechRuntime.swift")
    else:
        runtime_text = runtime_swift.read_text(encoding="utf-8")
        if "enum IosZipArchiveExtractor" not in runtime_text:
            errors.append("IosOnnxSpeechRuntime.swift must declare enum IosZipArchiveExtractor")
        extract_body = _extract_function_body(runtime_text, "static func extractArchiveAtomically(")
        exclude_body = _extract_function_body(
            runtime_text, "private static func excludeFromBackup("
        )
        if (
            extract_body is None
            or exclude_body is None
            or "excludeFromBackup(destinationDir)" not in extract_body
            or not re.search(r"isExcludedFromBackup\s*=\s*true", exclude_body)
        ):
            errors.append(
                "IosOnnxSpeechRuntime.swift must set isExcludedFromBackup = true on extracted "
                "ONNX speech directories (Apple Guideline 2.23)"
            )

    adapters_swift = repo_root / "mobile/iosApp/WordwayApp/IosPlatformAdapters.swift"
    if not adapters_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosPlatformAdapters.swift")
    else:
        adapters_text = adapters_swift.read_text(encoding="utf-8")
        storage_block = _extract_brace_block(adapters_text, "class IosModelPackStorageAdapter")
        if (
            storage_block is None
            or "IosZipArchiveExtractor.extractArchiveAtomically(" not in storage_block
            or "IosZipArchiveExtractor.verifiedDirectoryPath(" not in storage_block
        ):
            errors.append(
                "IosPlatformAdapters.swift IosModelPackStorageAdapter must delegate ZIP archive "
                "extraction and marker verification to IosZipArchiveExtractor"
            )


def _verify_speech_packs_settings_ui_parity(repo_root: Path, errors: list[str]) -> None:
    settings_kt = (
        repo_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    if not settings_kt.is_file():
        errors.append(
            "Missing Android Settings screen for ONNX speech packs check: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
        )
    else:
        android_text = settings_kt.read_text(encoding="utf-8")
        if "speechPackItems" not in android_text:
            errors.append(
                "PacksAndSettingsScreen.kt must render modelPacksState.speechPackItems (ADR-0010)"
            )
        if SPEECH_SETTINGS_HEADING not in android_text:
            errors.append(
                f"PacksAndSettingsScreen.kt missing offline speech packs heading: "
                f"{SPEECH_SETTINGS_HEADING}"
            )
        if '"Nghe thử"' not in android_text:
            errors.append(
                'PacksAndSettingsScreen.kt missing Settings TTS test action: "Nghe thử" (ADR-0013)'
            )

    onboarding_kt = (
        repo_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt"
    )
    if not onboarding_kt.is_file():
        errors.append(
            "Missing Android Onboarding screen for speech packs check: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/OnboardingFlowScreen.kt"
        )
    elif ONBOARDING_SPEECH_HEADING not in onboarding_kt.read_text(encoding="utf-8"):
        errors.append(
            f"OnboardingFlowScreen.kt missing Onboarding speech heading: "
            f"{ONBOARDING_SPEECH_HEADING} (ADR-0015)"
        )

    tabs_swift = repo_root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    if not tabs_swift.is_file():
        errors.append(
            "Missing iOS tabs view for ONNX speech packs check: "
            "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
        )
    else:
        tabs_text = tabs_swift.read_text(encoding="utf-8")
        settings_block = _extract_brace_block(tabs_text, "struct PacksSettingsTabView")
        packs_section_block = _extract_brace_block(tabs_text, "struct ModelPackSettingsSectionView")
        ios_settings_text = (settings_block or "") + "\n" + (packs_section_block or "")
        if "speechPackItems" not in ios_settings_text:
            errors.append(
                "WordwayTabsView.swift Settings must render modelPacksState.speechPackItems "
                "(ADR-0010)"
            )
        if SPEECH_SETTINGS_HEADING not in ios_settings_text:
            errors.append(
                f"WordwayTabsView.swift Settings missing offline speech packs heading: "
                f"{SPEECH_SETTINGS_HEADING}"
            )
        if '"Nghe thử"' not in ios_settings_text:
            errors.append(
                'WordwayTabsView.swift Settings missing TTS test action: "Nghe thử" (ADR-0013)'
            )
        if "speechRecognizer.isAvailable(" not in tabs_text:
            errors.append(
                "WordwayTabsView.swift must query speechRecognizer.isAvailable( for composite "
                "offline ASR availability (ADR-0010)"
            )

    onboarding_swift = repo_root / "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift"
    if not onboarding_swift.is_file():
        errors.append(
            "Missing iOS Onboarding view for speech packs check: "
            "mobile/iosApp/WordwayApp/WordwayOnboardingView.swift"
        )
    elif ONBOARDING_SPEECH_HEADING not in onboarding_swift.read_text(encoding="utf-8"):
        errors.append(
            f"WordwayOnboardingView.swift missing Onboarding speech heading: "
            f"{ONBOARDING_SPEECH_HEADING} (ADR-0015)"
        )


def _verify_onnx_speech_licenses_and_notices(repo_root: Path, errors: list[str]) -> None:
    doc_paths = (*THIRD_PARTY_NOTICE_PATHS, "docs/release/third-party-licenses.md")
    texts: dict[str, str] = {}
    for rel in doc_paths:
        path = repo_root / rel
        if not path.is_file() or path.stat().st_size == 0:
            errors.append(f"Missing or empty ONNX speech license/notice file: {rel}")
            continue
        texts[rel] = path.read_text(encoding="utf-8")

    for rel, text in texts.items():
        for token in REQUIRED_SPEECH_NOTICE_TOKENS:
            if token.lower() not in text.lower():
                errors.append(f"{rel} missing required ONNX speech attribution: {token}")
        if OPEN_RAIL_M_PATTERN.search(text) is None:
            errors.append(f"{rel} missing BigScience Open RAIL-M attribution for supertonic-3")

    android_notice_rel = "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt"
    if (
        android_notice_rel in texts
        and "com.microsoft.onnxruntime:onnxruntime-android" not in texts[android_notice_rel]
    ):
        errors.append(
            "Android THIRD_PARTY_NOTICE.txt must attribute "
            "com.microsoft.onnxruntime:onnxruntime-android (MIT)"
        )

    ios_notice_rel = "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    if ios_notice_rel in texts and "onnxruntime-android" in texts[ios_notice_rel]:
        errors.append(
            "iOS THIRD_PARTY_NOTICE.txt must not leak Android Maven coordinate onnxruntime-android"
        )

    for mobile_notice_rel in (android_notice_rel, ios_notice_rel):
        if mobile_notice_rel in texts and (
            "vieneu-tts" in texts[mobile_notice_rel].lower()
            or "tts-vieneu-v3-nano-vi-v1" in texts[mobile_notice_rel].lower()
        ):
            errors.append(
                f"{mobile_notice_rel} must not retain removed mobile VieNeu-TTS attribution "
                "(ADR-0013)"
            )

    for cloud_doc_rel in ("THIRD_PARTY_NOTICE.txt", "docs/release/third-party-licenses.md"):
        if cloud_doc_rel not in texts:
            continue
        cloud_text = texts[cloud_doc_rel]
        if "NVIDIA Open Model" not in cloud_text or "Parakeet-CTC-0.6B" not in cloud_text:
            errors.append(
                f"{cloud_doc_rel} must attribute Cloud-only NVIDIA Parakeet-CTC-0.6B-Vietnamese "
                "(NVIDIA Open Model License)"
            )

    licenses_rel = "docs/release/third-party-licenses.md"
    if licenses_rel in texts:
        lic_text = texts[licenses_rel]
        if "espeak-ng" not in lic_text or "GPLv3" not in lic_text:
            errors.append(
                "docs/release/third-party-licenses.md must preserve strict espeak-ng GPLv3 "
                "server-only isolation rule"
            )


def verify_onnx_speech_compliance(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify Spec B (#110) zero-espeak mobile isolation, ONNX runtimes, Settings UI & licenses."""
    errors: list[str] = []
    _verify_zero_mobile_espeak(repo_root, errors)
    _verify_android_onnx_speech(repo_root, errors)
    _verify_ios_onnx_speech(repo_root, errors)
    _verify_speech_packs_settings_ui_parity(repo_root, errors)
    _verify_onnx_speech_licenses_and_notices(repo_root, errors)
    return errors


# ---------------------------------------------------------------------------
# Spec #112 (ADR-0011): Direct HF Speech Packs, Gapless Audio & Duolingo UX
# ---------------------------------------------------------------------------

DIRECT_HF_SPEECH_PACKS: tuple[tuple[str, str], ...] = (
    ("tts-supertonic3-multilang-v1", "SPEECH_TTS_SUPERTONIC3_PACK_ID"),
    ("asr-zipformer-vi-30m-v1", "SPEECH_ASR_ZIPFORMER_VI_PACK_ID"),
    ("asr-whisper-base-multilang-v1", "SPEECH_ASR_WHISPER_BASE_PACK_ID"),
)
FORBIDDEN_SCENARIO_TOKENS: tuple[str, ...] = (
    "Hội thoại tình huống",
    "ScenarioConversationOverlay",
    "showScenarioSheet",
)
HEX_SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
MULTITONE_TAB_ICON_NAMES: tuple[str, ...] = (
    "WordwayTabHomeIcon",
    "WordwayTabReviewIcon",
    "WordwayTabCameraIcon",
    "WordwayTabMomentsIcon",
    "WordwayTabSettingsIcon",
)


def _iter_call_blocks(text: str, symbol: str) -> list[str]:
    blocks: list[str] = []
    pattern = re.compile(rf"\b{re.escape(symbol)}\s*\(")
    for match in pattern.finditer(text):
        block = _extract_paren_block(text, match.start())
        if block is not None:
            blocks.append(block)
    return blocks


def _resolve_remote_files_block(manager_text: str, descriptor_block: str) -> str | None:
    ref_match = re.search(r"\bremoteFiles\s*=\s*([A-Za-z_][A-Za-z0-9_]*)", descriptor_block)
    if ref_match is None:
        return None
    ref_name = ref_match.group(1)
    if ref_name == "listOf":
        return _extract_paren_block(descriptor_block, ref_match.start(1))
    val_match = re.search(
        rf"\bval\s+{re.escape(ref_name)}\b[^=]*=\s*listOf\s*\(",
        manager_text,
        flags=re.DOTALL,
    )
    if val_match is None:
        return None
    return _extract_paren_block(manager_text, val_match.end() - 1)


def _verify_direct_hf_speech_packs(repo_root: Path, errors: list[str]) -> None:
    manager_path = (
        repo_root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/packs/"
        "ModelPackManager.kt"
    )
    if not manager_path.is_file():
        errors.append(
            "Missing KMP ModelPack catalog for direct HF check: "
            "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/packs/ModelPackManager.kt"
        )
        return

    text = manager_path.read_text(encoding="utf-8")
    for removed_token in ("SPEECH_TTS_VIENEU_NANO_PACK_ID", "tts-vieneu-v3-nano-vi-v1"):
        if removed_token in text:
            errors.append(
                f"ModelPackManager.kt must not reintroduce removed mobile VieNeu-TTS token: "
                f"{removed_token} (ADR-0013)"
            )
    hf_base_consts: dict[str, str] = {
        match.group(1): match.group(2)
        for match in re.finditer(
            r'const\s+val\s+([A-Z0-9_]+)\s*=\s*"(https://huggingface\.co/[^"]+/resolve/main)"',
            text,
        )
    }
    descriptors = _iter_call_blocks(text, "ModelPackDescriptor")

    for pack_id, pack_const in DIRECT_HF_SPEECH_PACKS:
        if not re.search(
            rf'const\s+val\s+{re.escape(pack_const)}\s*=\s*"{re.escape(pack_id)}"',
            text,
        ):
            errors.append(
                f"ModelPackManager.kt missing constant binding {pack_const} = {pack_id!r}"
            )

        desc_block = next(
            (
                block
                for block in descriptors
                if re.search(
                    rf'\bid\s*=\s*(?:{re.escape(pack_const)}|"{re.escape(pack_id)}")\b',
                    block,
                )
            ),
            None,
        )
        if desc_block is None:
            errors.append(f"ModelPackManager.kt missing ModelPackDescriptor for {pack_id}")
            continue

        if not re.search(
            r"\barchiveFormat\s*=\s*ModelPackArchiveFormat\.MULTI_FILE_MANIFEST\b",
            desc_block,
        ):
            errors.append(
                f"ModelPackManager.kt speech pack '{pack_id}' must use "
                "ModelPackArchiveFormat.MULTI_FILE_MANIFEST (ADR-0011)"
            )
        if not re.search(r"\brequiresCustomMirror\s*=\s*false\b", desc_block) or re.search(
            r"\brequiresCustomMirror\s*=\s*true\b",
            desc_block,
        ):
            errors.append(
                f"ModelPackManager.kt speech pack '{pack_id}' must set "
                "requiresCustomMirror = false for 1-tap HuggingFace downloads (ADR-0011)"
            )
        if "pending-" in desc_block.lower():
            errors.append(
                f"ModelPackManager.kt speech pack '{pack_id}' contains forbidden 'pending-' placeholder"
            )
        sha_match = re.search(r'\bchecksumSha256\s*=\s*"([^"]+)"', desc_block)
        if sha_match is None or not HEX_SHA256_RE.match(sha_match.group(1)):
            errors.append(
                f"ModelPackManager.kt speech pack '{pack_id}' must declare a valid 64-char hex "
                "SHA-256 checksum"
            )

        remote_block = _resolve_remote_files_block(text, desc_block)
        if remote_block is None:
            errors.append(
                f"ModelPackManager.kt speech pack '{pack_id}' must declare non-empty remoteFiles"
            )
            continue
        if "pending-" in remote_block.lower():
            errors.append(
                f"ModelPackManager.kt speech pack '{pack_id}' remoteFiles contains forbidden "
                "'pending-' placeholder"
            )

        remote_entries = _iter_call_blocks(remote_block, "ModelPackRemoteFile")
        if not remote_entries:
            errors.append(
                f"ModelPackManager.kt speech pack '{pack_id}' remoteFiles list must contain "
                "at least one ModelPackRemoteFile entry"
            )
            continue

        for idx, entry in enumerate(remote_entries, start=1):
            file_sha = re.search(r'\bchecksumSha256\s*=\s*"([^"]+)"', entry)
            if file_sha is None or not HEX_SHA256_RE.match(file_sha.group(1)):
                errors.append(
                    f"ModelPackManager.kt speech pack '{pack_id}' remoteFile #{idx} missing valid "
                    "64-char hex SHA-256 checksum"
                )
            url_match = re.search(r'\bdownloadUrl\s*=\s*"([^"]+)"', entry)
            if url_match is None:
                errors.append(
                    f"ModelPackManager.kt speech pack '{pack_id}' remoteFile #{idx} missing downloadUrl"
                )
                continue
            raw_url = url_match.group(1)
            is_direct_hf = (
                raw_url.startswith("https://huggingface.co/") and "/resolve/main/" in raw_url
            )
            var_url_match = re.match(r"^\$([A-Z0-9_]+)/.+", raw_url)
            is_const_hf = var_url_match is not None and var_url_match.group(1) in hf_base_consts
            if not is_direct_hf and not is_const_hf:
                errors.append(
                    f"ModelPackManager.kt speech pack '{pack_id}' remoteFile #{idx} must target "
                    f"public HuggingFace resolve/main URL (got {raw_url!r})"
                )


def _verify_gapless_bgm_ducking(repo_root: Path, errors: list[str]) -> None:
    android_audio = (
        repo_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/AndroidSoundEffectsAdapter.kt"
    )
    if not android_audio.is_file():
        errors.append(
            "Missing Android sound adapter: "
            "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
            "AndroidSoundEffectsAdapter.kt"
        )
    else:
        audio_text = android_audio.read_text(encoding="utf-8")
        for token in ("AudioTrack", "MODE_STATIC", "setLoopPoints", "parseWavPcm"):
            if token not in audio_text:
                errors.append(
                    f"AndroidSoundEffectsAdapter.kt missing gapless hardware BGM primitive: {token}"
                )
        if "MediaPlayer" in audio_text:
            errors.append(
                "AndroidSoundEffectsAdapter.kt must use static AudioTrack instead of gapped MediaPlayer"
            )
        init_body = _extract_function_body(audio_text, "fun initializeAndStartStaticLoopTrack(")
        write_idx = init_body.find("track.write(") if init_body else -1
        if init_body is None or write_idx == -1:
            errors.append(
                "AndroidSoundEffectsAdapter.kt missing initializeAndStartStaticLoopTrack( "
                "with static track.write( sequence (ADR-0013)"
            )
        else:
            before_write = init_body[:write_idx]
            after_write = init_body[write_idx:]
            if "STATE_UNINITIALIZED" not in before_write:
                errors.append(
                    "AndroidSoundEffectsAdapter.kt must guard STATE_UNINITIALIZED before write() "
                    "(ADR-0013)"
                )
            if "STATE_INITIALIZED" in before_write or "STATE_NO_STATIC_DATA" in before_write:
                errors.append(
                    "AndroidSoundEffectsAdapter.kt must accept STATE_NO_STATIC_DATA before write() "
                    "and only assert STATE_INITIALIZED after writing PCM (ADR-0013)"
                )
            if "STATE_INITIALIZED" not in after_write:
                errors.append(
                    "AndroidSoundEffectsAdapter.kt must verify STATE_INITIALIZED after write() "
                    "(ADR-0013)"
                )
        if "STATE_NO_STATIC_DATA" not in audio_text:
            errors.append(
                "AndroidSoundEffectsAdapter.kt must document AOSP STATE_NO_STATIC_DATA lifecycle "
                "(ADR-0013)"
            )
        if not re.search(r"\bDEFAULT_BGM_VOLUME\s*(?::\s*Float\s*)?=\s*0\.45f\b", audio_text):
            errors.append(
                "AndroidSoundEffectsAdapter.kt must define DEFAULT_BGM_VOLUME = 0.45f (ADR-0013)"
            )
        if not re.search(r"\bDUCKED_BGM_VOLUME\s*(?::\s*Float\s*)?=\s*0\.10f\b", audio_text):
            errors.append(
                "AndroidSoundEffectsAdapter.kt must define DUCKED_BGM_VOLUME = 0.10f "
                "(soft ~22% TTS ducking, not 0.0f)"
            )

    guided_swift = repo_root / "mobile/iosApp/WordwayApp/IosGuidedUxState.swift"
    if not guided_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosGuidedUxState.swift")
    else:
        guided_text = guided_swift.read_text(encoding="utf-8")
        if not re.search(r"\bactiveBgmVolume\s*:\s*Float\s*=\s*0\.45\b", guided_text):
            errors.append(
                "IosGuidedUxState.swift IosSoundResourceCatalog must define "
                "activeBgmVolume: Float = 0.45 (ADR-0013)"
            )
        if not re.search(r"\bduckedBgmVolume\s*:\s*Float\s*=\s*0\.10\b", guided_text):
            errors.append(
                "IosGuidedUxState.swift IosSoundResourceCatalog must define "
                "duckedBgmVolume: Float = 0.10 (soft ~22% TTS ducking)"
            )

    ios_audio = repo_root / "mobile/iosApp/WordwayApp/IosAudioFeedbackAdapter.swift"
    if not ios_audio.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/IosAudioFeedbackAdapter.swift")
    else:
        ios_audio_text = ios_audio.read_text(encoding="utf-8")
        if "IosSoundResourceCatalog.duckedBgmVolume" not in ios_audio_text:
            errors.append(
                "IosAudioFeedbackAdapter.swift must apply IosSoundResourceCatalog.duckedBgmVolume "
                "for continuous soft 20% TTS ducking"
            )
        if re.search(
            r"\b(?:setVolume\s*\(\s*0(?:\.0+)?\b|volume\s*=\s*0(?:\.0+)?\b)",
            ios_audio_text,
        ):
            errors.append(
                "IosAudioFeedbackAdapter.swift must not mute BGM volume to 0 during ducking"
            )

    main_kt = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
    if not main_kt.is_file():
        errors.append(
            "Missing mobile/androidApp/src/main/kotlin/com/wordway/android/MainActivity.kt"
        )
    else:
        main_text = main_kt.read_text(encoding="utf-8")
        if "setAppForeground(true)" not in main_text or "setAppForeground(false)" not in main_text:
            errors.append(
                "MainActivity.kt must invoke setAppForeground(true) and setAppForeground(false) "
                "for BGM lifecycle restore"
            )

    app_swift = repo_root / "mobile/iosApp/WordwayApp/WordwayApp.swift"
    if not app_swift.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/WordwayApp.swift")
    else:
        app_text = app_swift.read_text(encoding="utf-8")
        if "setAppForeground(true)" not in app_text or "setAppForeground(false)" not in app_text:
            errors.append(
                "WordwayApp.swift must invoke setAppForeground(true) and setAppForeground(false) "
                "on scenePhase transitions for BGM lifecycle restore"
            )


def _verify_duolingo_ux_parity(repo_root: Path, errors: list[str]) -> None:
    android_ui = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui"
    ios_dir = repo_root / "mobile/iosApp/WordwayApp"

    icons_kt = android_ui / "WordwayIcons.kt"
    if not icons_kt.is_file():
        errors.append(f"Missing {icons_kt.relative_to(repo_root).as_posix()}")
    else:
        icons_kt_text = icons_kt.read_text(encoding="utf-8")
        if "fun WordwayGoogleLogoIcon(" not in icons_kt_text:
            errors.append("WordwayIcons.kt must define fun WordwayGoogleLogoIcon(")
        if "fun WordwayFlameIcon(" not in icons_kt_text:
            errors.append("WordwayIcons.kt must define fun WordwayFlameIcon(")
        for icon_name in MULTITONE_TAB_ICON_NAMES:
            if f"fun {icon_name}(" not in icons_kt_text:
                errors.append(f"WordwayIcons.kt missing multi-tone tab icon: fun {icon_name}(")

    icons_swift = ios_dir / "WordwayIcons.swift"
    if not icons_swift.is_file():
        errors.append(f"Missing {icons_swift.relative_to(repo_root).as_posix()}")
    else:
        icons_swift_text = icons_swift.read_text(encoding="utf-8")
        if "struct WordwayGoogleLogoIcon" not in icons_swift_text:
            errors.append("WordwayIcons.swift must define struct WordwayGoogleLogoIcon")
        if "struct WordwayFlameIcon" not in icons_swift_text:
            errors.append("WordwayIcons.swift must define struct WordwayFlameIcon")
        for icon_name in MULTITONE_TAB_ICON_NAMES:
            if f"struct {icon_name}" not in icons_swift_text:
                errors.append(f"WordwayIcons.swift missing multi-tone tab icon: struct {icon_name}")

    theme_kt = android_ui / "WordwayTheme.kt"
    if not theme_kt.is_file():
        errors.append(f"Missing {theme_kt.relative_to(repo_root).as_posix()}")
    else:
        theme_kt_text = theme_kt.read_text(encoding="utf-8")
        if "fun WordwayBottomNavBar(" not in theme_kt_text:
            errors.append("WordwayTheme.kt must define docked fun WordwayBottomNavBar(")
        google_btn_body = _extract_function_body(theme_kt_text, "fun WordwayGoogleSignInButton(")
        if google_btn_body is None or "WordwayGoogleLogoIcon(" not in google_btn_body:
            errors.append(
                "WordwayTheme.kt WordwayGoogleSignInButton must render WordwayGoogleLogoIcon("
            )

    theme_swift = ios_dir / "WordwayTheme.swift"
    if not theme_swift.is_file():
        errors.append(f"Missing {theme_swift.relative_to(repo_root).as_posix()}")
    else:
        if "struct WordwayBottomTabBar" not in theme_swift.read_text(encoding="utf-8"):
            errors.append("WordwayTheme.swift must define docked struct WordwayBottomTabBar")

    moments_kt = android_ui / "MomentsScreen.kt"
    if not moments_kt.is_file():
        errors.append(f"Missing {moments_kt.relative_to(repo_root).as_posix()}")
    else:
        m_kt_text = moments_kt.read_text(encoding="utf-8")
        if (
            "WordwayGoogleSignInButton(" not in m_kt_text
            and "WordwayGoogleLogoIcon(" not in m_kt_text
        ):
            errors.append(
                "MomentsScreen.kt must render WordwayGoogleSignInButton / WordwayGoogleLogoIcon"
            )
        if "— hoặc —" not in m_kt_text and 'text = "hoặc"' not in m_kt_text:
            errors.append("MomentsScreen.kt missing horizontal '— hoặc —' auth divider")
        if "Đăng nhập hoặc tạo Moments" not in m_kt_text:
            errors.append("MomentsScreen.kt missing 'Đăng nhập hoặc tạo Moments' auth heading")

    moments_coord_kt = android_ui / "MomentsAuthCoordinator.kt"
    if not moments_coord_kt.is_file():
        errors.append(f"Missing {moments_coord_kt.relative_to(repo_root).as_posix()}")
    else:
        if "signInWithProvider(" not in moments_coord_kt.read_text(encoding="utf-8"):
            errors.append("MomentsAuthCoordinator.kt missing unified signInWithProvider( flow")

    moments_swift = ios_dir / "WordwayMomentsTabView.swift"
    if not moments_swift.is_file():
        errors.append(f"Missing {moments_swift.relative_to(repo_root).as_posix()}")
    else:
        m_swift_text = moments_swift.read_text(encoding="utf-8")
        for required in ("WordwayGoogleLogoIcon", "— hoặc —", "Đăng nhập hoặc tạo Moments"):
            if required not in m_swift_text:
                errors.append(
                    f"WordwayMomentsTabView.swift missing Moments auth element: {required}"
                )

    onboarding_kt = android_ui / "OnboardingFlowScreen.kt"
    if not onboarding_kt.is_file():
        errors.append(f"Missing {onboarding_kt.relative_to(repo_root).as_posix()}")
    else:
        ob_kt_text = onboarding_kt.read_text(encoding="utf-8")
        for required in ("Đã có tài khoản? Đăng nhập", "Chạy ngoại tuyến ngay"):
            if required not in ob_kt_text:
                errors.append(
                    f"OnboardingFlowScreen.kt missing onboarding account-fork copy: {required}"
                )

    onboarding_swift = ios_dir / "WordwayOnboardingView.swift"
    if not onboarding_swift.is_file():
        errors.append(f"Missing {onboarding_swift.relative_to(repo_root).as_posix()}")
    else:
        ob_swift_text = onboarding_swift.read_text(encoding="utf-8")
        for required in ("Đã có tài khoản? Đăng nhập", "Chạy ngoại tuyến ngay"):
            if required not in ob_swift_text:
                errors.append(
                    f"WordwayOnboardingView.swift missing onboarding account-fork copy: {required}"
                )

    ask_kt = android_ui / "AskScreen.kt"
    if not ask_kt.is_file():
        errors.append(f"Missing {ask_kt.relative_to(repo_root).as_posix()}")
    else:
        ask_kt_text = ask_kt.read_text(encoding="utf-8")
        dock_kt = _extract_function_body(ask_kt_text, "private fun ThreeStyleCameraDock(")
        if dock_kt is None:
            errors.append("AskScreen.kt missing private fun ThreeStyleCameraDock(")
        elif "Tình huống" in dock_kt or "WordwayIconGlyph.SCENARIOS" in dock_kt:
            errors.append(
                "AskScreen.kt ThreeStyleCameraDock must not include Camera 'Tình huống' picker action"
            )
        for forbidden in FORBIDDEN_SCENARIO_TOKENS:
            if forbidden in ask_kt_text:
                errors.append(
                    f"AskScreen.kt must not contain removed Scenario UI token: {forbidden} "
                    "(ADR-0013)"
                )

    ask_swift = ios_dir / "WordwayAskTabView.swift"
    if not ask_swift.is_file():
        errors.append(f"Missing {ask_swift.relative_to(repo_root).as_posix()}")
    else:
        ask_swift_text = ask_swift.read_text(encoding="utf-8")
        dock_swift = _extract_function_body(ask_swift_text, "private func threeStyleControlDock(")
        if dock_swift is None:
            errors.append("WordwayAskTabView.swift missing private func threeStyleControlDock(")
        elif "Tình huống" in dock_swift or ".scenarios" in dock_swift:
            errors.append(
                "WordwayAskTabView.swift threeStyleControlDock must not include Camera "
                "'Tình huống' picker action"
            )
        for forbidden in FORBIDDEN_SCENARIO_TOKENS:
            if forbidden in ask_swift_text:
                errors.append(
                    f"WordwayAskTabView.swift must not contain removed Scenario UI token: "
                    f"{forbidden} (ADR-0013)"
                )

    play_kt = android_ui / "ProgressAndPlayScreen.kt"
    if not play_kt.is_file():
        errors.append(f"Missing {play_kt.relative_to(repo_root).as_posix()}")
    else:
        play_kt_text = play_kt.read_text(encoding="utf-8")
        for forbidden in FORBIDDEN_SCENARIO_TOKENS:
            if forbidden in play_kt_text:
                errors.append(
                    f"ProgressAndPlayScreen.kt must not contain removed Scenario UI token: "
                    f"{forbidden} (ADR-0013)"
                )

    tabs_swift = ios_dir / "WordwayTabsView.swift"
    if not tabs_swift.is_file():
        errors.append(f"Missing {tabs_swift.relative_to(repo_root).as_posix()}")
    else:
        tabs_swift_text = tabs_swift.read_text(encoding="utf-8")
        for forbidden in FORBIDDEN_SCENARIO_TOKENS:
            if forbidden in tabs_swift_text:
                errors.append(
                    f"WordwayTabsView.swift must not contain removed Scenario UI token: "
                    f"{forbidden} (ADR-0013)"
                )


# ---------------------------------------------------------------------------
# Spec #113 (ADR-0012): Migrations 004/5.sqm, Học tập Hub, Card Detail & Pre-Onboarding Auth
# ---------------------------------------------------------------------------


def _check_adr12_migrations(repo_root: Path, errors: list[str]) -> None:
    mig_004 = repo_root / "server/migrations/004_moments_drop_age_gate.sql"
    if not mig_004.is_file():
        errors.append("Missing forward migration: server/migrations/004_moments_drop_age_gate.sql")
    else:
        sql_004 = mig_004.read_text(encoding="utf-8")
        if not re.search(
            r"\bDROP\s+CONSTRAINT\s+(?:IF\s+EXISTS\s+)?accounts_age_16_plus_check\b",
            sql_004,
            flags=re.IGNORECASE,
        ):
            errors.append(
                "server/migrations/004_moments_drop_age_gate.sql must drop "
                "accounts_age_16_plus_check constraint (ADR-0012)"
            )
        if not re.search(
            r"\bALTER\s+COLUMN\s+date_of_birth\s+DROP\s+NOT\s+NULL\b",
            sql_004,
            flags=re.IGNORECASE,
        ):
            errors.append(
                "server/migrations/004_moments_drop_age_gate.sql must relax "
                "date_of_birth DROP NOT NULL (ADR-0012)"
            )

    mig_5 = repo_root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/5.sqm"
    if not mig_5.is_file():
        errors.append(
            "Missing SQLDelight XP migration: "
            "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/5.sqm"
        )
    else:
        sql_5 = mig_5.read_text(encoding="utf-8")
        if not re.search(
            r"\bALTER\s+TABLE\s+learner_profile\s+ADD\s+COLUMN\s+total_xp\b",
            sql_5,
            flags=re.IGNORECASE,
        ):
            errors.append("SQLDelight 5.sqm must add total_xp column to learner_profile (ADR-0012)")
        if not re.search(
            r"\bUPDATE\s+learner_profile\s+SET\s+total_xp\b",
            sql_5,
            flags=re.IGNORECASE,
        ):
            errors.append("SQLDelight 5.sqm must backfill total_xp for existing learners")


def _check_adr13_scenario_drop(repo_root: Path, errors: list[str]) -> None:
    db_dir = repo_root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db"
    mig_6 = db_dir / "6.sqm"
    if not mig_6.is_file():
        errors.append(
            "Missing SQLDelight Scenario removal migration: "
            "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/6.sqm (ADR-0013)"
        )
    else:
        sql_6 = mig_6.read_text(encoding="utf-8")
        if not re.search(
            r"\bDROP\s+TABLE\s+(?:IF\s+EXISTS\s+)?scenario_sessions\b",
            sql_6,
            flags=re.IGNORECASE,
        ):
            errors.append("SQLDelight 6.sqm must drop scenario_sessions table (ADR-0013)")

    if (db_dir / "ScenarioSessions.sq").exists():
        errors.append("Deleted SQLDelight schema ScenarioSessions.sq must not reappear (ADR-0013)")

    common_main = repo_root / "mobile/shared/src/commonMain"
    if not common_main.is_dir():
        errors.append(
            "Missing KMP shared source tree for Scenario drop check: "
            "mobile/shared/src/commonMain (ADR-0013)"
        )
        return
    catalog_path = (
        common_main / "kotlin/com/wordway/shared/core/scenarios/CuratedScenarioCatalog.kt"
    )
    if catalog_path.exists() or any(common_main.rglob("CuratedScenarioCatalog.kt")):
        errors.append("Deleted KMP CuratedScenarioCatalog.kt must not reappear (ADR-0013)")


def _check_learn_nav_and_detail(repo_root: Path, errors: list[str]) -> None:
    android_ui = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui"
    ios_dir = repo_root / "mobile/iosApp/WordwayApp"

    shell_kt = android_ui / "WordwayAppShell.kt"
    if not shell_kt.is_file():
        errors.append(f"Missing {shell_kt.relative_to(repo_root).as_posix()}")
    else:
        shell_text = shell_kt.read_text(encoding="utf-8")
        for token in ('"Học tập"', '"Cài đặt"', "BackHandler", "CAMERA_HERO_BUTTON_SIZE_DP"):
            if token not in shell_text:
                errors.append(f"WordwayAppShell.kt missing navigation token: {token}")

    coll_kt = android_ui / "CollectionScreen.kt"
    if not coll_kt.is_file():
        errors.append(f"Missing {coll_kt.relative_to(repo_root).as_posix()}")
    else:
        coll_text = coll_kt.read_text(encoding="utf-8")
        for token in ("CardPhotoZoomOverlay", '"Gửi bạn"', '"Đổi ảnh"'):
            if token not in coll_text:
                errors.append(f"CollectionScreen.kt missing Card Detail token: {token}")

    crop_kt = android_ui / "WordwayPhotoCropSheet.kt"
    if not crop_kt.is_file():
        errors.append(f"Missing {crop_kt.relative_to(repo_root).as_posix()}")
    elif "Tách nhãn dán vật thể" not in crop_kt.read_text(encoding="utf-8"):
        errors.append(
            'WordwayPhotoCropSheet.kt missing sticker cutout action: "Tách nhãn dán vật thể"'
        )

    living_kt = android_ui / "WordwayLivingKit.kt"
    if not living_kt.is_file():
        errors.append(f"Missing {living_kt.relative_to(repo_root).as_posix()}")
    else:
        living_text = living_kt.read_text(encoding="utf-8")
        for token in ("fun WordwayThinkingSphereOverlay(", "projectFibonacciSphereDots"):
            if token not in living_text:
                errors.append(f"WordwayLivingKit.kt missing 3D sphere thinking token: {token}")
        if "WordwayThinkingEdgeGlowOverlay" in living_text:
            errors.append(
                "WordwayLivingKit.kt must not retain deleted WordwayThinkingEdgeGlowOverlay "
                "(ADR-0013)"
            )

    theme_swift = ios_dir / "WordwayTheme.swift"
    if not theme_swift.is_file():
        errors.append(f"Missing {theme_swift.relative_to(repo_root).as_posix()}")
    else:
        theme_text = theme_swift.read_text(encoding="utf-8")
        for token in (
            '"Học tập"',
            '"Cài đặt"',
            "struct WordwayPhotoZoomLightbox",
            "struct WordwayThinkingSphereOverlay",
            "WordwayHeroCameraButtonStyle",
        ):
            if token not in theme_text:
                errors.append(f"WordwayTheme.swift missing UI parity token: {token}")
        if "WordwayThinkingEdgeGlowOverlay" in theme_text:
            errors.append(
                "WordwayTheme.swift must not retain deleted WordwayThinkingEdgeGlowOverlay "
                "(ADR-0013)"
            )

    tabs_swift = ios_dir / "WordwayTabsView.swift"
    if not tabs_swift.is_file():
        errors.append(f"Missing {tabs_swift.relative_to(repo_root).as_posix()}")
    else:
        tabs_text = tabs_swift.read_text(encoding="utf-8")
        for token in (
            '"Học tập"',
            '"Cài đặt"',
            '"Gửi bạn"',
            '"Đổi ảnh"',
            "WordwayPhotoZoomLightbox",
            "IosPreOnboardingAuthFlow",
        ):
            if token not in tabs_text:
                errors.append(f"WordwayTabsView.swift missing UI parity token: {token}")

    crop_swift = ios_dir / "WordwayPhotoCropSheet.swift"
    if not crop_swift.is_file():
        errors.append(f"Missing {crop_swift.relative_to(repo_root).as_posix()}")
    elif "Tách nhãn dán vật thể" not in crop_swift.read_text(encoding="utf-8"):
        errors.append(
            'WordwayPhotoCropSheet.swift missing sticker cutout action: "Tách nhãn dán vật thể"'
        )

    guided_swift = ios_dir / "IosGuidedUxState.swift"
    if not guided_swift.is_file():
        errors.append(f"Missing {guided_swift.relative_to(repo_root).as_posix()}")
    else:
        guided_text = guided_swift.read_text(encoding="utf-8")
        for token in (
            "struct IosPreOnboardingAuthFlow",
            "openAuthOverlay()",
            "dismissAuthOverlay()",
            "IosFibonacciSphereProjector",
        ):
            if token not in guided_text:
                errors.append(f"IosGuidedUxState.swift missing guided UX / sphere token: {token}")


def verify_unified_ux_parity(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify Spec #113/#114 migrations, Học tập/Chụp hero nav, Card photo edit & 3D sphere UX."""
    errors: list[str] = []
    _check_adr12_migrations(repo_root, errors)
    _check_adr13_scenario_drop(repo_root, errors)
    _check_learn_nav_and_detail(repo_root, errors)
    return errors


def verify_hf_audio_ux_parity(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify Spec #112 (ADR-0011) direct HF speech packs, gapless BGM/ducking & Duolingo UX."""
    errors: list[str] = []
    _verify_direct_hf_speech_packs(repo_root, errors)
    _verify_gapless_bgm_ducking(repo_root, errors)
    _verify_duolingo_ux_parity(repo_root, errors)
    return errors


# ---------------------------------------------------------------------------
# Spec #116 (ADR-0014): Smooth Inference, Fast Single-Flight TTS & Native Scales
# ---------------------------------------------------------------------------

GEMMA4_RUNTIME_LABEL_RE = re.compile(r"gemma\s*4", flags=re.IGNORECASE)
V1_TARGET_LANGUAGE_TOKENS: tuple[str, ...] = (
    "TargetLanguage.EN",
    "TargetLanguage.JA",
    "TargetLanguage.KO",
    "TargetLanguage.FR",
)
V1_IOS_LANGUAGE_TOKENS: tuple[str, ...] = (".en", ".ja", ".ko", ".fr")


def _check_adr14_model_agnostic_thinking_and_scales(repo_root: Path, errors: list[str]) -> None:
    labels_path = (
        repo_root
        / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/WordwayDisplayLabels.kt"
    )
    if not labels_path.is_file():
        errors.append(f"Missing {labels_path.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        labels_text = labels_path.read_text(encoding="utf-8")
        thinking_body = _extract_function_body(labels_text, "fun thinkingStageLabelVi(")
        if thinking_body is None:
            errors.append(
                "WordwayDisplayLabels.kt missing fun thinkingStageLabelVi( for runtime copy check "
                "(ADR-0014)"
            )
        elif GEMMA4_RUNTIME_LABEL_RE.search(thinking_body):
            errors.append(
                "WordwayDisplayLabels.kt thinkingStageLabelVi() must stay model-agnostic and "
                "must not contain 'Gemma 4' (ADR-0014)"
            )

        v1_match = re.search(
            r"\bval\s+supportedV1TargetLanguages\b[^=]*=\s*listOf\s*\(",
            labels_text,
            flags=re.DOTALL,
        )
        v1_block = (
            _extract_paren_block(labels_text, v1_match.end() - 1) if v1_match is not None else None
        )
        if v1_block is None:
            errors.append(
                "WordwayDisplayLabels.kt missing supportedV1TargetLanguages = listOf(...) "
                "(ADR-0014)"
            )
        else:
            for token in V1_TARGET_LANGUAGE_TOKENS:
                if token not in v1_block:
                    errors.append(
                        f"WordwayDisplayLabels.kt supportedV1TargetLanguages missing {token} "
                        "(ADR-0014)"
                    )
            if "TargetLanguage.ZH" in v1_block:
                errors.append(
                    "WordwayDisplayLabels.kt supportedV1TargetLanguages must exclude "
                    "TargetLanguage.ZH in v1.0 learner pickers (ADR-0014)"
                )

    scale_path = (
        repo_root
        / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ProficiencyScale.kt"
    )
    if not scale_path.is_file():
        errors.append(f"Missing {scale_path.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        scale_text = scale_path.read_text(encoding="utf-8")
        for token in (
            "object ProficiencyScale",
            "fun levelScaleName(",
            "fun levelCode(",
            "fun difficultyCode(",
            "fun trackBadge(",
            "fun normalizeDifficultyToken(",
            '"CEFR"',
            '"JLPT"',
            '"TOPIK"',
            '"N5"',
            '"N1"',
            '"TOPIK 1"',
            '"TOPIK 5–6"',
        ):
            if token not in scale_text:
                errors.append(
                    f"ProficiencyScale.kt missing native proficiency token: {token} (ADR-0014)"
                )

    tts_orch_path = (
        repo_root
        / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/speech/TtsOrchestrator.kt"
    )
    if not tts_orch_path.is_file():
        errors.append(f"Missing {tts_orch_path.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        tts_orch_text = tts_orch_path.read_text(encoding="utf-8")
        for token in (
            "playbackGeneration",
            "fun claimPlaybackGeneration(",
            "suspend fun runSingleFlight(",
            "isSynthesizing",
            "activeUtteranceKey",
            "fun utteranceKey(",
        ):
            if token not in tts_orch_text:
                errors.append(
                    f"TtsOrchestrator.kt missing single-flight generation cancellation primitive: "
                    f"{token} (ADR-0014)"
                )


def _check_adr14_android_camera_and_fast_tts(repo_root: Path, errors: list[str]) -> None:
    platform_dir = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform"
    ui_dir = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui"

    camera_kt = platform_dir / "AndroidCameraController.kt"
    if not camera_kt.is_file():
        errors.append(f"Missing {camera_kt.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        camera_text = camera_kt.read_text(encoding="utf-8")
        if (
            "ImplementationMode.PERFORMANCE" in camera_text
            or re.search(r'"PERFORMANCE"', camera_text) is not None
        ):
            errors.append(
                "AndroidCameraController.kt must not use SurfaceView ImplementationMode.PERFORMANCE "
                "(ADR-0014)"
            )
        bind_body = _extract_function_body(camera_text, "fun bindToPreview(")
        preview_body = _extract_function_body(camera_text, "fun WordwayLiveCameraPreview(")
        has_direct_compatible = "ImplementationMode.COMPATIBLE" in camera_text
        has_helper_compatible = (
            "implementationMode" in camera_text
            and '"COMPATIBLE"' in camera_text
            and bind_body is not None
            and "applyCompatiblePreview(" in bind_body
            and preview_body is not None
            and "applyCompatiblePreview(" in preview_body
        )
        if not has_direct_compatible and not has_helper_compatible:
            errors.append(
                "AndroidCameraController.kt must configure TextureView ImplementationMode.COMPATIBLE "
                "(ADR-0014)"
            )
        snapshot_body = _extract_function_body(camera_text, "fun capturePreviewSnapshotBitmap(")
        if snapshot_body is None or ".bitmap" not in snapshot_body:
            errors.append(
                "AndroidCameraController.kt must expose capturePreviewSnapshotBitmap() reading "
                "TextureView preview.bitmap for Frame-0 capture (ADR-0014)"
            )

    ask_kt = ui_dir / "AskScreen.kt"
    if not ask_kt.is_file():
        errors.append(f"Missing {ask_kt.relative_to(repo_root).as_posix()} (ADR-0014)")
    elif "capturePreviewSnapshotBitmap(" not in ask_kt.read_text(encoding="utf-8"):
        errors.append(
            "AskScreen.kt must invoke capturePreviewSnapshotBitmap( for zero-flash Frame-0 "
            "shutter snapshot capture (ADR-0014)"
        )

    runtime_kt = platform_dir / "AndroidOnnxSpeechRuntime.kt"
    if not runtime_kt.is_file():
        errors.append(f"Missing {runtime_kt.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        runtime_text = runtime_kt.read_text(encoding="utf-8")
        for token in (
            "OptLevel.ALL_OPT",
            "OrtProvider.XNNPACK",
            "class TtsPcmLruCache",
            "AtomicLong",
        ):
            if token not in runtime_text:
                errors.append(
                    f"AndroidOnnxSpeechRuntime.kt missing fast TTS optimization primitive: "
                    f"{token} (ADR-0014)"
                )
        tts_runner_block = _extract_class_body(runtime_text, "class AndroidOnnxTtsRunner")
        if tts_runner_block is None:
            errors.append("AndroidOnnxSpeechRuntime.kt missing class AndroidOnnxTtsRunner")
        else:
            for token in ("TtsPcmLruCache(", "AtomicLong(", "incrementAndGet()", "playbackMutex"):
                if token not in tts_runner_block:
                    errors.append(
                        f"AndroidOnnxSpeechRuntime.kt AndroidOnnxTtsRunner missing {token} "
                        "(ADR-0014)"
                    )
        static_play_body = _extract_function_body(runtime_text, "private fun playStaticTrack(")
        if static_play_body is None:
            errors.append(
                "AndroidOnnxSpeechRuntime.kt missing private fun playStaticTrack( (ADR-0014)"
            )
        else:
            write_pos = static_play_body.find("track.write(")
            pre_write = static_play_body[:write_pos] if write_pos != -1 else static_play_body
            if "STATE_INITIALIZED" in pre_write or "STATE_UNINITIALIZED" not in pre_write:
                errors.append(
                    "AndroidOnnxSpeechRuntime.kt playStaticTrack() must check STATE_UNINITIALIZED "
                    "(never STATE_INITIALIZED) before track.write() for MODE_STATIC (ADR-0014)"
                )

    supertonic_kt = platform_dir / "Supertonic3OnnxTtsPipeline.kt"
    if not supertonic_kt.is_file():
        errors.append(f"Missing {supertonic_kt.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        supertonic_text = supertonic_kt.read_text(encoding="utf-8")
        if "fun resolveDiffusionSteps(" not in supertonic_text:
            errors.append(
                "Supertonic3OnnxTtsPipeline.kt must expose fun resolveDiffusionSteps( (ADR-0014)"
            )
        synth_body = _extract_function_body(supertonic_text, "fun synthesize(")
        if synth_body is None or "resolveDiffusionSteps(" not in synth_body:
            errors.append(
                "Supertonic3OnnxTtsPipeline.kt synthesize() must invoke resolveDiffusionSteps( "
                "(ADR-0014)"
            )
        for punct in ("。", "！", "？", "、"):
            if punct not in supertonic_text:
                errors.append(
                    f"Supertonic3OnnxTtsPipeline.kt missing CJK punctuation chunking delimiter "
                    f"{punct!r} (ADR-0014)"
                )


def _check_adr14_v1_language_pickers_parity(repo_root: Path, errors: list[str]) -> None:
    android_ui = repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui"
    ios_dir = repo_root / "mobile/iosApp/WordwayApp"

    onboarding_kt = android_ui / "OnboardingFlowScreen.kt"
    if not onboarding_kt.is_file():
        errors.append(f"Missing {onboarding_kt.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        ob_kt_text = onboarding_kt.read_text(encoding="utf-8")
        lang_step_body = _extract_function_body(ob_kt_text, "private fun OnboardingLanguageStep(")
        if lang_step_body is None:
            errors.append("OnboardingFlowScreen.kt missing private fun OnboardingLanguageStep(")
        else:
            if "WordwayDisplayLabels.supportedV1TargetLanguages" not in lang_step_body:
                errors.append(
                    "OnboardingFlowScreen.kt OnboardingLanguageStep must use "
                    "WordwayDisplayLabels.supportedV1TargetLanguages (ADR-0014)"
                )
            if (
                "TargetLanguage.entries" in lang_step_body
                or "TargetLanguage.values(" in lang_step_body
            ):
                errors.append(
                    "OnboardingFlowScreen.kt OnboardingLanguageStep must not iterate all "
                    "TargetLanguage entries exposing ZH (ADR-0014)"
                )

    settings_kt = android_ui / "PacksAndSettingsScreen.kt"
    if not settings_kt.is_file():
        errors.append(f"Missing {settings_kt.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        settings_text = settings_kt.read_text(encoding="utf-8")
        if "WordwayDisplayLabels.supportedV1TargetLanguages" not in settings_text:
            errors.append(
                "PacksAndSettingsScreen.kt must use WordwayDisplayLabels.supportedV1TargetLanguages "
                "(ADR-0014)"
            )
        if "TargetLanguage.entries" in settings_text or "TargetLanguage.values(" in settings_text:
            errors.append(
                "PacksAndSettingsScreen.kt must not iterate all TargetLanguage entries exposing ZH "
                "(ADR-0014)"
            )

    guided_swift = ios_dir / "IosGuidedUxState.swift"
    if not guided_swift.is_file():
        errors.append(f"Missing {guided_swift.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        guided_text = guided_swift.read_text(encoding="utf-8")
        v1_swift_match = re.search(
            r"static\s+let\s+supportedV1Languages\s*:\s*\[IosOnboardingLanguage\]\s*=\s*\[([^\]]*)\]",
            guided_text,
        )
        if v1_swift_match is None:
            errors.append(
                "IosGuidedUxState.swift missing static let supportedV1Languages: "
                "[IosOnboardingLanguage] (ADR-0014)"
            )
        else:
            v1_list = v1_swift_match.group(1)
            for token in V1_IOS_LANGUAGE_TOKENS:
                if token not in v1_list:
                    errors.append(
                        f"IosGuidedUxState.swift supportedV1Languages missing {token} (ADR-0014)"
                    )
            if ".zh" in v1_list:
                errors.append(
                    "IosGuidedUxState.swift supportedV1Languages must exclude .zh (ADR-0014)"
                )
        for token in (
            "enum IosProficiencyScale",
            '"CEFR"',
            '"JLPT"',
            '"TOPIK"',
            '"N5"',
            '"TOPIK 1"',
            '"TOPIK 5–6"',
            "defaultPointCount: Int = 144",
        ):
            if token not in guided_text:
                errors.append(
                    f"IosGuidedUxState.swift missing ADR-0014 scale/sphere token: {token}"
                )

    onboarding_swift = ios_dir / "WordwayOnboardingView.swift"
    if not onboarding_swift.is_file():
        errors.append(f"Missing {onboarding_swift.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        ob_swift_text = onboarding_swift.read_text(encoding="utf-8")
        if "IosOnboardingLanguage.supportedV1Languages" not in ob_swift_text:
            errors.append(
                "WordwayOnboardingView.swift must use IosOnboardingLanguage.supportedV1Languages "
                "(ADR-0014)"
            )
        if "IosOnboardingLanguage.allCases" in ob_swift_text:
            errors.append(
                "WordwayOnboardingView.swift must not iterate IosOnboardingLanguage.allCases "
                "exposing .zh (ADR-0014)"
            )

    tabs_swift = ios_dir / "WordwayTabsView.swift"
    if not tabs_swift.is_file():
        errors.append(f"Missing {tabs_swift.relative_to(repo_root).as_posix()} (ADR-0014)")
    else:
        tabs_text = tabs_swift.read_text(encoding="utf-8")
        settings_block = _extract_brace_block(tabs_text, "struct PacksSettingsTabView")
        if settings_block is None:
            errors.append("WordwayTabsView.swift missing struct PacksSettingsTabView (ADR-0014)")
        else:
            if "WordwayDisplayLabels.shared.supportedV1TargetLanguages" not in settings_block:
                errors.append(
                    "WordwayTabsView.swift PacksSettingsTabView must use "
                    "WordwayDisplayLabels.shared.supportedV1TargetLanguages (ADR-0014)"
                )
            if (
                re.search(r"(?<![A-Za-z0-9_])\.zh(?![A-Za-z0-9_])", settings_block) is not None
                or "TargetLanguageCode.allCases" in settings_block
            ):
                errors.append(
                    "WordwayTabsView.swift PacksSettingsTabView must not expose unsupported .zh "
                    "(ADR-0014)"
                )


def verify_adr0014_parity(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify Spec #116 (ADR-0014) smooth camera/thinking, fast single-flight TTS, 4 v1 langs & native scales."""
    errors: list[str] = []
    _check_adr14_model_agnostic_thinking_and_scales(repo_root, errors)
    _check_adr14_android_camera_and_fast_tts(repo_root, errors)
    _check_adr14_v1_language_pickers_parity(repo_root, errors)
    return errors


# ---------------------------------------------------------------------------
# Spec #117 (ADR-0015): GPU Restore, ML Kit Stickers, Single 1.0x TTS & Concise UX
# ---------------------------------------------------------------------------

MLKIT_SEG_DEP = "play-services-mlkit-subject-segmentation"
MLKIT_SEG_CATALOG_ALIAS = "libs.mlkit.subject.segmentation"
FORBIDDEN_GPU_TOKENS: tuple[str, ...] = ("runAtLowerThreadPriority", "libOpenCL.so")
FORBIDDEN_GPU_SOC_MARKERS: tuple[str, ...] = ("mt67", "mt68", "mali-g57")
REQUIRED_EMULATOR_MARKERS: tuple[str, ...] = ('"ranchu"', '"goldfish"', '"cutf"')
FORBIDDEN_TTS_SPEED_TOKENS: tuple[str, ...] = (
    "Tốc độ đọc TTS",
    "WordwayTurtleSlowButton",
    "WordwayTurtleGlyph",
    "setTtsPreferences",
)
FORBIDDEN_JARGON_COPY: tuple[str, ...] = (
    "Tiến độ ôn tập FSRS",
    "Gói giọng nói ngoại tuyến (ONNX)",
    "Giọng nói ngoại tuyến (TTS & ASR)",
    "ONNX Supertonic 3",
    "sticker MagicTouch",
)


def _check_adr15_gpu_and_prompt(repo_root: Path, errors: list[str]) -> None:
    adapter_path = (
        repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "GoogleAiEdgeLiteRtAdapter.kt"
    )
    if not adapter_path.is_file():
        errors.append(f"Missing {adapter_path.relative_to(repo_root).as_posix()} (ADR-0015)")
    else:
        adapter_text = adapter_path.read_text(encoding="utf-8")
        lower_text = adapter_text.lower()
        for token in FORBIDDEN_GPU_TOKENS:
            if token in adapter_text:
                errors.append(
                    f"GoogleAiEdgeLiteRtAdapter.kt must not contain removed GPU throttle/check: "
                    f"{token} (ADR-0015)"
                )
        for marker in FORBIDDEN_GPU_SOC_MARKERS:
            if marker in lower_text:
                errors.append(
                    f"GoogleAiEdgeLiteRtAdapter.kt must not blacklist MediaTek/Mali GPU token: "
                    f"{marker!r} (ADR-0015)"
                )
        for emu in REQUIRED_EMULATOR_MARKERS:
            if emu not in adapter_text:
                errors.append(
                    f"GoogleAiEdgeLiteRtAdapter.kt missing emulator-only GPU skip marker {emu} "
                    "(ADR-0015)"
                )
        avoid_body = _extract_function_body(adapter_text, "fun shouldAvoidGpuBackend(")
        if avoid_body is None or "EMULATOR_MARKERS" not in avoid_body:
            errors.append(
                "GoogleAiEdgeLiteRtAdapter.kt shouldAvoidGpuBackend() must check EMULATOR_MARKERS "
                "(ADR-0015)"
            )
        fallback_body = _extract_function_body(
            adapter_text, "private fun initializeWithBackendFallback("
        )
        if fallback_body is None:
            errors.append(
                "GoogleAiEdgeLiteRtAdapter.kt missing initializeWithBackendFallback() (ADR-0015)"
            )
        else:
            else_idx = fallback_body.find("else ->")
            default_branch = fallback_body[else_idx:] if else_idx != -1 else ""
            gpu_pos = default_branch.find("BackendStrategy.GPU")
            cpu_pos = default_branch.find("BackendStrategy.CPU_WITH_AUDIO")
            if (
                "Backend.GPU()" not in fallback_body
                or else_idx == -1
                or gpu_pos == -1
                or cpu_pos == -1
                or gpu_pos >= cpu_pos
            ):
                errors.append(
                    "GoogleAiEdgeLiteRtAdapter.kt must try BackendStrategy.GPU before CPU "
                    "fallbacks (ADR-0015)"
                )

    codec_path = (
        repo_root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/engine/"
        "LiteRtBilingualPromptCodec.kt"
    )
    if not codec_path.is_file():
        errors.append(f"Missing {codec_path.relative_to(repo_root).as_posix()} (ADR-0015)")
    else:
        codec_text = codec_path.read_text(encoding="utf-8")
        prompt_body = _extract_function_body(codec_text, "fun buildStreamingAskPrompt(")
        if prompt_body is None:
            errors.append(
                "LiteRtBilingualPromptCodec.kt missing fun buildStreamingAskPrompt( (ADR-0015)"
            )
        if "NEXT:" in codec_text:
            errors.append(
                "LiteRtBilingualPromptCodec.kt must not emit unused NEXT: prompt instructions "
                "(ADR-0015)"
            )
        meta_body = _extract_function_body(codec_text, "private fun handleMetaLine(")
        if meta_body is None:
            errors.append(
                "LiteRtBilingualPromptCodec.kt missing private fun handleMetaLine( (ADR-0015)"
            )
        else:
            card_idx = meta_body.find("MetaTag.CARD ->")
            next_idx = meta_body.find("MetaTag.NEXT ->", card_idx) if card_idx != -1 else -1
            card_branch = meta_body[card_idx:next_idx] if card_idx != -1 and next_idx != -1 else ""
            if "CardCandidatesReady(" not in card_branch:
                errors.append(
                    "LiteRtBilingualPromptCodec.kt handleMetaLine(MetaTag.CARD) must emit "
                    "CardCandidatesReady immediately (ADR-0015)"
                )
        push_body = _extract_function_body(codec_text, "fun pushChunk(")
        if push_body is None or "emitCardImmediately = true" not in push_body:
            errors.append(
                "LiteRtBilingualPromptCodec.kt pushChunk() must pass emitCardImmediately = true "
                "(ADR-0015)"
            )


def _check_adr15_mlkit_stickers(repo_root: Path, errors: list[str]) -> None:
    proc_path = (
        repo_root / "mobile/androidApp/src/main/kotlin/com/wordway/android/platform/"
        "AndroidMagicTouchStickerProcessor.kt"
    )
    if not proc_path.is_file():
        errors.append(f"Missing {proc_path.relative_to(repo_root).as_posix()} (ADR-0015)")
    else:
        proc_text = proc_path.read_text(encoding="utf-8")
        if "SubjectSegmentation.getClient(" not in proc_text:
            errors.append(
                "AndroidMagicTouchStickerProcessor.kt must wire ML Kit SubjectSegmentation "
                "(ADR-0015)"
            )
        if (
            re.search(
                r"segmentWithMlKit\s*\(.*?\)\s*\?\:\s*segmentWithMagicTouch\s*\(",
                proc_text,
                flags=re.DOTALL,
            )
            is None
        ):
            errors.append(
                "AndroidMagicTouchStickerProcessor.kt must run segmentWithMlKit() primary "
                "before segmentWithMagicTouch() fallback (ADR-0015)"
            )
        if "fun resolveForegroundConfidenceMask(" not in proc_text:
            errors.append(
                "AndroidMagicTouchStickerProcessor.kt missing resolveForegroundConfidenceMask() "
                "polarity guard (ADR-0015)"
            )
        roi_body = _extract_function_body(proc_text, "private fun runMagicTouchRoi(")
        if roi_body is None or "resolveForegroundConfidenceMask(" not in roi_body:
            errors.append(
                "AndroidMagicTouchStickerProcessor.kt runMagicTouchRoi() must call "
                "resolveForegroundConfidenceMask() (ADR-0015)"
            )
        if "initFailed" in proc_text:
            errors.append(
                "AndroidMagicTouchStickerProcessor.kt must not retain permanent initFailed latch "
                "(ADR-0015)"
            )

    catalog_path = repo_root / "mobile/gradle/libs.versions.toml"
    if not catalog_path.is_file():
        errors.append("Missing mobile/gradle/libs.versions.toml (ADR-0015)")
    elif MLKIT_SEG_DEP not in catalog_path.read_text(encoding="utf-8"):
        errors.append(f"mobile/gradle/libs.versions.toml missing {MLKIT_SEG_DEP} (ADR-0015)")

    gradle_path = repo_root / "mobile/androidApp/build.gradle.kts"
    if not gradle_path.is_file():
        errors.append("Missing mobile/androidApp/build.gradle.kts (ADR-0015)")
    else:
        gradle_text = gradle_path.read_text(encoding="utf-8")
        if MLKIT_SEG_CATALOG_ALIAS not in gradle_text:
            errors.append(
                f"mobile/androidApp/build.gradle.kts missing {MLKIT_SEG_CATALOG_ALIAS} (ADR-0015)"
            )

    manifest_path = repo_root / "mobile/androidApp/src/main/AndroidManifest.xml"
    if not manifest_path.is_file():
        errors.append("Missing mobile/androidApp/src/main/AndroidManifest.xml (ADR-0015)")
    elif "subject_segmentation" not in manifest_path.read_text(encoding="utf-8"):
        errors.append(
            "mobile/androidApp/src/main/AndroidManifest.xml missing subject_segmentation "
            "ML Kit dependency metadata (ADR-0015)"
        )

    for rel in (
        "THIRD_PARTY_NOTICE.txt",
        "mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt",
        "docs/release/third-party-licenses.md",
    ):
        doc_path = repo_root / rel
        if not doc_path.is_file():
            errors.append(f"Missing {rel} for ML Kit Subject Segmentation notice check (ADR-0015)")
        elif MLKIT_SEG_DEP not in doc_path.read_text(encoding="utf-8"):
            errors.append(f"{rel} missing Android ML Kit attribution {MLKIT_SEG_DEP} (ADR-0015)")

    ios_notice = repo_root / "mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt"
    if not ios_notice.is_file():
        errors.append("Missing mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt (ADR-0015)")
    elif MLKIT_SEG_DEP in ios_notice.read_text(encoding="utf-8"):
        errors.append(
            f"iOS THIRD_PARTY_NOTICE.txt must not leak Android-only {MLKIT_SEG_DEP} (ADR-0015)"
        )


def _check_adr15_tts_and_copy(repo_root: Path, errors: list[str]) -> None:
    scan_roots: tuple[tuple[Path, str, str], ...] = (
        (repo_root / "mobile/androidApp/src/main", "*.kt", "mobile/androidApp/src/main"),
        (repo_root / "mobile/iosApp/WordwayApp", "*.swift", "mobile/iosApp/WordwayApp"),
    )
    for base_dir, pattern, label in scan_roots:
        if not base_dir.is_dir():
            errors.append(f"Missing mobile source directory for ADR-0015 check: {label}")
            continue
        src_files = sorted(path for path in base_dir.rglob(pattern) if path.is_file())
        if not src_files:
            errors.append(f"Mobile source directory contains 0 {pattern} files: {label}")
            continue
        for src_path in src_files:
            rel_path = src_path.relative_to(repo_root).as_posix()
            src_text = src_path.read_text(encoding="utf-8")
            for token in FORBIDDEN_TTS_SPEED_TOKENS:
                if token in src_text:
                    errors.append(
                        f"{rel_path} must not contain removed TTS speed control token: "
                        f"{token} (ADR-0015)"
                    )
            for jargon in FORBIDDEN_JARGON_COPY:
                if jargon in src_text:
                    errors.append(
                        f"{rel_path} must not contain removed verbose/jargon copy: "
                        f"{jargon} (ADR-0015)"
                    )

    ask_session_kt = (
        repo_root / "mobile/shared/src/commonMain/kotlin/com/wordway/shared/core/ask/AskSession.kt"
    )
    if not ask_session_kt.is_file():
        errors.append(f"Missing {ask_session_kt.relative_to(repo_root).as_posix()} (ADR-0015)")
    else:
        ask_text = ask_session_kt.read_text(encoding="utf-8")
        for jargon in FORBIDDEN_JARGON_COPY:
            if jargon in ask_text:
                errors.append(
                    f"AskSession.kt must not contain removed verbose/jargon copy: "
                    f"{jargon} (ADR-0015)"
                )

    settings_kt = (
        repo_root
        / "mobile/androidApp/src/main/kotlin/com/wordway/android/ui/PacksAndSettingsScreen.kt"
    )
    if not settings_kt.is_file():
        errors.append(f"Missing {settings_kt.relative_to(repo_root).as_posix()} (ADR-0015)")
    elif "setTtsAutoPlay(" not in settings_kt.read_text(encoding="utf-8"):
        errors.append("PacksAndSettingsScreen.kt must wire setTtsAutoPlay( (ADR-0015)")

    tabs_swift = repo_root / "mobile/iosApp/WordwayApp/WordwayTabsView.swift"
    if not tabs_swift.is_file():
        errors.append(f"Missing {tabs_swift.relative_to(repo_root).as_posix()} (ADR-0015)")
    else:
        settings_blk = _extract_brace_block(
            tabs_swift.read_text(encoding="utf-8"), "struct PacksSettingsTabView"
        )
        if settings_blk is None or "setTtsAutoPlay(" not in settings_blk:
            errors.append(
                "WordwayTabsView.swift PacksSettingsTabView must wire setTtsAutoPlay( (ADR-0015)"
            )

    mig_7 = repo_root / "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/7.sqm"
    if not mig_7.is_file():
        errors.append(
            "Missing SQLDelight TTS rate reset migration: "
            "mobile/shared/src/commonMain/sqldelight/com/wordway/shared/db/7.sqm (ADR-0015)"
        )
    else:
        sql_7 = mig_7.read_text(encoding="utf-8")
        if (
            re.search(
                r"\bUPDATE\s+learner_profile\s+SET\s+tts_speech_rate\s*=\s*1(?:\.0+)?\b",
                sql_7,
                flags=re.IGNORECASE,
            )
            is None
        ):
            errors.append(
                "SQLDelight 7.sqm must reset tts_speech_rate = 1.0 on learner_profile (ADR-0015)"
            )


def verify_adr0015_parity(repo_root: Path = REPO_ROOT) -> list[str]:
    """Verify Spec #117 (ADR-0015) GPU restore, ML Kit stickers, 1.0x TTS & concise UX."""
    errors: list[str] = []
    _check_adr15_gpu_and_prompt(repo_root, errors)
    _check_adr15_mlkit_stickers(repo_root, errors)
    _check_adr15_tts_and_copy(repo_root, errors)
    return errors


def verify_all(repo_root: Path = REPO_ROOT) -> list[str]:
    return [
        *verify_privacy_manifest(repo_root),
        *verify_dockerignore(repo_root),
        *verify_docker_hygiene(repo_root),
        *verify_deployables(repo_root),
        *verify_third_party_notice_parity(repo_root),
        *verify_release_docs(repo_root),
        *verify_ios_store_metadata(repo_root),
        *verify_moments_native_auth(repo_root),
        *verify_guided_ux_and_audio_parity(repo_root),
        *verify_onnx_speech_compliance(repo_root),
        *verify_hf_audio_ux_parity(repo_root),
        *verify_unified_ux_parity(repo_root),
        *verify_adr0014_parity(repo_root),
        *verify_adr0015_parity(repo_root),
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
