"""Regression tests verifying diagnostic actions/upload-artifact workflow policy."""

from __future__ import annotations

import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import textwrap
from typing import Any
import unittest

try:
    import yaml as _pyyaml
except ImportError:  # pragma: no cover - optional dependency
    _pyyaml = None


class WorkflowParseError(ValueError):
    """Raised when a workflow YAML file or job step sequence cannot be parsed."""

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
    saw_steps_content = False

    for line in job_lines:
        code = _strip_yaml_comment(line)
        stripped = code.strip()
        if steps_indent is None:
            match = re.match(r"^steps\s*:(.*)$", stripped)
            if match:
                rest = match.group(1).strip()
                if rest == "[]":
                    return []
                if rest:
                    raise WorkflowParseError(
                        f"Unsupported inline 'steps' value: {rest!r}"
                    )
                steps_indent = _indent_of(line)
            continue

        if not stripped:
            if cur_step:
                cur_step.append(line)
            continue

        ind = _indent_of(line)
        is_seq_item = bool(re.match(r"^-(?:\s|$)", stripped))

        if ind < steps_indent:
            break

        if ind == steps_indent:
            if is_seq_item:
                if item_indent is None:
                    item_indent = ind
                elif item_indent != ind:
                    raise WorkflowParseError(
                        "Inconsistent sequence indentation in 'steps'"
                    )
                saw_steps_content = True
                if cur_step:
                    steps.append(cur_step)
                cur_step = [line]
                continue
            # Next sibling mapping key in the job (e.g. timeout-minutes, env).
            break

        # ind > steps_indent
        saw_steps_content = True
        if item_indent is None:
            if not is_seq_item:
                raise WorkflowParseError(
                    f"Expected sequence item under 'steps', found: {stripped!r}"
                )
            item_indent = ind
            cur_step = [line]
            continue

        if ind == item_indent:
            if is_seq_item:
                if cur_step:
                    steps.append(cur_step)
                cur_step = [line]
                continue
            raise WorkflowParseError(
                f"Unexpected non-sequence line at step indentation: {stripped!r}"
            )

        if ind < item_indent:
            raise WorkflowParseError(
                f"Unexpected indentation in 'steps': {stripped!r}"
            )

        if cur_step:
            cur_step.append(line)

    if cur_step:
        steps.append(cur_step)

    if saw_steps_content and not steps:
        raise WorkflowParseError("Could not parse any steps from non-empty 'steps' block")
    return steps


def _normalize_step_lines(step_lines: list[str]) -> list[str]:
    if not step_lines:
        return []
    first = step_lines[0]
    match = re.match(r"^(\s*-\s*)(.*)$", first)
    if not match:
        return step_lines
    prefix_len = len(match.group(1))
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


def _parse_workflow_jobs_fallback(text: str) -> list[tuple[str, list[dict[str, Any]]]]:
    lines = text.splitlines()
    parsed_jobs: list[tuple[str, list[dict[str, Any]]]] = []
    for job_name, job_lines in _parse_jobs(lines):
        steps: list[dict[str, Any]] = []
        for raw_step in _parse_steps(job_lines):
            norm = _normalize_step_lines(raw_step)
            step: dict[str, Any] = {}
            for key in ("name", "uses", "if", "continue-on-error"):
                val = _extract_step_key(norm, key)
                if val is not None:
                    step[key] = val
            ret_val = _extract_with_key(norm, "retention-days")
            if ret_val is not None:
                step["with"] = {"retention-days": ret_val}
            steps.append(step)
        parsed_jobs.append((job_name, steps))
    return parsed_jobs


def _load_yaml_document(text: str) -> Any:
    """Parse YAML via PyYAML or Ruby Psych; return None if neither is available."""
    if _pyyaml is not None:
        try:
            return _pyyaml.safe_load(text)
        except Exception as exc:
            raise WorkflowParseError(f"Invalid YAML: {exc}") from exc

    ruby_bin = shutil.which("ruby")
    if ruby_bin is not None:
        result = subprocess.run(
            [
                ruby_bin,
                "-rdate",
                "-ryaml",
                "-rjson",
                "-e",
                (
                    "data = YAML.safe_load(STDIN.read, "
                    "permitted_classes: [Date, Time], aliases: true); "
                    "STDOUT.write(JSON.generate(data))"
                ),
            ],
            input=text,
            capture_output=True,
            text=True,
            check=False,
        )
        if result.returncode != 0:
            detail = (result.stderr or result.stdout).strip().splitlines()
            msg = detail[0] if detail else f"ruby exited with {result.returncode}"
            raise WorkflowParseError(f"Invalid YAML: {msg}")
        return json.loads(result.stdout)

    return _NO_YAML_PARSER


_NO_YAML_PARSER = object()


def _parse_workflow_jobs(text: str) -> list[tuple[str, list[dict[str, Any]]]]:
    doc = _load_yaml_document(text)
    if doc is _NO_YAML_PARSER:
        return _parse_workflow_jobs_fallback(text)

    if doc is None:
        return []
    if not isinstance(doc, dict):
        raise WorkflowParseError("Workflow root must be a YAML mapping")

    jobs = doc.get("jobs")
    if jobs is None:
        return []
    if not isinstance(jobs, dict):
        raise WorkflowParseError("Workflow 'jobs' must be a YAML mapping")

    parsed_jobs: list[tuple[str, list[dict[str, Any]]]] = []
    for job_name, job_body in jobs.items():
        if not isinstance(job_body, dict):
            raise WorkflowParseError(f"Job '{job_name}' must be a YAML mapping")
        raw_steps = job_body.get("steps")
        if raw_steps is None:
            parsed_jobs.append((str(job_name), []))
            continue
        if not isinstance(raw_steps, list):
            raise WorkflowParseError(
                f"Job '{job_name}' 'steps' must be a YAML sequence"
            )
        steps: list[dict[str, Any]] = []
        for idx, step in enumerate(raw_steps):
            if not isinstance(step, dict):
                raise WorkflowParseError(
                    f"Job '{job_name}' step #{idx + 1} must be a YAML mapping"
                )
            steps.append(step)
        parsed_jobs.append((str(job_name), steps))
    return parsed_jobs


