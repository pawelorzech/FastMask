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
from unittest import mock

try:
    import yaml as _pyyaml
except ImportError:  # pragma: no cover - optional dependency
    _pyyaml = None


class WorkflowParseError(ValueError):
    """Raised when a workflow YAML file or job step sequence cannot be parsed."""


REPO_ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS_DIR = REPO_ROOT / ".github" / "workflows"
MAX_RETENTION_DAYS = 7

_BLOCK_SCALAR_RE = re.compile(r"^([|>])(?:([+-])([1-9])?|([1-9])([+-])?)?$")
_STEP_POLICY_SCALAR_KEYS = frozenset({"name", "uses", "if", "continue-on-error"})
_WITH_POLICY_SCALAR_KEYS = frozenset({"retention-days"})


def _is_release_workflow(wf: Path) -> bool:
    stem = wf.stem.lower()
    return stem in ("release", "publish") or stem.startswith(
        ("release-", "release_", "publish-", "publish_")
    )


def _strip_yaml_comment(line: str) -> str:
    in_single = False
    in_double = False
    idx = 0
    length = len(line)
    while idx < length:
        ch = line[idx]
        if in_single:
            if ch == "'":
                if idx + 1 < length and line[idx + 1] == "'":
                    idx += 2
                    continue
                in_single = False
        elif in_double:
            if ch == "\\" and idx + 1 < length:
                idx += 2
                continue
            if ch == '"':
                in_double = False
        else:
            if ch == "'":
                in_single = True
            elif ch == '"':
                in_double = True
            elif ch == "#" and (idx == 0 or line[idx - 1].isspace()):
                return line[:idx]
        idx += 1
    return line


def _leading_spaces(line: str) -> int:
    return len(line) - len(line.lstrip(" "))


def _indent_of(line: str) -> int:
    spaces = 0
    for ch in line:
        if ch == " ":
            spaces += 1
        elif ch == "\t":
            raise WorkflowParseError("Tabs are not allowed for YAML indentation")
        else:
            break
    return spaces


def _is_block_scalar_header(rest: str) -> bool:
    return bool(_BLOCK_SCALAR_RE.fullmatch(rest))


def _split_yaml_mapping_line(text: str) -> tuple[str, str] | None:
    """Parse a single YAML block-mapping 'key: value' line (plain or quoted key)."""
    if not text:
        return None

    if text[0] == "'":
        chars: list[str] = []
        idx = 1
        closed = False
        while idx < len(text):
            ch = text[idx]
            if ch == "'":
                if idx + 1 < len(text) and text[idx + 1] == "'":
                    chars.append("'")
                    idx += 2
                    continue
                closed = True
                idx += 1
                break
            chars.append(ch)
            idx += 1
        if not closed:
            raise WorkflowParseError(f"Unterminated single-quoted YAML key: {text!r}")
        while idx < len(text) and text[idx] == " ":
            idx += 1
        if idx >= len(text) or text[idx] != ":":
            return None
        return "".join(chars), text[idx + 1 :].strip()

    if text[0] == '"':
        idx = 1
        closed = False
        while idx < len(text):
            ch = text[idx]
            if ch == "\\" and idx + 1 < len(text):
                idx += 2
                continue
            if ch == '"':
                closed = True
                idx += 1
                break
            idx += 1
        if not closed:
            raise WorkflowParseError(f"Unterminated double-quoted YAML key: {text!r}")
        raw_key = text[:idx]
        try:
            key = json.loads(raw_key)
        except json.JSONDecodeError as exc:
            raise WorkflowParseError(
                f"Unsupported escape in double-quoted YAML key: {raw_key!r}"
            ) from exc
        if not isinstance(key, str):
            return None
        while idx < len(text) and text[idx] == " ":
            idx += 1
        if idx >= len(text) or text[idx] != ":":
            return None
        return key, text[idx + 1 :].strip()

    if text[0] in "?[{]},&*!%@`|>: " or re.match(r"^-(?:\s|$)", text):
        return None

    colon_idx = None
    for idx, ch in enumerate(text):
        if ch == ":" and (idx + 1 == len(text) or text[idx + 1].isspace()):
            colon_idx = idx
            break
    if colon_idx is None:
        return None

    key = text[:colon_idx].strip()
    if not key or any(ch in key for ch in "{}[]"):
        return None
    return key, text[colon_idx + 1 :].strip()


