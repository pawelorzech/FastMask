"""Regression tests verifying diagnostic actions/upload-artifact workflow policy."""

from __future__ import annotations

from pathlib import Path
import re
import tempfile
import textwrap
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS_DIR = REPO_ROOT / ".github" / "workflows"
MAX_RETENTION_DAYS = 7


def _is_release_workflow(wf: Path) -> bool:
    stem = wf.stem.lower()
    return stem in ("release", "publish") or stem.startswith(
        ("release-", "release_", "publish-", "publish_")
    )


def _strip_yaml_comment(line: str) -> str:
    in_single = False
    in_double = False
    for idx, ch in enumerate(line):
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            if idx == 0 or line[idx - 1].isspace():
                return line[:idx]
    return line


def _indent_of(line: str) -> int:
    return len(line) - len(line.lstrip(" "))


def _parse_jobs(lines: list[str]) -> list[tuple[str, list[str]]]:
    jobs: list[tuple[str, list[str]]] = []
    in_jobs = False
    job_indent = None
    cur_job_name = None
    cur_job_lines: list[str] = []

    for line in lines:
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            if cur_job_name is not None:
                cur_job_lines.append(line)
            continue
        ind = _indent_of(line)
        if not in_jobs:
            if ind == 0 and re.match(r"^jobs\s*:", _strip_yaml_comment(line)):
                in_jobs = True
            continue

        if ind == 0:
            break

        if job_indent is None:
            job_indent = ind

        if ind == job_indent:
            match = re.match(r"^([A-Za-z0-9_-]+)\s*:", _strip_yaml_comment(line).strip())
            if match:
                if cur_job_name is not None:
                    jobs.append((cur_job_name, cur_job_lines))
                cur_job_name = match.group(1)
                cur_job_lines = []
                continue

        if cur_job_name is not None:
            cur_job_lines.append(line)

    if cur_job_name is not None:
        jobs.append((cur_job_name, cur_job_lines))
    return jobs


def _parse_steps(job_lines: list[str]) -> list[list[str]]:
    steps: list[list[str]] = []
    steps_indent = None
    item_indent = None
    cur_step: list[str] = []

    for line in job_lines:
        code = _strip_yaml_comment(line)
        stripped = code.strip()
        if steps_indent is None:
            if stripped and re.match(r"^steps\s*:", stripped):
                steps_indent = _indent_of(line)
            continue

        if not stripped:
            if cur_step:
                cur_step.append(line)
            continue

        ind = _indent_of(line)
        if ind <= steps_indent:
            break

        if item_indent is None and stripped.startswith("-"):
            item_indent = ind

        if item_indent is not None and ind == item_indent and re.match(r"^-(?:\s|$)", stripped):
            if cur_step:
                steps.append(cur_step)
            cur_step = [line]
        elif cur_step:
            cur_step.append(line)

    if cur_step:
        steps.append(cur_step)
    return steps


def _normalize_step_lines(step_lines: list[str]) -> list[str]:
    if not step_lines:
        return []
    first = step_lines[0]
    match = re.match(r"^(\s*)-\s*(.*)$", first)
    if not match:
        return step_lines
    prefix_len = len(match.group(1)) + 2
    out = [" " * prefix_len + match.group(2)]
    out.extend(step_lines[1:])
    return out


def _extract_step_key(norm_lines: list[str], key: str) -> str | None:
    if not norm_lines:
        return None
    key_indent = None
    pattern = re.compile(rf"^{re.escape(key)}\s*:\s*(.+)$")
    for line in norm_lines:
        code = _strip_yaml_comment(line)
        stripped = code.strip()
        if not stripped:
            continue
        ind = _indent_of(line)
        if key_indent is None:
            key_indent = ind
        if ind == key_indent:
            match = pattern.match(stripped)
            if match:
                return match.group(1).strip().strip("'\"")
    return None


def _extract_with_key(norm_lines: list[str], key: str) -> str | None:
    key_indent = None
    in_with = False
    with_indent = None
    with_key_indent = None
    pattern = re.compile(rf"^{re.escape(key)}\s*:\s*(.+)$")
    for line in norm_lines:
        code = _strip_yaml_comment(line)
        stripped = code.strip()
        if not stripped:
            continue
        ind = _indent_of(line)
        if key_indent is None:
            key_indent = ind
        if not in_with:
            if ind == key_indent and re.match(r"^with\s*:$", stripped):
                in_with = True
                with_indent = ind
                with_key_indent = None
            continue
        if ind <= with_indent:
            in_with = False
            continue
        if with_key_indent is None:
            with_key_indent = ind
        if ind == with_key_indent:
            match = pattern.match(stripped)
            if match:
                return match.group(1).strip().strip("'\"")
    return None


