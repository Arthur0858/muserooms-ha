#!/usr/bin/env python3
"""Unit tests for .github/scripts/publish_release.py using a fake gh CLI."""

from __future__ import annotations

import hashlib
import io
import json
import os
import pathlib
import stat
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from typing import Any

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import publish_release  # noqa: E402


FAKE_GH_SCRIPT = """#!/usr/bin/env python3
import fnmatch
import json
import os
import pathlib
import shutil
import sys

state_path = pathlib.Path(os.environ["FAKE_GH_STATE"])
remote_dir = pathlib.Path(os.environ["FAKE_GH_REMOTE_DIR"])
state = json.loads(state_path.read_text(encoding="utf-8"))
args = sys.argv[1:]
state.setdefault("calls", []).append(args)


def save():
    state_path.write_text(json.dumps(state), encoding="utf-8")


if len(args) >= 3 and args[0] == "api" and args[1] == "-i":
    save()
    api_cfg = state.get("api", {})
    status = api_cfg.get("status")
    rc = api_cfg.get("returncode", 0)
    stderr = api_cfg.get("stderr", "")
    if stderr:
        sys.stderr.write(stderr)
    if status is None:
        sys.exit(rc if rc != 0 else 1)
    if status == 404:
        sys.stdout.write(
            'HTTP/2.0 404 Not Found\\r\\n'
            'Content-Type: application/json\\r\\n\\r\\n'
            '{"message": "Not Found"}\\n'
        )
        sys.exit(1)
    if status != 200:
        sys.stdout.write(
            f'HTTP/2.0 {status} Error\\r\\n'
            'Content-Type: application/json\\r\\n\\r\\n'
            '{"message": "API error"}\\n'
        )
        sys.exit(1)
    release = state["release"]
    sys.stdout.write(
        'HTTP/2.0 200 OK\\r\\n'
        'Content-Type: application/json\\r\\n\\r\\n'
        + json.dumps(release)
    )
    sys.exit(0)

if len(args) >= 2 and args[0] == "release":
    sub = args[1]
    if sub == "create":
        if state.get("fail_create"):
            save()
            sys.stderr.write("create failed\\n")
            sys.exit(1)
        tag = args[2]
        title = None
        body = ""
        prerelease = False
        files = []
        i = 3
        while i < len(args):
            a = args[i]
            if a == "--repo":
                i += 2
            elif a == "--title":
                title = args[i + 1]
                i += 2
            elif a == "--notes-file":
                body = pathlib.Path(args[i + 1]).read_text(encoding="utf-8")
                i += 2
            elif a == "--prerelease":
                prerelease = True
                i += 1
            else:
                files.append(pathlib.Path(a))
                i += 1
        assets = []
        for f in files:
            shutil.copy2(f, remote_dir / f.name)
            assets.append({"name": f.name})
        state["release"] = {
            "tag_name": tag,
            "name": title,
            "body": body,
            "prerelease": prerelease,
            "assets": assets,
        }
        save()
        sys.exit(0)

    if sub == "edit":
        release = state["release"]
        i = 3
        while i < len(args):
            a = args[i]
            if a == "--repo":
                i += 2
            elif a == "--title":
                release["name"] = args[i + 1]
                i += 2
            elif a == "--notes-file":
                release["body"] = pathlib.Path(args[i + 1]).read_text(encoding="utf-8")
                i += 2
            elif a == "--prerelease":
                release["prerelease"] = True
                i += 1
            elif a == "--prerelease=false":
                release["prerelease"] = False
                i += 1
            else:
                i += 1
        save()
        sys.exit(0)

    if sub == "upload":
        if state.get("fail_upload"):
            save()
            sys.stderr.write("upload failed\\n")
            sys.exit(1)
        clobber = False
        files = []
        i = 3
        while i < len(args):
            a = args[i]
            if a == "--repo":
                i += 2
            elif a == "--clobber":
                clobber = True
                i += 1
            else:
                files.append(pathlib.Path(a))
                i += 1
        release = state["release"]
        existing_names = {a["name"] for a in release.get("assets", [])}
        for f in files:
            if f.name in existing_names and not clobber:
                save()
                sys.stderr.write(f"asset already exists: {f.name}\\n")
                sys.exit(1)
            shutil.copy2(f, remote_dir / f.name)
            if f.name not in existing_names:
                release.setdefault("assets", []).append({"name": f.name})
                existing_names.add(f.name)
        save()
        sys.exit(0)

    if sub == "download":
        out_dir = None
        patterns = []
        i = 3
        while i < len(args):
            a = args[i]
            if a == "--repo":
                i += 2
            elif a == "--dir":
                out_dir = pathlib.Path(args[i + 1])
                i += 2
            elif a == "--pattern":
                patterns.append(args[i + 1])
                i += 2
            else:
                i += 1
        assert out_dir is not None
        out_dir.mkdir(parents=True, exist_ok=True)
        for asset in state["release"].get("assets", []):
            name = asset["name"]
            if not patterns or any(fnmatch.fnmatch(name, pat) for pat in patterns):
                shutil.copy2(remote_dir / name, out_dir / name)
        save()
        sys.exit(0)

save()
sys.stderr.write(f"unexpected fake gh args: {args}\\n")
sys.exit(2)
"""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class PublishReleaseTest(unittest.TestCase):
    def _setup_env(
        self,
        tmp: str,
        *,
        state: dict[str, Any],
        local_files: dict[str, bytes],
        remote_files: dict[str, bytes] | None = None,
        notes_text: str = "CI generated release notes\n",
    ) -> tuple[pathlib.Path, pathlib.Path, pathlib.Path, pathlib.Path, pathlib.Path]:
        root = pathlib.Path(tmp)
        fake_gh = root / "gh"
        fake_gh.write_text(FAKE_GH_SCRIPT, encoding="utf-8")
        fake_gh.chmod(fake_gh.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

        state_path = root / "state.json"
        state_path.write_text(json.dumps(state), encoding="utf-8")

        remote_dir = root / "remote"
        remote_dir.mkdir()
        for name, content in (remote_files or {}).items():
            (remote_dir / name).write_bytes(content)

        assets_dir = root / "assets"
        assets_dir.mkdir()
        for name, content in local_files.items():
            (assets_dir / name).write_bytes(content)

        notes_file = root / "release-notes.md"
        notes_file.write_text(notes_text, encoding="utf-8")

        os.environ["FAKE_GH_STATE"] = str(state_path)
        os.environ["FAKE_GH_REMOTE_DIR"] = str(remote_dir)
        return fake_gh, state_path, remote_dir, assets_dir, notes_file

    def tearDown(self) -> None:
        os.environ.pop("FAKE_GH_STATE", None)
        os.environ.pop("FAKE_GH_REMOTE_DIR", None)

    def _run_main(
        self,
        fake_gh: pathlib.Path,
        assets_dir: pathlib.Path,
        notes_file: pathlib.Path,
        *,
        tag: str = "v0.2.0-beta",
        prerelease: str = "true",
    ) -> tuple[int, str, str]:
        stdout = io.StringIO()
        stderr = io.StringIO()
        with redirect_stdout(stdout), redirect_stderr(stderr):
            rc = publish_release.main(
                [
                    "--repo",
                    "example/muserooms-ha",
                    "--tag",
                    tag,
                    "--assets-dir",
                    str(assets_dir),
                    "--notes-file",
                    str(notes_file),
                    "--prerelease",
                    prerelease,
                    "--gh-bin",
                    str(fake_gh),
                ]
            )
        return rc, stdout.getvalue(), stderr.getvalue()

    def test_existing_release_preserves_verified_apk_title_notes_and_updates_sha256sums(
        self,
    ) -> None:
        verified_apk = b"verified-local-debug-apk-bytes"
        ci_apk = b"ci-rebuilt-debug-apk-bytes"
        state = {
            "api": {"status": 200},
            "release": {
                "tag_name": "v0.2.0-beta",
                "name": "Custom Verified Title",
                "body": "Maintainer curated notes",
                "prerelease": True,
                "assets": [{"name": "muserooms-ha-v0.2.0-beta-debug.apk"}],
            },
        }
        with tempfile.TemporaryDirectory() as tmp:
            fake_gh, state_path, remote_dir, assets_dir, notes_file = self._setup_env(
                tmp,
                state=state,
                local_files={"muserooms-ha-v0.2.0-beta-debug.apk": ci_apk},
                remote_files={"muserooms-ha-v0.2.0-beta-debug.apk": verified_apk},
            )
            rc, _out, err = self._run_main(fake_gh, assets_dir, notes_file)
            self.assertEqual(rc, 0, msg=err)

            final_state = json.loads(state_path.read_text(encoding="utf-8"))
            self.assertEqual(final_state["release"]["name"], "Custom Verified Title")
            self.assertEqual(final_state["release"]["body"], "Maintainer curated notes")
            self.assertTrue(final_state["release"]["prerelease"])

            # Verified APK must not be overwritten.
            self.assertEqual(
                (remote_dir / "muserooms-ha-v0.2.0-beta-debug.apk").read_bytes(),
                verified_apk,
            )

            # SHA256SUMS must reflect the verified APK on the release, not CI's APK.
            expected_sums = (
                f"{sha256_bytes(verified_apk)}  muserooms-ha-v0.2.0-beta-debug.apk\n"
            )
            self.assertEqual(
                (remote_dir / "SHA256SUMS").read_text(encoding="utf-8"),
                expected_sums,
            )

            # No edit call was needed since notes are non-empty and prerelease matches.
            edit_calls = [c for c in final_state["calls"] if c[:2] == ["release", "edit"]]
            self.assertEqual(edit_calls, [])

    def test_existing_release_uploads_only_missing_apk_and_combines_sha256sums(
        self,
    ) -> None:
        verified_debug = b"verified-debug-apk"
        ci_debug = b"ci-debug-apk"
        ci_release = b"ci-signed-release-apk"
        state = {
            "api": {"status": 200},
            "release": {
                "tag_name": "v0.2.0-beta",
                "name": "Verified Beta",
                "body": "Existing notes",
                "prerelease": True,
                "assets": [
                    {"name": "muserooms-ha-v0.2.0-beta-debug.apk"},
                    {"name": "SHA256SUMS"},
                ],
            },
        }
        with tempfile.TemporaryDirectory() as tmp:
            fake_gh, state_path, remote_dir, assets_dir, notes_file = self._setup_env(
                tmp,
                state=state,
                local_files={
                    "muserooms-ha-v0.2.0-beta-debug.apk": ci_debug,
                    "muserooms-ha-v0.2.0-beta.apk": ci_release,
                },
                remote_files={
                    "muserooms-ha-v0.2.0-beta-debug.apk": verified_debug,
                    "SHA256SUMS": b"stale-checksums\n",
                },
            )
            rc, _out, err = self._run_main(fake_gh, assets_dir, notes_file)
            self.assertEqual(rc, 0, msg=err)

            # Debug APK preserved, release APK added.
            self.assertEqual(
                (remote_dir / "muserooms-ha-v0.2.0-beta-debug.apk").read_bytes(),
                verified_debug,
            )
            self.assertEqual(
                (remote_dir / "muserooms-ha-v0.2.0-beta.apk").read_bytes(),
                ci_release,
            )

            expected_sums = (
                f"{sha256_bytes(verified_debug)}  muserooms-ha-v0.2.0-beta-debug.apk\n"
                f"{sha256_bytes(ci_release)}  muserooms-ha-v0.2.0-beta.apk\n"
            )
            self.assertEqual(
                (remote_dir / "SHA256SUMS").read_text(encoding="utf-8"),
                expected_sums,
            )

            # Ensure the missing APK upload did NOT use --clobber.
            final_state = json.loads(state_path.read_text(encoding="utf-8"))
            upload_calls = [
                c for c in final_state["calls"] if c[:2] == ["release", "upload"]
            ]
            self.assertEqual(len(upload_calls), 2)
            self.assertNotIn("--clobber", upload_calls[0])
            self.assertIn("--clobber", upload_calls[1])

    def test_existing_release_empty_notes_filled_and_prerelease_fixed_preserving_title(
        self,
    ) -> None:
        verified_debug = b"verified-debug"
        state = {
            "api": {"status": 200},
            "release": {
                "tag_name": "v0.2.0-beta",
                "name": "Keep This Title",
                "body": "   \n  ",
                "prerelease": False,
                "assets": [{"name": "muserooms-ha-v0.2.0-beta-debug.apk"}],
            },
        }
        with tempfile.TemporaryDirectory() as tmp:
            fake_gh, state_path, _remote_dir, assets_dir, notes_file = self._setup_env(
                tmp,
                state=state,
                local_files={"muserooms-ha-v0.2.0-beta-debug.apk": b"ci-debug"},
                remote_files={"muserooms-ha-v0.2.0-beta-debug.apk": verified_debug},
                notes_text="Backfilled changelog notes\n",
            )
            rc, _out, err = self._run_main(
                fake_gh, assets_dir, notes_file, prerelease="true"
            )
            self.assertEqual(rc, 0, msg=err)

            final_state = json.loads(state_path.read_text(encoding="utf-8"))
            self.assertEqual(final_state["release"]["name"], "Keep This Title")
            self.assertEqual(
                final_state["release"]["body"], "Backfilled changelog notes\n"
            )
            self.assertTrue(final_state["release"]["prerelease"])

            edit_calls = [c for c in final_state["calls"] if c[:2] == ["release", "edit"]]
            self.assertEqual(len(edit_calls), 1)
            self.assertNotIn("--title", edit_calls[0])
            self.assertIn("--notes-file", edit_calls[0])
            self.assertIn("--prerelease", edit_calls[0])

    def test_existing_release_preserves_notes_when_only_prerelease_needs_fix(
        self,
    ) -> None:
        verified_debug = b"verified-stable-debug"
        state = {
            "api": {"status": 200},
            "release": {
                "tag_name": "v1.0.0",
                "name": "Stable 1.0.0",
                "body": "Handwritten stable notes",
                "prerelease": True,
                "assets": [{"name": "muserooms-ha-v1.0.0-debug.apk"}],
            },
        }
        with tempfile.TemporaryDirectory() as tmp:
            fake_gh, state_path, _remote_dir, assets_dir, notes_file = self._setup_env(
                tmp,
                state=state,
                local_files={"muserooms-ha-v1.0.0-debug.apk": b"ci-debug"},
                remote_files={"muserooms-ha-v1.0.0-debug.apk": verified_debug},
            )
            rc, _out, err = self._run_main(
                fake_gh, assets_dir, notes_file, tag="v1.0.0", prerelease="false"
            )
            self.assertEqual(rc, 0, msg=err)

            final_state = json.loads(state_path.read_text(encoding="utf-8"))
            self.assertEqual(final_state["release"]["name"], "Stable 1.0.0")
            self.assertEqual(final_state["release"]["body"], "Handwritten stable notes")
            self.assertFalse(final_state["release"]["prerelease"])

            edit_calls = [c for c in final_state["calls"] if c[:2] == ["release", "edit"]]
            self.assertEqual(len(edit_calls), 1)
            self.assertNotIn("--title", edit_calls[0])
            self.assertNotIn("--notes-file", edit_calls[0])
            self.assertIn("--prerelease=false", edit_calls[0])

    def test_missing_release_404_creates_new_release(self) -> None:
        ci_debug = b"ci-debug-new"
        ci_release = b"ci-release-new"
        for prerelease_str, expected_flag in (("true", True), ("false", False)):
            with self.subTest(prerelease=prerelease_str):
                state = {"api": {"status": 404}}
                with tempfile.TemporaryDirectory() as tmp:
                    (
                        fake_gh,
                        state_path,
                        remote_dir,
                        assets_dir,
                        notes_file,
                    ) = self._setup_env(
                        tmp,
                        state=state,
                        local_files={
                            "muserooms-ha-v0.2.0-beta-debug.apk": ci_debug,
                            "muserooms-ha-v0.2.0-beta.apk": ci_release,
                        },
                        notes_text="Fresh release notes\n",
                    )
                    rc, _out, err = self._run_main(
                        fake_gh, assets_dir, notes_file, prerelease=prerelease_str
                    )
                    self.assertEqual(rc, 0, msg=err)

                    final_state = json.loads(state_path.read_text(encoding="utf-8"))
                    self.assertEqual(final_state["release"]["name"], "v0.2.0-beta")
                    self.assertEqual(
                        final_state["release"]["body"], "Fresh release notes\n"
                    )
                    self.assertEqual(
                        final_state["release"]["prerelease"], expected_flag
                    )
                    expected_sums = (
                        f"{sha256_bytes(ci_debug)}  muserooms-ha-v0.2.0-beta-debug.apk\n"
                        f"{sha256_bytes(ci_release)}  muserooms-ha-v0.2.0-beta.apk\n"
                    )
                    self.assertEqual(
                        (remote_dir / "SHA256SUMS").read_text(encoding="utf-8"),
                        expected_sums,
                    )

    def test_api_non_404_and_network_errors_fail_without_creating_release(
        self,
    ) -> None:
        cases = [
            ("forbidden_403", {"status": 403, "stderr": "HTTP 403 Forbidden\n"}),
            ("server_500", {"status": 500, "stderr": "HTTP 500 Internal Server Error\n"}),
            ("network_error", {"status": None, "returncode": 1, "stderr": "dial tcp: lookup api.github.com: no such host\n"}),
        ]
        for label, api_cfg in cases:
            with self.subTest(case=label):
                state = {"api": api_cfg}
                with tempfile.TemporaryDirectory() as tmp:
                    (
                        fake_gh,
                        state_path,
                        _remote_dir,
                        assets_dir,
                        notes_file,
                    ) = self._setup_env(
                        tmp,
                        state=state,
                        local_files={"muserooms-ha-v0.2.0-beta-debug.apk": b"ci-debug"},
                    )
                    rc, _out, err = self._run_main(fake_gh, assets_dir, notes_file)
                    self.assertNotEqual(rc, 0)
                    self.assertIn("ERROR:", err)

                    final_state = json.loads(state_path.read_text(encoding="utf-8"))
                    create_calls = [
                        c for c in final_state["calls"] if c[:2] == ["release", "create"]
                    ]
                    self.assertEqual(create_calls, [])

    def test_upload_error_is_not_swallowed(self) -> None:
        state = {
            "api": {"status": 200},
            "fail_upload": True,
            "release": {
                "tag_name": "v0.2.0-beta",
                "name": "Existing",
                "body": "Notes",
                "prerelease": True,
                "assets": [{"name": "muserooms-ha-v0.2.0-beta-debug.apk"}],
            },
        }
        with tempfile.TemporaryDirectory() as tmp:
            fake_gh, _state_path, _remote_dir, assets_dir, notes_file = self._setup_env(
                tmp,
                state=state,
                local_files={
                    "muserooms-ha-v0.2.0-beta-debug.apk": b"ci-debug",
                    "muserooms-ha-v0.2.0-beta.apk": b"ci-release",
                },
                remote_files={"muserooms-ha-v0.2.0-beta-debug.apk": b"verified-debug"},
            )
            rc, _out, err = self._run_main(fake_gh, assets_dir, notes_file)
            self.assertNotEqual(rc, 0)
            self.assertIn("ERROR:", err)


if __name__ == "__main__":
    unittest.main()