def _unquote_yaml_scalar(raw: str) -> str:
    value = raw.strip()
    if not value:
        return ""
    if value[0] == "'":
        chars: list[str] = []
        idx = 1
        closed = False
        while idx < len(value):
            ch = value[idx]
            if ch == "'":
                if idx + 1 < len(value) and value[idx + 1] == "'":
                    chars.append("'")
                    idx += 2
                    continue
                closed = True
                idx += 1
                break
            chars.append(ch)
            idx += 1
        if not closed or idx != len(value):
            raise WorkflowParseError(f"Malformed single-quoted YAML scalar: {raw!r}")
        return "".join(chars)

    if value[0] == '"':
        try:
            decoded = json.loads(value)
        except json.JSONDecodeError as exc:
            raise WorkflowParseError(
                f"Malformed double-quoted YAML scalar: {raw!r}"
            ) from exc
        if not isinstance(decoded, str):
            raise WorkflowParseError(f"Expected string scalar, got: {raw!r}")
        return decoded

    if value[0] in "&*!{[?@`" or _is_block_scalar_header(value):
        raise WorkflowParseError(f"Unsupported YAML scalar syntax: {raw!r}")
    return value


def _extract_block_scalar_text(header: str, body_lines: list[str]) -> str:
    non_empty = [ln.strip() for ln in body_lines if ln.strip()]
    if not non_empty:
        return ""
    if header.startswith(">"):
        return " ".join(non_empty)
    return "\n".join(non_empty)


