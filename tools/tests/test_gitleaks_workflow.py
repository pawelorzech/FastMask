"""Regression tests for .github/workflows/gitleaks.yml security gates."""

from __future__ import annotations

import hashlib
import io
import os
from pathlib import Path
import platform
import re
import stat
import subprocess
import tarfile
import tempfile
import textwrap
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
WORKFLOW_PATH = REPO_ROOT / ".github" / "workflows" / "gitleaks.yml"


def _extract_gitleaks_version(workflow_text: str) -> str:
    match = re.search(r'^\s*GITLEAKS_VERSION:\s*"([^"]+)"\s*$', workflow_text, re.MULTILINE)
    if not match:
        raise AssertionError("GITLEAKS_VERSION not found in .github/workflows/gitleaks.yml")
    return match.group(1)


def _extract_step_run_script(workflow_text: str, step_name: str) -> str:
    lines = workflow_text.splitlines()
    step_header = f"- name: {step_name}"
    start_idx = None
    for idx, line in enumerate(lines):
        if line.strip() == step_header:
            start_idx = idx
            break
    if start_idx is None:
        raise AssertionError(f"Step {step_name!r} not found in {WORKFLOW_PATH}")

    run_idx = None
    for idx in range(start_idx + 1, len(lines)):
        stripped = lines[idx].strip()
        if stripped.startswith("- name:"):
            break
        if stripped == "run: |":
            run_idx = idx
            break
    if run_idx is None:
        raise AssertionError(f"Multiline 'run: |' block not found for step {step_name!r}")

    block_lines: list[str] = []
    run_indent = len(lines[run_idx]) - len(lines[run_idx].lstrip(" "))
    for line in lines[run_idx + 1 :]:
        if line.strip() == "":
            block_lines.append("")
            continue
        indent = len(line) - len(line.lstrip(" "))
        if indent <= run_indent:
            break
        block_lines.append(line)

    return textwrap.dedent("\n".join(block_lines)).strip() + "\n"


def _host_arch() -> str:
    machine = platform.machine()
    if machine in ("x86_64", "amd64"):
        return "x64"
    if machine in ("aarch64", "arm64"):
        return "arm64"
    raise unittest.SkipTest(f"Unsupported host architecture for gitleaks workflow test: {machine}")


def _make_gitleaks_tarball(dest: Path, script_body: str) -> str:
    payload = script_body.encode("utf-8")
    with tarfile.open(dest, "w:gz") as tar:
        info = tarfile.TarInfo(name="gitleaks")
        info.size = len(payload)
        info.mode = 0o755
        tar.addfile(info, io.BytesIO(payload))
    return hashlib.sha256(dest.read_bytes()).hexdigest()


