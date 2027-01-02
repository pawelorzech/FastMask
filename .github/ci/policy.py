"""Decide whether Android needs a runner and flag test changes for reviewers."""

import html
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.request import Request, urlopen


RISK = re.compile(
    r"(^|/)(\.github|gradle|buildSrc|build-logic|schemas|server|androidTest|migrations?)/"
    r"|(^|/)(gradlew(\.bat)?|Dockerfile[^/]*|\.dockerignore|AndroidManifest\.xml|lint\.xml"
    r"|gradle\.properties|libs\.versions\.toml|package(-lock)?\.json|yarn\.lock|pnpm-lock\.yaml)$"
    r"|\.gradle(\.kts)?$|\.lock(b)?$|\.lockfile$|\.pro$"
    r"|proguard|shrinker|migration|database|billing|purchase|payment|entitlement|paywall"
    r"|startup|workmanager|scheduling|notification|crashreporting|baseline|\.editorconfig"
    r"|src/(?:test|screenshotTest)/|\.github/|config/|\.githooks/|Settings|MaskService|Retrofit|Tink"
    r"|subscription|permission|auth|log.?in|sign.?in|morefrommaker|makerapps|moreapps",
    re.I,
)
TEST = re.compile(r"(^|/)(androidTest|tests?|__tests__)/|(?:test|spec)\.", re.I)
BYPASS = re.compile(r"@(?:\w+\.)*(?:Ignore|Disabled)\b|\.(?:skip|only|todo)\b|"
                    r"\|\|\s*true\b|continue-on-error\s*:\s*(?:true|\$)|\bassume\w*\(")
CHECK = re.compile(r"assert|expect|should|threshold|minimum|coverage|fail.under|"
                   r"max.?(?:errors|warnings)|min.?(?:score|rate)|\blimit\b|baseline", re.I)


def docs(path):
    return (path.startswith(".github/ISSUE_TEMPLATE/")
            or (path.startswith("docs/") and path.lower().endswith((".txt", ".pdf", ".png", ".jpg", ".svg")))
            or path == "LICENSE" or path.lower().endswith((".md", ".rst", ".adoc")))


def decide(event, payload, paths):
    if event == "workflow_dispatch":
        return True, "manual verification"
    if event == "pull_request":
        pr = payload["pull_request"]
        if pr["draft"] or pr["user"]["login"] == "google-labs-stitch[bot]":
            return False, "draft or Stitch"
    if not paths:
        return True, "unknown or empty diff"
    if all(docs(p) for p in paths):
        return False, "documentation only"
    if event == "push":
        return True, "main branch"
    pr = payload["pull_request"]
    if pr["user"]["login"] != payload["repository"]["owner"]["login"]:
        return True, "bot or non-owner PR"
    if any(label["name"] == "ci:full" for label in pr["labels"]):
        return True, "ci:full"
    if any(RISK.search(p) for p in paths if not docs(p)):
        return True, "sensitive path"
    return False, "ordinary owner PR"


def findings(patch):
    path = ""
    inside = False
    for line in patch.splitlines():
        if line.startswith("diff --git "):
            path = line[11:].split(" b/", 1)[0].removeprefix("a/")
            inside = False
        elif line.startswith("@@ "):
            old, new = map(int, re.match(r"@@ -(\d+)(?:,\d+)? \+(\d+)", line).groups())
            inside = True
        elif path and inside and line:
            sign, body = line[0], line[1:].strip()
            if sign in "+-" and body:
                # Include both sides of test edits, including multiline expected values.
                if TEST.search(path) or CHECK.search(body) or (sign == "+" and BYPASS.search(body)):
                    yield f"{path}:{old if sign == '-' else new} {sign} {body[:240]}"
            old += sign in " -"
            new += sign in " +"


def diff(span, *args):
    return subprocess.check_output(
        ["git", "-c", "core.quotePath=false", "diff", "--no-ext-diff", "--no-textconv",
         "--no-renames", *args, span, "--"]
    ).decode(errors="replace")


def push_baseline():
    """Find the last green main snapshot, even after several superseded pushes."""
    url = (f"{os.environ['GITHUB_API_URL']}/repos/{os.environ['GITHUB_REPOSITORY']}"
           "/actions/workflows/build.yml/runs?branch=main&event=push&status=success&per_page=1")
    request = Request(url, headers={"Authorization": "Bearer " + os.environ["ACTIONS_TOKEN"]})
    with urlopen(request, timeout=10) as response:
        runs = json.load(response)["workflow_runs"]
    return runs[0]["head_sha"] if runs else None


def select(event, payload, paths):
    full, reason = decide(event, payload, paths)
    if event != "push" or full:
        return full, reason

    # A docs-only tip can replace a pending code push. Check the cumulative
    # diff only in this case, and never trust a missing baseline.
    try:
        baseline = push_baseline()
        if baseline:
            span = baseline + ".." + payload["after"]
            batch = diff(span, "--name-only", "-z").split("\0")[:-1]
            if not batch or not decide(event, payload, batch)[0]:
                return False, reason
            return True, "unverified code earlier in this batch"
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError):
        print("::warning::Could not establish the previous green Android snapshot.")
    return True, "no verified baseline"


def main():
    event = os.environ["GITHUB_EVENT_NAME"]
    payload = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
    paths = []
    if event != "workflow_dispatch":
        if event == "pull_request":
            pr = payload["pull_request"]
            span = pr["base"]["sha"] + "..." + pr["head"]["sha"]
        else:
            span = payload["before"] + ".." + payload["after"]
        try:
            paths = diff(span, "--name-only", "-z").split("\0")[:-1]
        except subprocess.CalledProcessError:
            print("::warning::Cannot compare commits. Requesting the full suite.")
            paths = []
    full, reason = select(event, payload, paths)
    with open(os.environ["GITHUB_OUTPUT"], "a") as out:
        print(f"full={str(full).lower()}", file=out)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(f"### Android — {'full' if full else 'light'} ({reason})", file=summary)
        if event != "pull_request":
            return
        print("### Test review (advisory)", file=summary)
        if not paths:
            print("Diff unavailable. Inspect the PR manually.", file=summary)
            return
        try:
            changes = list(findings(diff(span, "--unified=0")))
        except subprocess.CalledProcessError:
            print("Cannot read the patch. Inspect the PR manually.", file=summary)
            print("::warning::Test review could not read the patch.")
            return
        if not changes:
            print("No matching test, assertion, threshold or bypass changes.", file=summary)
            return
        print("Check removals, skips, expected values and thresholds. "
              "Line numbers refer to the old (−) or new (+) file.", file=summary)
        print("<pre>" + html.escape("\n".join(changes[:250])) + "</pre>", file=summary)
        if len(changes) > 250:
            print(f"{len(changes) - 250} additional lines in the PR diff.", file=summary)


if __name__ == "__main__":
    main()