def _parse_jobs(lines: list[str]) -> list[tuple[str, list[str]]]:
    jobs: list[tuple[str, list[str]]] = []
    root_indent: int | None = None
    saw_root_key = False
    saw_jobs_key = False
    in_jobs = False
    allow_root_seq = False
    job_indent: int | None = None
    cur_job_name: str | None = None
    cur_job_lines: list[str] = []
    seen_job_names: set[str] = set()
    root_block_scalar_indent: int | None = None

    for idx, line in enumerate(lines):
        if root_block_scalar_indent is not None:
            if not line.strip() or _leading_spaces(line) > root_block_scalar_indent:
                continue
            root_block_scalar_indent = None

        if in_jobs and cur_job_name is not None and job_indent is not None:
            if not line.strip():
                cur_job_lines.append(line)
                continue
            if _leading_spaces(line) > job_indent:
                cur_job_lines.append(line)
                continue

        code = _strip_yaml_comment(line)
        stripped = code.strip()
        if not stripped:
            if in_jobs and cur_job_name is not None:
                cur_job_lines.append(line)
            continue

        ind = _indent_of(line)

        if ind == 0 and stripped == "---":
            if saw_root_key:
                raise WorkflowParseError("Multi-document YAML is not supported")
            continue
        if ind == 0 and stripped == "...":
            if in_jobs and cur_job_name is not None:
                jobs.append((cur_job_name, cur_job_lines))
                cur_job_name = None
                cur_job_lines = []
            for trailing in lines[idx + 1 :]:
                if _strip_yaml_comment(trailing).strip():
                    raise WorkflowParseError(
                        "Content after YAML document end marker '...' is not supported"
                    )
            break

        if root_indent is None:
            root_indent = ind

        if ind < root_indent:
            raise WorkflowParseError(
                f"Unexpected top-level indentation: {stripped!r}"
            )

        if ind == root_indent:
            if in_jobs:
                if cur_job_name is not None:
                    jobs.append((cur_job_name, cur_job_lines))
                    cur_job_name = None
                    cur_job_lines = []
                in_jobs = False

            if allow_root_seq and re.match(r"^-(?:\s|$)", stripped):
                continue

            parsed = _split_yaml_mapping_line(stripped)
            if parsed is None:
                raise WorkflowParseError(
                    f"Unsupported top-level YAML syntax: {stripped!r}"
                )
            key, rest = parsed
            saw_root_key = True
            allow_root_seq = False
            if key == "<<":
                raise WorkflowParseError("Unsupported YAML merge key at top level")
            if key == "jobs":
                if saw_jobs_key:
                    raise WorkflowParseError("Duplicate 'jobs' key")
                saw_jobs_key = True
                if rest == "{}":
                    continue
                if rest:
                    raise WorkflowParseError(
                        f"Unsupported inline 'jobs' value: {rest!r}"
                    )
                in_jobs = True
                job_indent = None
                continue
            if _is_block_scalar_header(rest):
                root_block_scalar_indent = root_indent
            elif not rest:
                allow_root_seq = True
            continue

        if not in_jobs:
            continue

        if job_indent is None:
            job_indent = ind
        if ind < job_indent:
            raise WorkflowParseError(f"Unexpected indentation in 'jobs': {stripped!r}")
        if ind > job_indent:
            raise WorkflowParseError(
                f"Unexpected indented content under empty job: {stripped!r}"
            )

        parsed = _split_yaml_mapping_line(stripped)
        if parsed is None:
            raise WorkflowParseError(f"Unsupported YAML syntax in 'jobs': {stripped!r}")
        job_key, job_rest = parsed
        if job_key == "<<":
            raise WorkflowParseError("Unsupported YAML merge key in 'jobs'")
        if job_key in seen_job_names:
            raise WorkflowParseError(f"Duplicate job '{job_key}'")
        seen_job_names.add(job_key)

        if cur_job_name is not None:
            jobs.append((cur_job_name, cur_job_lines))
        if job_rest == "{}":
            jobs.append((job_key, []))
            cur_job_name = None
            cur_job_lines = []
            continue
        if job_rest:
            raise WorkflowParseError(
                f"Unsupported inline job definition for '{job_key}': {job_rest!r}"
            )
        cur_job_name = job_key
        cur_job_lines = []

    if cur_job_name is not None:
        jobs.append((cur_job_name, cur_job_lines))
    return jobs


def _step_line_starts_block_scalar(line: str, *, is_seq_first: bool) -> int | None:
    if is_seq_first:
        match = re.match(r"^(\s*-\s*)(.*)$", line)
        if not match:
            return None
        key_indent = len(match.group(1))
        stripped = _strip_yaml_comment(match.group(2)).strip()
    else:
        key_indent = _leading_spaces(line)
        stripped = _strip_yaml_comment(line).strip()
    if not stripped:
        return None
    try:
        parsed = _split_yaml_mapping_line(stripped)
    except WorkflowParseError:
        return None
    if parsed is not None and _is_block_scalar_header(parsed[1]):
        return key_indent
    return None