def _write_executable(path: Path, body: str) -> None:
    path.write_text(body, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


def _parse_github_env(env_file: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not env_file.exists():
        return values
    for line in env_file.read_text(encoding="utf-8").splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            values[key] = value
    return values


def _git(repo: Path, *args: str) -> str:
    env = os.environ.copy()
    env.update(
        {
            "GIT_AUTHOR_NAME": "Test Author",
            "GIT_AUTHOR_EMAIL": "test@example.com",
            "GIT_COMMITTER_NAME": "Test Author",
            "GIT_COMMITTER_EMAIL": "test@example.com",
        }
    )
    return subprocess.check_output(
        ["git", *args],
        cwd=repo,
        env=env,
        text=True,
    ).strip()


class GitleaksArchiveIntegrityTest(unittest.TestCase):
    def setUp(self) -> None:
        self.workflow_text = WORKFLOW_PATH.read_text(encoding="utf-8")
        self.version = _extract_gitleaks_version(self.workflow_text)
        self.install_script = _extract_step_run_script(self.workflow_text, "Install gitleaks")
        self.run_script = _extract_step_run_script(self.workflow_text, "Run gitleaks")
        self.arch = _host_arch()
        self.tarball_name = f"gitleaks_{self.version}_linux_{self.arch}.tar.gz"

    def _run_install(
        self,
        tmp_dir: Path,
        *,
        script: str | None = None,
        curl_body: str,
    ) -> tuple[subprocess.CompletedProcess[str], Path, Path, Path]:
        home_dir = tmp_dir / "home"
        runner_temp = tmp_dir / "runner_temp"
        stub_bin = tmp_dir / "stub_bin"
        github_env = tmp_dir / "github_env"
        curl_log = tmp_dir / "curl.log"

        home_dir.mkdir(exist_ok=True)
        runner_temp.mkdir(exist_ok=True)
        stub_bin.mkdir(exist_ok=True)
        github_env.touch()

        _write_executable(stub_bin / "curl", curl_body)

        env = os.environ.copy()
        env.update(
            {
                "HOME": str(home_dir),
                "RUNNER_TEMP": str(runner_temp),
                "GITHUB_ENV": str(github_env),
                "GITLEAKS_VERSION": self.version,
                "CURL_LOG": str(curl_log),
                "PATH": f"{stub_bin}:{env.get('PATH', '')}",
            }
        )

        result = subprocess.run(
            ["bash", "-c", script if script is not None else self.install_script],
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        return result, home_dir, runner_temp, github_env

    def test_workflow_never_invokes_cached_binary_directly(self) -> None:
        self.assertNotIn("~/.cache/gitleaks/gitleaks", self.workflow_text)
        self.assertNotIn("${HOME}/.cache/gitleaks/gitleaks", self.workflow_text)
        self.assertIn("gitleaks-archive-${{ env.GITLEAKS_VERSION }}", self.workflow_text)
        self.assertIn('"$GITLEAKS_BIN"', self.run_script)

    def test_poisoned_cached_binary_reporting_expected_version_is_never_executed(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            cache_dir = tmp_dir / "home" / ".cache" / "gitleaks"
            cache_dir.mkdir(parents=True)
            executed_marker = tmp_dir / "poisoned_binary_executed"

            _write_executable(
                cache_dir / "gitleaks",
                f"#!/bin/sh\ntouch '{executed_marker}'\necho '{self.version}'\n",
            )

            curl_stub = (
                "#!/bin/sh\n"
                'printf "%s\\n" "$*" >> "$CURL_LOG"\n'
                "echo 'simulated offline curl failure' >&2\n"
                "exit 22\n"
            )
            result, _, _, github_env = self._run_install(tmp_dir, curl_body=curl_stub)

            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(
                executed_marker.exists(),
                "Install step executed unverified ~/.cache/gitleaks/gitleaks binary",
            )
            self.assertNotIn("GITLEAKS_BIN", _parse_github_env(github_env))

    def test_tampered_cached_archive_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            cache_dir = tmp_dir / "home" / ".cache" / "gitleaks"
            cache_dir.mkdir(parents=True)

            forged_tarball = tmp_dir / "forged.tar.gz"
            _make_gitleaks_tarball(forged_tarball, f"#!/bin/sh\necho '{self.version}'\n")
            cached_tarball = cache_dir / self.tarball_name
            cached_tarball.write_bytes(forged_tarball.read_bytes())

            curl_stub = (
                "#!/bin/sh\n"
                'printf "%s\\n" "$*" >> "$CURL_LOG"\n'
                "exit 99\n"
            )
            result, _, runner_temp, github_env = self._run_install(tmp_dir, curl_body=curl_stub)

            self.assertNotEqual(result.returncode, 0)
            self.assertIn("FAILED", result.stdout + result.stderr)
            self.assertFalse(
                (tmp_dir / "curl.log").exists(),
                "Tampered cached archive should fail closed immediately without invoking curl",
            )
            self.assertEqual(list(runner_temp.iterdir()), [])
            self.assertNotIn("GITLEAKS_BIN", _parse_github_env(github_env))

    def test_downloaded_archive_checksum_mismatch_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            forged_tarball = tmp_dir / "forged.tar.gz"
            _make_gitleaks_tarball(forged_tarball, f"#!/bin/sh\necho '{self.version}'\n")

            curl_stub = (
                "#!/bin/sh\n"
                'printf "%s\\n" "$*" >> "$CURL_LOG"\n'
                'out=""\n'
                'while [ "$#" -gt 0 ]; do\n'
                '  if [ "$1" = "-o" ]; then out="$2"; shift 2; else shift; fi\n'
                "done\n"
                f"cp '{forged_tarball}' \"$out\"\n"
            )
            result, home_dir, runner_temp, github_env = self._run_install(tmp_dir, curl_body=curl_stub)

            self.assertNotEqual(result.returncode, 0)
            self.assertIn("FAILED", result.stdout + result.stderr)
            self.assertFalse((home_dir / ".cache" / "gitleaks" / self.tarball_name).exists())
            self.assertEqual(list(runner_temp.iterdir()), [])
            self.assertNotIn("GITLEAKS_BIN", _parse_github_env(github_env))

    def test_valid_cold_and_warm_cache_extract_to_fresh_temp_dirs(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            valid_tarball = tmp_dir / "valid.tar.gz"
            valid_sha256 = _make_gitleaks_tarball(
                valid_tarball,
                f"#!/bin/sh\necho '{self.version} verified'\n",
            )

            script_with_fixture_hash = re.sub(
                r'EXPECTED_SHA256="[0-9a-f]{64}"',
                f'EXPECTED_SHA256="{valid_sha256}"',
                self.install_script,
            )
            curl_stub = (
                "#!/bin/sh\n"
                'printf "%s\\n" "$*" >> "$CURL_LOG"\n'
                'out=""\n'
                'while [ "$#" -gt 0 ]; do\n'
                '  if [ "$1" = "-o" ]; then out="$2"; shift 2; else shift; fi\n'
                "done\n"
                f"cp '{valid_tarball}' \"$out\"\n"
            )

            # Cold cache: downloads, verifies SHA-256, caches archive, extracts to fresh temp dir.
            first_result, home_dir, runner_temp, github_env = self._run_install(
                tmp_dir,
                script=script_with_fixture_hash,
                curl_body=curl_stub,
            )
            self.assertEqual(first_result.returncode, 0, first_result.stderr)
            self.assertTrue((tmp_dir / "curl.log").exists())

            cache_dir = home_dir / ".cache" / "gitleaks"
            first_bin = Path(_parse_github_env(github_env)["GITLEAKS_BIN"])
            self.assertTrue(first_bin.is_file())
            self.assertTrue(first_bin.is_relative_to(runner_temp))
            self.assertFalse(first_bin.is_relative_to(cache_dir))
            self.assertEqual(
                subprocess.check_output([str(first_bin), "version"], text=True).strip(),
                f"{self.version} verified",
            )

            # Warm cache: skips curl, still verifies SHA-256, extracts to a new fresh temp dir.
            (tmp_dir / "curl.log").unlink()
            github_env.write_text("", encoding="utf-8")
            second_result, _, _, second_github_env = self._run_install(
                tmp_dir,
                script=script_with_fixture_hash,
                curl_body=curl_stub,
            )
            self.assertEqual(second_result.returncode, 0, second_result.stderr)
            self.assertFalse((tmp_dir / "curl.log").exists())

            second_bin = Path(_parse_github_env(second_github_env)["GITLEAKS_BIN"])
            self.assertTrue(second_bin.is_file())
            self.assertTrue(second_bin.is_relative_to(runner_temp))
            self.assertNotEqual(second_bin, first_bin)


class ForbiddenFilenameHistoryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.workflow_text = WORKFLOW_PATH.read_text(encoding="utf-8")
        self.check_script = _extract_step_run_script(
            self.workflow_text,
            "Check forbidden secret filenames",
        )

    def _run_check(self, repo: Path, **extra_env: str) -> subprocess.CompletedProcess[str]:
        env = os.environ.copy()
        env.update(
            {
                "EVENT_NAME": "",
                "PR_BASE_SHA": "",
                "PR_HEAD_SHA": "",
                "PUSH_BEFORE_SHA": "",
                "PUSH_AFTER_SHA": "",
            }
        )
        env.update(extra_env)
        return subprocess.run(
            ["bash", "-c", self.check_script],
            cwd=repo,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def _init_repo(self, path: Path) -> str:
        _git(path, "init", "-b", "main")
        (path / "README.md").write_text("clean\n", encoding="utf-8")
        _git(path, "add", "README.md")
        _git(path, "commit", "-m", "base commit")
        return _git(path, "rev-parse", "HEAD")

    def test_fixture_forbidden_file_added_then_deleted_is_rejected_across_modes(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            repo = Path(raw_tmp)
            base_sha = self._init_repo(repo)

            # Commit 1: add a binary keystore file (not recognizable by text secret patterns)
            keystore = repo / "app" / "release.jks"
            keystore.parent.mkdir(parents=True, exist_ok=True)
            keystore.write_bytes(b"\xfe\xed\xfe\xed\x00\x00\x00\x02binary-keystore-fixture")
            _git(repo, "add", "app/release.jks")
            _git(repo, "commit", "-m", "accidentally add release keystore")

            # Commit 2: delete the keystore so the final tree at HEAD is completely clean
            _git(repo, "rm", "app/release.jks")
            _git(repo, "commit", "-m", "remove release keystore from HEAD")
            head_sha = _git(repo, "rev-parse", "HEAD")

            # Sanity check: tracked tree at HEAD has no keystore
            self.assertNotIn("release.jks", _git(repo, "ls-files"))

            # PR commit range must catch it
            pr_result = self._run_check(
                repo,
                EVENT_NAME="pull_request",
                PR_BASE_SHA=base_sha,
                PR_HEAD_SHA=head_sha,
            )
            self.assertNotEqual(pr_result.returncode, 0)
            self.assertIn("app/release.jks", pr_result.stderr)

            # Push commit range must catch it
            push_result = self._run_check(
                repo,
                EVENT_NAME="push",
                PUSH_BEFORE_SHA=base_sha,
                PUSH_AFTER_SHA=head_sha,
            )
            self.assertNotEqual(push_result.returncode, 0)
            self.assertIn("app/release.jks", push_result.stderr)

            # Scheduled / full-history sweep must catch it
            schedule_result = self._run_check(repo, EVENT_NAME="schedule")
            self.assertNotEqual(schedule_result.returncode, 0)
            self.assertIn("app/release.jks", schedule_result.stderr)

    def test_renamed_forbidden_file_later_deleted_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            repo = Path(raw_tmp)
            base_sha = self._init_repo(repo)

            src = repo / "sub dir" / "notes.txt"
            src.parent.mkdir(parents=True, exist_ok=True)
            src.write_text("placeholder\n", encoding="utf-8")
            _git(repo, "add", "sub dir/notes.txt")
            _git(repo, "commit", "-m", "add notes")

            _git(repo, "mv", "sub dir/notes.txt", "sub dir/.env.local")
            _git(repo, "commit", "-m", "rename to forbidden .env.local")

            _git(repo, "rm", "sub dir/.env.local")
            _git(repo, "commit", "-m", "delete .env.local")
            head_sha = _git(repo, "rev-parse", "HEAD")

            result = self._run_check(
                repo,
                EVENT_NAME="pull_request",
                PR_BASE_SHA=base_sha,
                PR_HEAD_SHA=head_sha,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("sub dir/.env.local", result.stderr)

    def test_invalid_commit_range_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            repo = Path(raw_tmp)
            head_sha = self._init_repo(repo)

            result = self._run_check(
                repo,
                EVENT_NAME="pull_request",
                PR_BASE_SHA="deadbeefdeadbeefdeadbeefdeadbeefdeadbeef",
                PR_HEAD_SHA=head_sha,
            )
            self.assertNotEqual(result.returncode, 0)

    def test_clean_pr_push_and_schedule_pass(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            repo = Path(raw_tmp)
            base_sha = self._init_repo(repo)

            (repo / "src.txt").write_text("hello\n", encoding="utf-8")
            _git(repo, "add", "src.txt")
            _git(repo, "commit", "-m", "clean change")
            head_sha = _git(repo, "rev-parse", "HEAD")

            for extra_env in (
                {"EVENT_NAME": "pull_request", "PR_BASE_SHA": base_sha, "PR_HEAD_SHA": head_sha},
                {"EVENT_NAME": "push", "PUSH_BEFORE_SHA": base_sha, "PUSH_AFTER_SHA": head_sha},
                {"EVENT_NAME": "schedule"},
            ):
                result = self._run_check(repo, **extra_env)
                self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
