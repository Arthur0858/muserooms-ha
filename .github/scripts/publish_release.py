#!/usr/bin/env python3
"""Publish or update a GitHub Release while preserving existing verified APK assets."""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile
import urllib.parse
from typing import Any

REPO_RE = re.compile(r"^[^/\s]+/[^/\s]+$")
HTTP_STATUS_RE = re.compile(r"^HTTP/\d+(?:\.\d+)?\s+(\d{3})\b")
HEADER_BODY_SEP_RE = re.compile(r"\r?\n\r?\n")


class PublishError(RuntimeError):
    """Raised when querying, updating, or creating a GitHub Release fails."""


def parse_bool_flag(value: str) -> bool:
    normalized = value.strip().lower()
    if normalized == "true":
        return True
    if normalized == "false":
        return False
    raise PublishError(f"Expected 'true' or 'false' for --prerelease, got: {value!r}")


def parse_http_response(raw_stdout: str) -> tuple[int | None, str]:
    """Parse HTTP status code and body from `gh api -i` stdout."""
    if not raw_stdout:
        return None, ""
    sep = HEADER_BODY_SEP_RE.search(raw_stdout)
    if sep:
        header_block = raw_stdout[: sep.start()]
        body = raw_stdout[sep.end() :]
    else:
        header_block = raw_stdout
        body = ""
    lines = header_block.splitlines()
    if not lines:
        return None, body
    match = HTTP_STATUS_RE.match(lines[0])
    if not match:
        return None, raw_stdout
    return int(match.group(1)), body


def sha256_file(path: pathlib.Path) -> str:
    hasher = hashlib.sha256()
    with path.open("rb") as fh:
        while True:
            chunk = fh.read(1024 * 1024)
            if not chunk:
                break
            hasher.update(chunk)
    return hasher.hexdigest()


def write_sha256sums(apk_paths: dict[str, pathlib.Path], output_path: pathlib.Path) -> None:
    if not apk_paths:
        raise PublishError("No APK files available to generate SHA256SUMS.")
    lines = [
        f"{sha256_file(apk_paths[name])}  {name}\n"
        for name in sorted(apk_paths.keys())
    ]
    output_path.write_text("".join(lines), encoding="utf-8")


def run_gh(gh_bin: str, args: list[str], check: bool = True) -> subprocess.CompletedProcess[str]:
    cmd = [gh_bin, *args]
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if check and proc.returncode != 0:
        detail = proc.stderr.strip() or proc.stdout.strip() or f"exit code {proc.returncode}"
        raise PublishError(f"Command failed ({' '.join(cmd)}): {detail}")
    return proc


def fetch_existing_release(gh_bin: str, repo: str, tag: str) -> dict[str, Any] | None:
    """Return release JSON if tag exists, None on HTTP 404, or raise PublishError on other errors."""
    encoded_tag = urllib.parse.quote(tag, safe="")
    endpoint = f"repos/{repo}/releases/tags/{encoded_tag}"
    proc = run_gh(gh_bin, ["api", "-i", endpoint], check=False)
    status, body = parse_http_response(proc.stdout)

    if status == 404:
        return None

    if proc.returncode != 0:
        detail = proc.stderr.strip() or proc.stdout.strip() or f"exit code {proc.returncode}"
        status_note = f"HTTP {status}" if status is not None else "no HTTP response"
        raise PublishError(
            f"Failed to query release for tag {tag!r} ({status_note}): {detail}"
        )

    if status != 200:
        raise PublishError(
            f"Unexpected HTTP status {status!r} when querying release for tag {tag!r}"
        )

    try:
        data = json.loads(body)
    except json.JSONDecodeError as exc:
        raise PublishError(
            f"Failed to parse release JSON for tag {tag!r}: {exc}"
        ) from exc

    if not isinstance(data, dict):
        raise PublishError(f"Unexpected release payload type for tag {tag!r}")
    return data


def list_local_apks(assets_dir: pathlib.Path) -> dict[str, pathlib.Path]:
    if not assets_dir.is_dir():
        raise PublishError(f"Assets directory not found: {assets_dir}")
    apks = {
        p.name: p
        for p in sorted(assets_dir.iterdir(), key=lambda p: p.name)
        if p.is_file() and p.name.endswith(".apk")
    }
    if not apks:
        raise PublishError(f"No .apk files found in {assets_dir}")
    return apks