def _parse_steps(job_lines: list[str]) -> list[list[str]]:
    steps: list[list[str]] = []
    job_key_indent: int | None = None
    saw_steps_key = False
    allow_job_seq = False
    block_scalar_indent: int | None = None
    idx = 0
    total = len(job_lines)

    while idx < total:
        line = job_lines[idx]
        if block_scalar_indent is not None:
            if not line.strip() or _leading_spaces(line) > block_scalar_indent:
                idx += 1
                continue
            block_scalar_indent = None

        code = _strip_yaml_comment(line)
        stripped = code.strip()
        if not stripped:
            idx += 1
            continue

        ind = _indent_of(line)
        if job_key_indent is None:
            job_key_indent = ind
        if ind < job_key_indent:
            raise WorkflowParseError(
                f"Unexpected indentation in job body: {stripped!r}"
            )
        if ind > job_key_indent:
            idx += 1
            continue

        if allow_job_seq and re.match(r"^-(?:\s|$)", stripped):
            idx += 1
            continue

        parsed = _split_yaml_mapping_line(stripped)
        if parsed is None:
            raise WorkflowParseError(
                f"Unsupported YAML syntax in job body: {stripped!r}"
            )
        key, rest = parsed
        allow_job_seq = False
        if key == "<<":
            raise WorkflowParseError("Unsupported YAML merge key in job body")
        if key != "steps":
            if _is_block_scalar_header(rest):
                block_scalar_indent = ind
            elif not rest:
                allow_job_seq = True
            idx += 1
            continue

        if saw_steps_key:
            raise WorkflowParseError("Duplicate 'steps' key in job")
        saw_steps_key = True
        if rest == "[]":
            idx += 1
            continue
        if rest:
            raise WorkflowParseError(f"Unsupported inline 'steps' value: {rest!r}")

        steps_indent = ind
        item_indent: int | None = None
        cur_step: list[str] = []
        step_block_scalar_indent: int | None = None
        saw_steps_content = False
        idx += 1

        while idx < total:
            sline = job_lines[idx]
            if step_block_scalar_indent is not None:
                if (
                    not sline.strip()
                    or _leading_spaces(sline) > step_block_scalar_indent
                ):
                    cur_step.append(sline)
                    idx += 1
                    continue
                step_block_scalar_indent = None

            scode = _strip_yaml_comment(sline)
            sstripped = scode.strip()
            if not sstripped:
                if cur_step:
                    cur_step.append(sline)
                idx += 1
                continue

            sind = _indent_of(sline)
            is_seq_item = bool(re.match(r"^-(?:\s|$)", sstripped))

            if sind < steps_indent:
                break

            if sind == steps_indent:
                if is_seq_item:
                    if item_indent is None:
                        item_indent = sind
                    elif item_indent != sind:
                        raise WorkflowParseError(
                            "Inconsistent sequence indentation in 'steps'"
                        )
                    saw_steps_content = True
                    if cur_step:
                        steps.append(cur_step)
                    cur_step = [sline]
                    step_block_scalar_indent = _step_line_starts_block_scalar(
                        sline, is_seq_first=True
                    )
                    idx += 1
                    continue
                # Next sibling mapping key in the job (e.g. timeout-minutes, env).
                break

            # sind > steps_indent
            saw_steps_content = True
            if item_indent is None:
                if not is_seq_item:
                    raise WorkflowParseError(
                        f"Expected sequence item under 'steps', found: {sstripped!r}"
                    )
                item_indent = sind
                cur_step = [sline]
                step_block_scalar_indent = _step_line_starts_block_scalar(
                    sline, is_seq_first=True
                )
                idx += 1
                continue

            if sind == item_indent:
                if is_seq_item:
                    if cur_step:
                        steps.append(cur_step)
                    cur_step = [sline]
                    step_block_scalar_indent = _step_line_starts_block_scalar(
                        sline, is_seq_first=True
                    )
                    idx += 1
                    continue
                raise WorkflowParseError(
                    f"Unexpected non-sequence line at step indentation: {sstripped!r}"
                )

            if sind < item_indent:
                raise WorkflowParseError(
                    f"Unexpected indentation in 'steps': {sstripped!r}"
                )

            if cur_step:
                cur_step.append(sline)
                step_block_scalar_indent = _step_line_starts_block_scalar(
                    sline, is_seq_first=False
                )
            idx += 1

        if cur_step:
            steps.append(cur_step)
        if saw_steps_content and not steps:
            raise WorkflowParseError(
                "Could not parse any steps from non-empty 'steps' block"
            )

    return steps