def find_upload_artifact_policy_violations(
    workflows_dir: Path,
) -> tuple[list[str], list[str]]:
    """Return (matched_jobs, violations) for diagnostic upload-artifact steps."""
    workflow_files = sorted(
        p for p in workflows_dir.iterdir()
        if p.is_file() and p.suffix in (".yml", ".yaml")
    )
    matched_jobs: list[str] = []
    errors: list[str] = []

    for wf in workflow_files:
        if _is_release_workflow(wf):
            continue
        lines = wf.read_text(encoding="utf-8").splitlines()
        for job_name, job_lines in _parse_jobs(lines):
            steps = [_normalize_step_lines(s) for s in _parse_steps(job_lines)]
            for step in steps:
                uses = _extract_step_key(step, "uses") or ""
                if uses != "actions/upload-artifact" and not uses.startswith("actions/upload-artifact@"):
                    continue

                matched_jobs.append(job_name)
                step_name = _extract_step_key(step, "name")
                label = f"{wf.name} job '{job_name}'" + (
                    f" step '{step_name}'" if step_name else ""
                )

                if_val = _extract_step_key(step, "if")
                if not if_val or not re.fullmatch(
                    r"(?:\$\{\{\s*)?failure\(\s*\)(?:\s*\}\})?", if_val
                ):
                    errors.append(
                        f"{label} uses actions/upload-artifact without 'if: failure()' "
                        f"(found: {if_val!r})"
                    )

                coe_val = _extract_step_key(step, "continue-on-error")
                if not coe_val or coe_val.lower() != "true":
                    errors.append(
                        f"{label} uses actions/upload-artifact without 'continue-on-error: true' "
                        f"(found: {coe_val!r})"
                    )

                ret_val = _extract_with_key(step, "retention-days")
                ret_ok = False
                if ret_val is not None and re.fullmatch(r"\d+", ret_val):
                    days = int(ret_val)
                    ret_ok = 1 <= days <= MAX_RETENTION_DAYS
                if not ret_ok:
                    errors.append(
                        f"{label} uses actions/upload-artifact without 'retention-days' "
                        f"between 1 and {MAX_RETENTION_DAYS} (found: {ret_val!r})"
                    )

    if not matched_jobs:
        errors.append(f"{workflows_dir} has no diagnostic actions/upload-artifact step")

    return matched_jobs, errors


class UploadArtifactWorkflowPolicyTest(unittest.TestCase):
    def test_repo_workflows_enforce_upload_artifact_policy(self) -> None:
        matched_jobs, errors = find_upload_artifact_policy_violations(WORKFLOWS_DIR)
        self.assertEqual(errors, [], "\n".join(errors))
        self.assertIn("build", matched_jobs)

    def test_release_workflow_uploads_are_exempt(self) -> None:
        ci_wf = textwrap.dedent(
            """\
            name: Build
            jobs:
              build:
                runs-on: ubuntu-latest
                steps:
                  - name: Upload reports
                    if: failure()
                    continue-on-error: true
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: reports
                      retention-days: 3
                      path: app/build/reports/
            """
        )
        release_wf = textwrap.dedent(
            """\
            name: Release
            jobs:
              publish:
                runs-on: ubuntu-latest
                steps:
                  - name: Upload release bundle
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: release-bundle
                      path: app/build/outputs/bundle/release/app-release.aab
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(ci_wf, encoding="utf-8")
            (tmp_dir / "release.yml").write_text(release_wf, encoding="utf-8")
            matched_jobs, errors = find_upload_artifact_policy_violations(tmp_dir)
            self.assertEqual(matched_jobs, ["build"])
            self.assertEqual(errors, [])

    def test_negative_if_always_fails(self) -> None:
        workflow = textwrap.dedent(
            """\
            name: Build
            jobs:
              build:
                runs-on: ubuntu-latest
                steps:
                  - name: Upload reports
                    if: always()
                    continue-on-error: true
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: reports
                      retention-days: 3
                      path: app/build/reports/
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(workflow, encoding="utf-8")
            _, errors = find_upload_artifact_policy_violations(tmp_dir)
            self.assertEqual(len(errors), 1)
            self.assertIn("if: failure()", errors[0])

    def test_negative_missing_continue_on_error_fails(self) -> None:
        workflow = textwrap.dedent(
            """\
            name: Build
            jobs:
              build:
                runs-on: ubuntu-latest
                steps:
                  - name: Upload reports
                    if: failure()
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: reports
                      retention-days: 3
                      path: app/build/reports/
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(workflow, encoding="utf-8")
            _, errors = find_upload_artifact_policy_violations(tmp_dir)
            self.assertEqual(len(errors), 1)
            self.assertIn("continue-on-error: true", errors[0])

    def test_negative_missing_retention_days_fails(self) -> None:
        workflow = textwrap.dedent(
            """\
            name: Build
            jobs:
              build:
                runs-on: ubuntu-latest
                steps:
                  - name: Upload reports
                    if: failure()
                    continue-on-error: true
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: reports
                      path: app/build/reports/
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(workflow, encoding="utf-8")
            _, errors = find_upload_artifact_policy_violations(tmp_dir)
            self.assertEqual(len(errors), 1)
            self.assertIn("retention-days", errors[0])

    def test_negative_retention_days_above_limit_fails(self) -> None:
        workflow = textwrap.dedent(
            """\
            name: Build
            jobs:
              build:
                runs-on: ubuntu-latest
                steps:
                  - name: Upload reports
                    if: failure()
                    continue-on-error: true
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: reports
                      retention-days: 14
                      path: app/build/reports/
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(workflow, encoding="utf-8")
            _, errors = find_upload_artifact_policy_violations(tmp_dir)
            self.assertEqual(len(errors), 1)
            self.assertIn("retention-days", errors[0])


if __name__ == "__main__":
    unittest.main()
