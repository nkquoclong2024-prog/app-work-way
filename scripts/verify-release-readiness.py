#!/usr/bin/env python3
"""Verify Wordway v1.0 release artifacts (PrivacyInfo.xcprivacy, Docker, compose, docs)."""

from __future__ import annotations

import plistlib
import re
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


def verify_third_party_notice_parity(repo_root: Path = REPO_ROOT) -> list[str]:
    errors: list[str] = []
    contents: dict[str, bytes] = {}
    for rel in THIRD_PARTY_NOTICE_PATHS:
        path = repo_root / rel
        if not path.is_file() or path.stat().st_size == 0:
            errors.append(f"Missing or empty third-party notice file: {rel}")
            continue
        contents[rel] = path.read_bytes()

    root_bytes = contents.get("THIRD_PARTY_NOTICE.txt")
    if root_bytes is not None:
        for rel, data in contents.items():
            if rel != "THIRD_PARTY_NOTICE.txt" and data != root_bytes:
                errors.append(
                    f"THIRD_PARTY_NOTICE.txt byte mismatch: {rel} differs from root THIRD_PARTY_NOTICE.txt"
                )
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


def verify_all(repo_root: Path = REPO_ROOT) -> list[str]:
    return [
        *verify_privacy_manifest(repo_root),
        *verify_dockerignore(repo_root),
        *verify_docker_hygiene(repo_root),
        *verify_deployables(repo_root),
        *verify_third_party_notice_parity(repo_root),
        *verify_release_docs(repo_root),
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