def _normalize_step_lines(step_lines: list[str]) -> list[str]:
    if not step_lines:
        return []
    first = step_lines[0]
    match = re.match(r"^(\s*-\s*)(.*)$", first)
    if not match:
        raise WorkflowParseError(
            f"Expected step sequence item, found: {first.strip()!r}"
        )
    prefix_len = len(match.group(1))
    out = [" " * prefix_len + match.group(2)]
    out.extend(step_lines[1:])
    return out


def _parse_block_mapping(
    lines: list[str],
    *,
    policy_scalar_keys: frozenset[str],
    parse_with_block: bool = False,
) -> dict[str, Any]:
    result: dict[str, Any] = {}
    seen_keys: set[str] = set()
    key_indent: int | None = None
    idx = 0
    total = len(lines)

    while idx < total:
        line = lines[idx]
        code = _strip_yaml_comment(line)
        stripped = code.strip()
        if not stripped:
            idx += 1
            continue

        ind = _indent_of(line)
        if key_indent is None:
            key_indent = ind
        if ind < key_indent:
            raise WorkflowParseError(
                f"Unexpected indentation in mapping: {stripped!r}"
            )
        if ind > key_indent:
            raise WorkflowParseError(
                f"Unexpected indented line in mapping: {stripped!r}"
            )

        parsed = _split_yaml_mapping_line(stripped)
        if parsed is None:
            raise WorkflowParseError(f"Unsupported YAML mapping syntax: {stripped!r}")
        key, rest = parsed
        if key == "<<":
            raise WorkflowParseError("Unsupported YAML merge key in mapping")
        if key in seen_keys:
            raise WorkflowParseError(f"Duplicate key '{key}' in mapping")
        seen_keys.add(key)

        idx += 1
        if _is_block_scalar_header(rest):
            body: list[str] = []
            while idx < total:
                child = lines[idx]
                if not child.strip() or _leading_spaces(child) > key_indent:
                    body.append(child)
                    idx += 1
                else:
                    break
            if key in policy_scalar_keys:
                result[key] = _extract_block_scalar_text(rest, body)
            elif parse_with_block and key == "with":
                raise WorkflowParseError("Block scalar is not valid for 'with' mapping")
            continue

        child_lines: list[str] = []
        while idx < total:
            child = lines[idx]
            if not child.strip():
                child_lines.append(child)
                idx += 1
                continue
            if _leading_spaces(child) > key_indent:
                child_lines.append(child)
                idx += 1
                continue
            break

        if parse_with_block and key == "with":
            if rest == "{}":
                if any(_strip_yaml_comment(cl).strip() for cl in child_lines):
                    raise WorkflowParseError("Unexpected content under empty 'with: {}'")
                result["with"] = {}
            elif rest:
                raise WorkflowParseError(f"Unsupported inline 'with' value: {rest!r}")
            else:
                result["with"] = _parse_block_mapping(
                    child_lines,
                    policy_scalar_keys=_WITH_POLICY_SCALAR_KEYS,
                    parse_with_block=False,
                )
            continue

        if key in policy_scalar_keys:
            non_empty_children = [
                _strip_yaml_comment(cl).strip()
                for cl in child_lines
                if _strip_yaml_comment(cl).strip()
            ]
            if rest:
                if non_empty_children:
                    raise WorkflowParseError(
                        f"Unsupported multi-line value for '{key}'"
                    )
                result[key] = _unquote_yaml_scalar(rest)
            elif non_empty_children:
                for cl_text in non_empty_children:
                    if (
                        re.match(r"^-(?:\s|$)", cl_text)
                        or _split_yaml_mapping_line(cl_text) is not None
                    ):
                        raise WorkflowParseError(
                            f"Unsupported nested structure for scalar key '{key}': {cl_text!r}"
                        )
                joined = " ".join(non_empty_children)
                result[key] = _unquote_yaml_scalar(joined)
            continue

    return result