def _is_valid_continue_on_error(value: Any) -> bool:
    if value is True:
        return True
    if isinstance(value, str):
        return value.strip().lower() == "true"
    return False


def _is_valid_retention_days(value: Any) -> bool:
    if isinstance(value, bool):
        return False
    if isinstance(value, int):
        return 1 <= value <= MAX_RETENTION_DAYS
    if isinstance(value, str) and re.fullmatch(r"\d+", value.strip()):
        return 1 <= int(value.strip()) <= MAX_RETENTION_DAYS
    return False


def find_upload_artifact_policy_violations(
    workflows_dir: Path,
    *,
    _use_fallback_parser: bool = False,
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
        text = wf.read_text(encoding="utf-8")
        try:
            jobs = (
                _parse_workflow_jobs_fallback(text)
                if _use_fallback_parser
                else _parse_workflow_jobs(text)
            )
        except WorkflowParseError as exc:
            errors.append(f"{wf.name}: failed to parse workflow YAML ({exc})")
            continue

        for job_name, steps in jobs:
            for step in steps:
                uses_raw = step.get("uses")
                uses = uses_raw.strip() if isinstance(uses_raw, str) else ""
                if uses != "actions/upload-artifact" and not uses.startswith("actions/upload-artifact@"):
                    continue

                matched_jobs.append(job_name)
                step_name = step.get("name")
                label = f"{wf.name} job '{job_name}'" + (
                    f" step '{step_name}'" if isinstance(step_name, str) and step_name else ""
                )

                if_raw = step.get("if")
                if_val = if_raw.strip() if isinstance(if_raw, str) else None
                if not if_val or not re.fullmatch(
                    r"(?:\$\{\{\s*)?failure\(\s*\)(?:\s*\}\})?", if_val
                ):
                    errors.append(
                        f"{label} uses actions/upload-artifact without 'if: failure()' "
                        f"(found: {if_raw!r})"
                    )

                coe_val = step.get("continue-on-error")
                if not _is_valid_continue_on_error(coe_val):
                    errors.append(
                        f"{label} uses actions/upload-artifact without 'continue-on-error: true' "
                        f"(found: {coe_val!r})"
                    )

                with_block = step.get("with")
                ret_val = with_block.get("retention-days") if isinstance(with_block, dict) else None
                if not _is_valid_retention_days(ret_val):
                    errors.append(
                        f"{label} uses actions/upload-artifact without 'retention-days' "
                        f"between 1 and {MAX_RETENTION_DAYS} (found: {ret_val!r})"
                    )

    if not matched_jobs and not errors:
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

    def test_multi_job_indentationless_steps_invalid_upload_fails(self) -> None:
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
                      retention-days: 3
                      path: app/build/reports/

              diagnostics:
                runs-on: ubuntu-latest
                steps:
                - name: Upload extra diagnostics
                  if: always()
                  uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                  with:
                    name: extra-diagnostics
                    path: app/build/diagnostics/
                timeout-minutes: 10
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(use_fallback=use_fallback):
                    matched_jobs, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertEqual(matched_jobs, ["build", "diagnostics"])
                    self.assertEqual(len(errors), 3, "\n".join(errors))
                    joined = "\n".join(errors)
                    self.assertIn("job 'diagnostics'", joined)
                    self.assertIn("if: failure()", joined)
                    self.assertIn("continue-on-error: true", joined)
                    self.assertIn("retention-days", joined)

    def test_multi_job_indentationless_steps_valid_upload_passes(self) -> None:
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
                      retention-days: 3
                      path: app/build/reports/

              diagnostics:
                runs-on: ubuntu-latest
                steps:
                - name: Upload extra diagnostics
                  if: ${{ failure() }}
                  continue-on-error: true
                  uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                  with:
                    name: extra-diagnostics
                    retention-days: 5
                    path: app/build/diagnostics/
                timeout-minutes: 10
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(use_fallback=use_fallback):
                    matched_jobs, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertEqual(matched_jobs, ["build", "diagnostics"])
                    self.assertEqual(errors, [])

    def test_unparseable_steps_sequence_fails_closed(self) -> None:
        malformed_workflow = textwrap.dedent(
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

              broken:
                runs-on: ubuntu-latest
                steps:
                  not_a_sequence: true
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(malformed_workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(use_fallback=use_fallback):
                    _, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertEqual(len(errors), 1, "\n".join(errors))
                    self.assertIn("failed to parse workflow YAML", errors[0])

    def test_flow_style_steps_caught_or_fails_closed(self) -> None:
        flow_workflow = textwrap.dedent(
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

              flow_diag:
                runs-on: ubuntu-latest
                steps: [{name: Flow upload, if: always(), uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9}]
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(flow_workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(use_fallback=use_fallback):
                    _, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertTrue(errors, "Flow-style invalid upload must not pass silently")


if __name__ == "__main__":
    unittest.main()
