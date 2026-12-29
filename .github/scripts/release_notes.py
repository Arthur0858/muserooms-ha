#!/usr/bin/env python3
"""Validate Android version metadata against CHANGELOG.md and extract release notes."""

from __future__ import annotations

import argparse
import pathlib
import re
import sys
from dataclasses import dataclass

SEMVER_RE = re.compile(
    r"^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)"
    r"(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?"
    r"(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$"
)
VERSION_NAME_RE = re.compile(r'^\s*versionName\s*=\s*"([^"]+)"\s*$')
VERSION_CODE_RE = re.compile(r"^\s*versionCode\s*=\s*(\d+)\s*$")
H2_VERSION_RE = re.compile(r"^## \[([^\]]+)\](?:\s.*)?$")


class ValidationError(ValueError):
    """Raised when version, tag, or changelog validation fails."""


@dataclass(frozen=True)
class GradleVersion:
    version_name: str
    version_code: int


@dataclass(frozen=True)
class ReleaseInfo:
    version: str
    version_code: int
    prerelease: bool
    notes: str


def is_valid_semver(version: str) -> bool:
    return bool(SEMVER_RE.fullmatch(version))


def is_prerelease(version: str) -> bool:
    return "-" in version


def validate_tag(tag: str) -> str:
    """Validate a v-prefixed SemVer git tag and return the stripped version string."""
    if not tag.startswith("v"):
        raise ValidationError(f"Tag must start with 'v': {tag!r}")
    version = tag[1:]
    if not is_valid_semver(version):
        raise ValidationError(f"Tag is not a valid v-prefixed SemVer: {tag!r}")
    return version


def read_gradle_version(gradle_path: pathlib.Path) -> GradleVersion:
    """Read versionName and versionCode precisely from app/build.gradle.kts."""
    if not gradle_path.is_file():
        raise ValidationError(f"Gradle build file not found: {gradle_path}")
    text = gradle_path.read_text(encoding="utf-8")
    names: list[str] = []
    codes: list[int] = []
    for raw_line in text.splitlines():
        line = raw_line.split("//", 1)[0]
        m_name = VERSION_NAME_RE.match(line)
        if m_name:
            names.append(m_name.group(1).strip())
        m_code = VERSION_CODE_RE.match(line)
        if m_code:
            codes.append(int(m_code.group(1)))
    if len(names) != 1:
        raise ValidationError(
            f"Expected exactly 1 versionName in {gradle_path}, found {len(names)}"
        )
    if len(codes) != 1:
        raise ValidationError(
            f"Expected exactly 1 versionCode in {gradle_path}, found {len(codes)}"
        )
    version_name = names[0]
    version_code = codes[0]
    if not is_valid_semver(version_name):
        raise ValidationError(
            f"versionName in {gradle_path} is not valid SemVer: {version_name!r}"
        )
    if version_code <= 0:
        raise ValidationError(
            f"versionCode in {gradle_path} must be positive: {version_code}"
        )
    return GradleVersion(version_name=version_name, version_code=version_code)


def _extract_h3_body(section_text: str, heading: str) -> str:
    """Extract the trimmed body under an exact `### <heading>` subheading."""
    lines = section_text.splitlines()
    target = f"### {heading}"
    found_idx: int | None = None
    for idx, line in enumerate(lines):
        if line.strip() == target:
            found_idx = idx
            break
    if found_idx is None:
        return ""
    body_lines: list[str] = []
    for line in lines[found_idx + 1 :]:
        if line.startswith("### ") or line.startswith("## "):
            break
        body_lines.append(line)
    return "\n".join(body_lines).strip()


def extract_changelog_section(changelog_path: pathlib.Path, version: str) -> str:
    """Extract the exact `## [<version>]` section from CHANGELOG.md."""
    if not changelog_path.is_file():
        raise ValidationError(f"Changelog file not found: {changelog_path}")
    lines = changelog_path.read_text(encoding="utf-8").splitlines()
    matches: list[int] = []
    for idx, line in enumerate(lines):
        m = H2_VERSION_RE.match(line)
        if m and m.group(1) == version:
            matches.append(idx)
    if len(matches) == 0:
        raise ValidationError(
            f"CHANGELOG.md has no exact '## [{version}]' section"
        )
    if len(matches) > 1:
        raise ValidationError(
            f"CHANGELOG.md has duplicate '## [{version}]' sections ({len(matches)} found)"
        )
    start = matches[0] + 1
    body_lines: list[str] = []
    for line in lines[start:]:
        if line.startswith("## "):
            break
        body_lines.append(line)
    notes = "\n".join(body_lines).strip()
    if not notes:
        raise ValidationError(
            f"CHANGELOG.md section '## [{version}]' is empty"
        )
    if version == "0.2.0-beta":
        if not _extract_h3_body(notes, "English"):
            raise ValidationError(
                "CHANGELOG.md section '## [0.2.0-beta]' must include a non-empty '### English' subsection"
            )
        if not _extract_h3_body(notes, "繁體中文"):
            raise ValidationError(
                "CHANGELOG.md section '## [0.2.0-beta]' must include a non-empty '### 繁體中文' subsection"
            )
    return notes


def run_release_check(
    gradle_path: pathlib.Path,
    changelog_path: pathlib.Path,
    tag: str | None = None,
) -> ReleaseInfo:
    """Validate gradle version, optional tag, and changelog alignment."""
    gradle_ver = read_gradle_version(gradle_path)
    if tag is not None and tag != "":
        tag_version = validate_tag(tag)
        if tag_version != gradle_ver.version_name:
            raise ValidationError(
                f"Tag version {tag_version!r} does not match app/build.gradle.kts "
                f"versionName {gradle_ver.version_name!r}"
            )
        version = tag_version
    else:
        version = gradle_ver.version_name

    notes = extract_changelog_section(changelog_path, version)
    return ReleaseInfo(
        version=version,
        version_code=gradle_ver.version_code,
        prerelease=is_prerelease(version),
        notes=notes,
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Validate versionName/versionCode, optional git tag, and CHANGELOG.md."
    )
    parser.add_argument(
        "--gradle",
        type=pathlib.Path,
        default=pathlib.Path("app/build.gradle.kts"),
        help="Path to app/build.gradle.kts",
    )
    parser.add_argument(
        "--changelog",
        type=pathlib.Path,
        default=pathlib.Path("CHANGELOG.md"),
        help="Path to CHANGELOG.md",
    )
    parser.add_argument(
        "--tag",
        default=None,
        help="Optional git tag (e.g. v0.2.0-beta) to match against versionName",
    )
    parser.add_argument(
        "--output",
        type=pathlib.Path,
        default=None,
        help="Optional path to write the extracted release notes",
    )
    parser.add_argument(
        "--github-output",
        type=pathlib.Path,
        default=None,
        help="Optional GITHUB_OUTPUT file to append version, version_code, and prerelease",
    )
    args = parser.parse_args(argv)

    try:
        info = run_release_check(args.gradle, args.changelog, args.tag)
    except ValidationError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    if args.output is not None:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(info.notes + "\n", encoding="utf-8")

    if args.github_output is not None:
        args.github_output.parent.mkdir(parents=True, exist_ok=True)
        prerelease_str = "true" if info.prerelease else "false"
        with args.github_output.open("a", encoding="utf-8") as fh:
            fh.write(f"version={info.version}\n")
            fh.write(f"version_code={info.version_code}\n")
            fh.write(f"prerelease={prerelease_str}\n")

    print(
        f"OK: version={info.version} versionCode={info.version_code} "
        f"prerelease={str(info.prerelease).lower()}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
