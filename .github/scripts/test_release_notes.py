#!/usr/bin/env python3
"""Unit tests for .github/scripts/release_notes.py."""

from __future__ import annotations

import io
import pathlib
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parent
REPO_ROOT = SCRIPTS_DIR.parent.parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import release_notes  # noqa: E402


SAMPLE_GRADLE = """
android {
    defaultConfig {
        // versionName = "9.9.9"
        versionCode = 11
        versionName = "0.2.0-beta"
    }
}
"""

SAMPLE_CHANGELOG = """# Changelog

## [Unreleased]

## [0.2.0-beta] - 2026-12-30

### English

- Added feature A.

### 繁體中文

- 新增功能 A。

## [0.2.0] - 2026-12-29

- Stable release item.
"""


class ReleaseNotesTest(unittest.TestCase):
    def _write_pair(
        self, tmp: str, gradle_text: str, changelog_text: str
    ) -> tuple[pathlib.Path, pathlib.Path]:
        root = pathlib.Path(tmp)
        gradle = root / "build.gradle.kts"
        changelog = root / "CHANGELOG.md"
        gradle.write_text(gradle_text, encoding="utf-8")
        changelog.write_text(changelog_text, encoding="utf-8")
        return gradle, changelog

    def test_valid_beta_tag_and_prerelease(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            gradle, changelog = self._write_pair(tmp, SAMPLE_GRADLE, SAMPLE_CHANGELOG)
            info = release_notes.run_release_check(gradle, changelog, tag="v0.2.0-beta")
            self.assertEqual(info.version, "0.2.0-beta")
            self.assertEqual(info.version_code, 11)
            self.assertTrue(info.prerelease)
            self.assertIn("### English", info.notes)
            self.assertIn("### 繁體中文", info.notes)
            self.assertNotIn("Stable release item", info.notes)

    def test_valid_stable_tag_not_prerelease(self) -> None:
        gradle_text = SAMPLE_GRADLE.replace('"0.2.0-beta"', '"1.2.3"')
        changelog_text = "# Changelog\n\n## [1.2.3] - 2026-12-30\n\n- Stable.\n"
        with tempfile.TemporaryDirectory() as tmp:
            gradle, changelog = self._write_pair(tmp, gradle_text, changelog_text)
            info = release_notes.run_release_check(gradle, changelog, tag="v1.2.3")
            self.assertEqual(info.version, "1.2.3")
            self.assertFalse(info.prerelease)
            self.assertIn("- Stable.", info.notes)

    def test_tag_mismatch_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            gradle, changelog = self._write_pair(tmp, SAMPLE_GRADLE, SAMPLE_CHANGELOG)
            with self.assertRaises(release_notes.ValidationError):
                release_notes.run_release_check(gradle, changelog, tag="v0.2.0")

    def test_invalid_tags_rejected(self) -> None:
        for bad_tag in (
            "0.2.0-beta",
            "v0.2",
            "v01.2.3",
            "v0.2.0-beta!",
            "v",
            "v1.2.3/extra",
            "release-1.0.0",
        ):
            with self.subTest(tag=bad_tag):
                with self.assertRaises(release_notes.ValidationError):
                    release_notes.validate_tag(bad_tag)

    def test_adjacent_version_prefixes_do_not_cross_match(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            # Only 0.2.0 exists in changelog; requesting 0.2.0-beta must fail.
            changelog_only_stable = "# Changelog\n\n## [0.2.0] - 2026-12-30\n\n- Stable.\n"
            gradle, changelog = self._write_pair(tmp, SAMPLE_GRADLE, changelog_only_stable)
            with self.assertRaises(release_notes.ValidationError):
                release_notes.run_release_check(gradle, changelog, tag="v0.2.0-beta")

            # Only 0.2.0-beta exists in changelog; requesting 0.2.0 must fail.
            gradle_stable = SAMPLE_GRADLE.replace('"0.2.0-beta"', '"0.2.0"')
            changelog_only_beta = (
                "# Changelog\n\n## [0.2.0-beta] - 2026-12-30\n\n### English\n- A\n\n### 繁體中文\n- B\n"
            )
            gradle2, changelog2 = self._write_pair(tmp, gradle_stable, changelog_only_beta)
            with self.assertRaises(release_notes.ValidationError):
                release_notes.run_release_check(gradle2, changelog2, tag="v0.2.0")

    def test_missing_or_empty_section_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            empty_section = "# Changelog\n\n## [0.2.0-beta] - 2026-12-30\n\n   \n## [0.1.0]\n\n- Old.\n"
            gradle, changelog = self._write_pair(tmp, SAMPLE_GRADLE, empty_section)
            with self.assertRaises(release_notes.ValidationError):
                release_notes.run_release_check(gradle, changelog)

    def test_duplicate_section_fails(self) -> None:
        dup = SAMPLE_CHANGELOG + "\n## [0.2.0-beta] - 2026-12-31\n\n- Duplicate.\n"
        with tempfile.TemporaryDirectory() as tmp:
            gradle, changelog = self._write_pair(tmp, SAMPLE_GRADLE, dup)
            with self.assertRaises(release_notes.ValidationError):
                release_notes.run_release_check(gradle, changelog)

    def test_020_beta_requires_both_languages(self) -> None:
        en_only = "# Changelog\n\n## [0.2.0-beta] - 2026-12-30\n\n### English\n\n- Only EN.\n"
        with tempfile.TemporaryDirectory() as tmp:
            gradle, changelog = self._write_pair(tmp, SAMPLE_GRADLE, en_only)
            with self.assertRaises(release_notes.ValidationError):
                release_notes.run_release_check(gradle, changelog)

    def test_cli_outputs_files_and_error_exit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            gradle, changelog = self._write_pair(tmp, SAMPLE_GRADLE, SAMPLE_CHANGELOG)
            notes_out = pathlib.Path(tmp) / "notes.md"
            gh_out = pathlib.Path(tmp) / "gh_output.txt"
            stdout = io.StringIO()
            stderr = io.StringIO()
            with redirect_stdout(stdout), redirect_stderr(stderr):
                rc = release_notes.main(
                    [
                        "--gradle",
                        str(gradle),
                        "--changelog",
                        str(changelog),
                        "--tag",
                        "v0.2.0-beta",
                        "--output",
                        str(notes_out),
                        "--github-output",
                        str(gh_out),
                    ]
                )
            self.assertEqual(rc, 0)
            self.assertIn("Added feature A.", notes_out.read_text(encoding="utf-8"))
            gh_text = gh_out.read_text(encoding="utf-8")
            self.assertIn("version=0.2.0-beta\n", gh_text)
            self.assertIn("version_code=11\n", gh_text)
            self.assertIn("prerelease=true\n", gh_text)

            err_buf = io.StringIO()
            with redirect_stderr(err_buf):
                bad_rc = release_notes.main(
                    [
                        "--gradle",
                        str(gradle),
                        "--changelog",
                        str(changelog),
                        "--tag",
                        "v9.9.9",
                    ]
                )
            self.assertNotEqual(bad_rc, 0)
            self.assertIn("ERROR:", err_buf.getvalue())

    def test_actual_repo_files_are_consistent(self) -> None:
        gradle = REPO_ROOT / "app" / "build.gradle.kts"
        changelog = REPO_ROOT / "CHANGELOG.md"
        info = release_notes.run_release_check(gradle, changelog)
        self.assertEqual(info.version, "0.2.0-beta")
        self.assertEqual(info.version_code, 11)
        self.assertTrue(info.prerelease)
        self.assertIn("### English", info.notes)
        self.assertIn("### 繁體中文", info.notes)


if __name__ == "__main__":
    unittest.main()