def _parse_workflow_jobs_fallback(text: str) -> list[tuple[str, list[dict[str, Any]]]]:
    lines = text.splitlines()
    parsed_jobs: list[tuple[str, list[dict[str, Any]]]] = []
    for job_name, job_lines in _parse_jobs(lines):
        steps: list[dict[str, Any]] = []
        for raw_step in _parse_steps(job_lines):
            norm = _normalize_step_lines(raw_step)
            step = _parse_block_mapping(
                norm,
                policy_scalar_keys=_STEP_POLICY_SCALAR_KEYS,
                parse_with_block=True,
            )
            steps.append(step)
        parsed_jobs.append((job_name, steps))
    return parsed_jobs


_NO_YAML_PARSER = object()


def _has_structural_yaml_parser() -> bool:
    return _pyyaml is not None or shutil.which("ruby") is not None


def _load_yaml_document(text: str) -> Any:
    """Parse YAML via PyYAML or Ruby Psych; return sentinel if neither is available."""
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
        results: list[list[str]] = []
        for use_fallback in (False, True):
            with self.subTest(use_fallback=use_fallback):
                matched_jobs, errors = find_upload_artifact_policy_violations(
                    WORKFLOWS_DIR, _use_fallback_parser=use_fallback
                )
                self.assertEqual(errors, [], "\n".join(errors))
                self.assertIn("build", matched_jobs)
                results.append(matched_jobs)
        self.assertEqual(results[0], results[1])

    def test_automatic_fallback_when_no_yaml_library_or_ruby_available(self) -> None:
        quoted_workflow = textwrap.dedent(
            """\
            name: Build
            "jobs":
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

              'diagnostics':
                runs-on: ubuntu-latest
                "steps":
                  - 'name': Upload extra diagnostics
                    "if": always()
                    'uses': actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    "with":
                      name: extra-diagnostics
            """
        )
        with (
            mock.patch.object(shutil, "which", return_value=None),
            mock.patch(f"{__name__}._pyyaml", None),
        ):
            repo_jobs, repo_errors = find_upload_artifact_policy_violations(WORKFLOWS_DIR)
            self.assertEqual(repo_errors, [], "\n".join(repo_errors))
            self.assertIn("build", repo_jobs)

            with tempfile.TemporaryDirectory() as raw_tmp:
                tmp_dir = Path(raw_tmp)
                (tmp_dir / "build.yml").write_text(quoted_workflow, encoding="utf-8")
                matched_jobs, errors = find_upload_artifact_policy_violations(tmp_dir)
                self.assertEqual(matched_jobs, ["build", "diagnostics"])
                self.assertEqual(len(errors), 3, "\n".join(errors))
                joined = "\n".join(errors)
                self.assertIn("job 'diagnostics'", joined)
                self.assertIn("if: failure()", joined)
                self.assertIn("continue-on-error: true", joined)
                self.assertIn("retention-days", joined)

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
                    self.assertTrue(
                        errors, "Flow-style invalid upload must not pass silently"
                    )

    def test_multi_job_quoted_mapping_keys_invalid_upload_fails(self) -> None:
        workflow = textwrap.dedent(
            """\
            name: Build
            "jobs":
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

              "diagnostics":
                runs-on: ubuntu-latest
                'steps':
                  - "name": Upload extra diagnostics
                    'if': always()
                    "uses": 'actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9'
                    'with':
                      "name": extra-diagnostics
                      path: app/build/diagnostics/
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

    def test_multi_job_quoted_mapping_keys_valid_upload_passes(self) -> None:
        workflow = textwrap.dedent(
            """\
            name: Build
            'jobs':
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

              'diagnostics':
                runs-on: ubuntu-latest
                "steps":
                  - 'name': Upload extra diagnostics
                    "if": "${{ failure() }}"
                    'continue-on-error': "true"
                    "uses": "actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9"
                    "with":
                      name: extra-diagnostics
                      'retention-days': "4"
                      path: app/build/diagnostics/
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

    def test_multi_job_spaced_colons_and_block_scalars_handled(self) -> None:
        valid_workflow = textwrap.dedent(
            """\
            name: Build
            on:
            - push
            - pull_request
            jobs :
              build :
                runs-on: ubuntu-latest
                steps:
                  - name: Upload reports
                    if: failure()
                    continue-on-error: true
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: reports
                      retention-days: 3

              diagnostics.extra :
                runs-on: ubuntu-latest
                needs:
                - build
                steps :
                  -
                    name : Upload extra diagnostics
                    if : >-
                      failure()
                    continue-on-error : true
                    uses :
                      actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9
                    with :
                      name: extra-diagnostics
                      retention-days : 5
            """
        )
        invalid_workflow = valid_workflow.replace("failure()", "always()", 2).replace(
            "always()", "failure()", 1
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(valid_workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(variant="valid", use_fallback=use_fallback):
                    matched_jobs, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertEqual(matched_jobs, ["build", "diagnostics.extra"])
                    self.assertEqual(errors, [])

            (tmp_dir / "build.yml").write_text(invalid_workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(variant="invalid", use_fallback=use_fallback):
                    matched_jobs, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertEqual(matched_jobs, ["build", "diagnostics.extra"])
                    self.assertEqual(len(errors), 1, "\n".join(errors))
                    self.assertIn("job 'diagnostics.extra'", errors[0])
                    self.assertIn("if: failure()", errors[0])

    def test_multi_job_explicit_mapping_key_caught_or_fails_closed(self) -> None:
        explicit_key_workflow = textwrap.dedent(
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

              ? diagnostics
              : runs-on: ubuntu-latest
                steps:
                  - name: Upload extra diagnostics
                    if: always()
                    uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
                    with:
                      name: extra-diagnostics
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(explicit_key_workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(use_fallback=use_fallback):
                    _, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertTrue(
                        errors,
                        "Explicit mapping key '?' job must either be inspected or fail closed",
                    )
                    if use_fallback or not _has_structural_yaml_parser():
                        self.assertIn("failed to parse workflow YAML", errors[0])
                    else:
                        self.assertIn("job 'diagnostics'", "\n".join(errors))

    def test_multi_job_flow_mapping_step_caught_or_fails_closed(self) -> None:
        flow_step_workflow = textwrap.dedent(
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

              diagnostics:
                runs-on: ubuntu-latest
                steps:
                  - { name: Upload extra diagnostics, if: always(), uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 }
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(flow_step_workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(use_fallback=use_fallback):
                    _, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertTrue(
                        errors,
                        "Flow-mapping step must either be inspected or fail closed",
                    )
                    if use_fallback or not _has_structural_yaml_parser():
                        self.assertIn("failed to parse workflow YAML", errors[0])
                    else:
                        self.assertIn("job 'diagnostics'", "\n".join(errors))

    def test_multi_job_yaml_alias_caught_or_fails_closed(self) -> None:
        alias_workflow = textwrap.dedent(
            """\
            name: Build
            x-upload: &diag_upload
              name: Upload extra diagnostics
              if: always()
              uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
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

              diagnostics:
                runs-on: ubuntu-latest
                steps:
                  - *diag_upload
            """
        )
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            (tmp_dir / "build.yml").write_text(alias_workflow, encoding="utf-8")
            for use_fallback in (False, True):
                with self.subTest(use_fallback=use_fallback):
                    _, errors = find_upload_artifact_policy_violations(
                        tmp_dir, _use_fallback_parser=use_fallback
                    )
                    self.assertTrue(
                        errors,
                        "YAML alias step must either be inspected or fail closed",
                    )
                    if use_fallback or not _has_structural_yaml_parser():
                        self.assertIn("failed to parse workflow YAML", errors[0])
                    else:
                        self.assertIn("job 'diagnostics'", "\n".join(errors))


if __name__ == "__main__":
    unittest.main()