def publish_release(
    *,
    repo: str,
    tag: str,
    assets_dir: pathlib.Path,
    notes_file: pathlib.Path,
    prerelease: bool,
    gh_bin: str = "gh",
) -> None:
    if not REPO_RE.fullmatch(repo):
        raise PublishError(f"Invalid repository format (expected owner/name): {repo!r}")
    if not tag:
        raise PublishError("Tag must not be empty.")
    if not notes_file.is_file():
        raise PublishError(f"Release notes file not found: {notes_file}")

    local_apks = list_local_apks(assets_dir)
    existing = fetch_existing_release(gh_bin, repo, tag)

    if existing is None:
        sha256_path = assets_dir / "SHA256SUMS"
        write_sha256sums(local_apks, sha256_path)
        upload_files = [str(local_apks[name]) for name in sorted(local_apks.keys())]
        upload_files.append(str(sha256_path))

        cmd = [
            "release",
            "create",
            tag,
            "--repo",
            repo,
            "--title",
            tag,
            "--notes-file",
            str(notes_file),
        ]
        if prerelease:
            cmd.append("--prerelease")
        cmd.extend(upload_files)
        run_gh(gh_bin, cmd)
        print(f"Created release {tag} with {len(local_apks)} APK(s) and SHA256SUMS.")
        return

    # Existing release: preserve title, existing notes (unless empty), and existing APKs.
    existing_body = existing.get("body")
    notes_empty = not (existing_body.strip() if isinstance(existing_body, str) else "")
    existing_prerelease = bool(existing.get("prerelease"))
    prerelease_mismatch = existing_prerelease != prerelease

    if notes_empty or prerelease_mismatch:
        edit_cmd = ["release", "edit", tag, "--repo", repo]
        if notes_empty:
            edit_cmd.extend(["--notes-file", str(notes_file)])
        if prerelease:
            edit_cmd.append("--prerelease")
        else:
            edit_cmd.append("--prerelease=false")
        run_gh(gh_bin, edit_cmd)

    raw_assets = existing.get("assets")
    if raw_assets is None:
        raw_assets = []
    if not isinstance(raw_assets, list):
        raise PublishError(f"Unexpected assets payload for release {tag!r}")

    existing_asset_names = {
        asset["name"]
        for asset in raw_assets
        if isinstance(asset, dict) and isinstance(asset.get("name"), str)
    }
    existing_apk_names = sorted(
        name for name in existing_asset_names if name.endswith(".apk")
    )

    missing_apks = {
        name: path
        for name, path in local_apks.items()
        if name not in existing_asset_names
    }

    if missing_apks:
        upload_cmd = ["release", "upload", tag, "--repo", repo]
        upload_cmd.extend(
            str(missing_apks[name]) for name in sorted(missing_apks.keys())
        )
        run_gh(gh_bin, upload_cmd)

    with tempfile.TemporaryDirectory(prefix="release-sha256-") as tmp_dir:
        staging_dir = pathlib.Path(tmp_dir)
        final_apks: dict[str, pathlib.Path] = {}

        if existing_apk_names:
            dl_cmd = [
                "release",
                "download",
                tag,
                "--repo",
                repo,
                "--dir",
                str(staging_dir),
            ]
            for name in existing_apk_names:
                dl_cmd.extend(["--pattern", name])
            run_gh(gh_bin, dl_cmd)

            for name in existing_apk_names:
                downloaded = staging_dir / name
                if not downloaded.is_file():
                    raise PublishError(
                        f"Expected existing APK was not downloaded: {name}"
                    )
                final_apks[name] = downloaded

        for name, path in missing_apks.items():
            final_apks[name] = path

        sha256_path = staging_dir / "SHA256SUMS"
        write_sha256sums(final_apks, sha256_path)

        run_gh(
            gh_bin,
            [
                "release",
                "upload",
                tag,
                "--repo",
                repo,
                "--clobber",
                str(sha256_path),
            ],
        )

    print(
        f"Updated existing release {tag}: preserved {len(existing_apk_names)} APK(s), "
        f"uploaded {len(missing_apks)} missing APK(s), refreshed SHA256SUMS."
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Publish or update a GitHub Release without clobbering existing APKs."
    )
    parser.add_argument("--repo", required=True, help="Repository in owner/name format")
    parser.add_argument("--tag", required=True, help="Git tag name (e.g. v0.2.0-beta)")
    parser.add_argument(
        "--assets-dir",
        type=pathlib.Path,
        required=True,
        help="Directory containing built .apk files",
    )
    parser.add_argument(
        "--notes-file",
        type=pathlib.Path,
        required=True,
        help="Path to the prepared release notes markdown file",
    )
    parser.add_argument(
        "--prerelease",
        required=True,
        help="Whether the release should be marked as prerelease ('true' or 'false')",
    )
    parser.add_argument(
        "--gh-bin",
        default="gh",
        help="Path to the gh CLI binary (default: gh)",
    )
    args = parser.parse_args(argv)

    try:
        prerelease = parse_bool_flag(args.prerelease)
        publish_release(
            repo=args.repo,
            tag=args.tag,
            assets_dir=args.assets_dir,
            notes_file=args.notes_file,
            prerelease=prerelease,
            gh_bin=args.gh_bin,
        )
    except PublishError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
