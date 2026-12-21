#!/usr/bin/env python3
"""
check_pr_reviews.py - Ingest, audit, and remediate GitHub Pull Request review threads.

This script fetches PR review threads (including CodeRabbit AI reviews and human comments),
detects active in-progress reviews, parses findings, and provides CLI commands to inspect,
reply to, and resolve review threads.

Usage:
    ./scripts/check_pr_reviews.py
    ./scripts/check_pr_reviews.py --pr 2
    ./scripts/check_pr_reviews.py --details
    ./scripts/check_pr_reviews.py --json
    ./scripts/check_pr_reviews.py --check-status
    ./scripts/check_pr_reviews.py --trigger-if-needed
    ./scripts/check_pr_reviews.py --thread PRRT_kwDO... --reply "Resolved." --resolve
    ./scripts/check_pr_reviews.py --fail-on-unresolved
"""

CODERABBIT_FREE_TIER_MAX_FILES = 100
CODERABBIT_RATE_LIMIT_MARKER = "rate limited by coderabbit.ai"
CODERABBIT_SKIP_REVIEW_MARKER = "skip review by coderabbit.ai"
CODERABBIT_DEFAULT_COOLDOWN_SECONDS = 3600

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import tempfile
import time
from typing import Any, Dict, List, Optional, Tuple

# Enable graceful pipe handling (e.g. | head)
if hasattr(signal, "SIGPIPE"):
    signal.signal(signal.SIGPIPE, signal.SIG_DFL)


def run_gh_cmd(args: List[str]) -> Tuple[int, str, str]:
    """Execute a gh CLI command and return (returncode, stdout, stderr)."""
    try:
        proc = subprocess.run(
            ["gh"] + args,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            check=False,
        )
        return proc.returncode, proc.stdout.strip(), proc.stderr.strip()
    except FileNotFoundError:
        print("Error: 'gh' (GitHub CLI) is not installed or not in PATH.", file=sys.stderr)
        sys.exit(2)


def detect_repo_and_pr(cli_repo: Optional[str], cli_pr: Optional[int]) -> Tuple[str, str, int]:
    """Detect owner, repo name, and PR number."""
    owner = ""
    repo = ""

    if cli_repo:
        parts = cli_repo.split("/")
        if len(parts) == 2:
            owner, repo = parts[0], parts[1]

    if not (owner and repo):
        code, out, _ = run_gh_cmd(["repo", "view", "--json", "owner,name"])
        if code == 0 and out:
            data = json.loads(out)
            owner = data.get("owner", {}).get("login", "")
            repo = data.get("name", "")

    if not (owner and repo):
        # Fallback to git remote
        try:
            rem = subprocess.check_output(
                ["git", "config", "--get", "remote.origin.url"], text=True
            ).strip()
            # Match github.com[:/]([^/]+)/([^/.]+)(?:\.git)?
            m = re.search(r"github\.com[:/]([^/]+)/([^/.]+?)(?:\.git)?$", rem)
            if m:
                owner, repo = m.group(1), m.group(2)
        except Exception:
            pass

    pr_num = cli_pr
    if not pr_num:
        code, out, _ = run_gh_cmd(["pr", "view", "--json", "number"])
        if code == 0 and out:
            data = json.loads(out)
            pr_num = data.get("number")

    if not (owner and repo):
        print("Error: Could not determine GitHub repository (owner/name). Use --repo <owner/repo>.", file=sys.stderr)
        sys.exit(2)

    if not pr_num:
        print("Error: Could not determine Pull Request number. Use --pr <number>.", file=sys.stderr)
        sys.exit(2)

    return owner, repo, pr_num


def is_coderabbit_status_comment(user: str, body: str) -> bool:
    """Identify whether a comment is an auto-generated review status comment from CodeRabbit."""
    if "coderabbit" not in user.lower():
        return False
    status_markers = [
        "This is an auto-generated comment",
        "coderabbit-ai-generated",
        "Currently processing new changes in this PR",
        "review in progress",
        "Review profile:",
        "Run ID:",
    ]
    return any(marker in body for marker in status_markers)


def _extract_rate_limit_reset(body: str) -> Optional[str]:
    """Extract CodeRabbit rate-limit cooldown hint when present."""
    match = re.search(r"Next included review available in\s+([^.\n*]+)", body, re.IGNORECASE)
    if match:
        return match.group(1).strip()
    wait_match = re.search(r"Please wait\s+\*\*([^*]+)\*\*", body, re.IGNORECASE)
    if wait_match:
        return wait_match.group(1).strip()
    return None


def _parse_reset_duration_seconds(reset_in: Optional[str]) -> int:
    """Parse durations like '39 minutes' or '1 hour and 15 minutes' into seconds."""
    if not reset_in:
        return CODERABBIT_DEFAULT_COOLDOWN_SECONDS
    total = 0
    matched = False
    for amount_str, unit in re.findall(r"(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b", reset_in, re.IGNORECASE):
        amount = int(amount_str)
        unit_lower = unit.lower()
        if unit_lower.startswith("h"):
            total += amount * 3600
            matched = True
        elif unit_lower.startswith("m"):
            total += amount * 60
            matched = True
        elif unit_lower.startswith("s"):
            total += amount
            matched = True
    return total if matched and total > 0 else CODERABBIT_DEFAULT_COOLDOWN_SECONDS


def _format_remaining_seconds(seconds: float) -> str:
    """Format remaining cooldown seconds as a concise human-readable duration."""
    remaining = max(1, int(round(seconds)))
    if remaining >= 3600:
        hours, rem = divmod(remaining, 3600)
        minutes = (rem + 59) // 60
        if minutes == 60:
            hours += 1
            minutes = 0
        hour_label = "hour" if hours == 1 else "hours"
        if minutes > 0:
            min_label = "minute" if minutes == 1 else "minutes"
            return f"{hours} {hour_label} {minutes} {min_label}"
        return f"{hours} {hour_label}"
    if remaining >= 60:
        minutes = (remaining + 59) // 60
        min_label = "minute" if minutes == 1 else "minutes"
        return f"{minutes} {min_label}"
    sec_label = "second" if remaining == 1 else "seconds"
    return f"{remaining} {sec_label}"


def _parse_iso_timestamp(value: Optional[str]) -> Optional[float]:
    if not value:
        return None
    normalized = value.strip()
    if normalized.endswith("Z"):
        normalized = normalized[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(normalized)
    except ValueError:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.timestamp()


def default_cooldown_cache_path() -> Path:
    """Resolve the persistent per-user cache file for CodeRabbit cooldown state."""
    override = os.environ.get("CODERABBIT_COOLDOWN_CACHE_PATH")
    if override:
        return Path(override)
    xdg_cache = os.environ.get("XDG_CACHE_HOME")
    base = Path(xdg_cache) if xdg_cache else Path.home() / ".cache"
    return base / "dev-agent" / "coderabbit-cooldown.json"


def _read_cooldown_cache(path: Path) -> Dict[str, Any]:
    try:
        if not path.is_file():
            return {}
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, json.JSONDecodeError):
        return {}


def _write_cooldown_cache(path: Path, data: Dict[str, Any]) -> None:
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp_name = tempfile.mkstemp(dir=str(path.parent), prefix=".coderabbit-cooldown-", suffix=".tmp")
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                json.dump(data, handle, indent=2, sort_keys=True)
            os.replace(tmp_name, path)
        except Exception:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise
    except OSError:
        return


def _load_cooldown_entry(
    owner: str,
    repo: str,
    cache_path: Optional[Path] = None,
    now: Optional[float] = None,
) -> Optional[Dict[str, Any]]:
    path = cache_path if cache_path is not None else default_cooldown_cache_path()
    current_time = time.time() if now is None else now
    key = f"{owner}/{repo}"
    entry = _read_cooldown_cache(path).get(key)
    if not isinstance(entry, dict):
        return None
    until = entry.get("rate_limited_until")
    if not isinstance(until, (int, float)) or until <= current_time:
        return None
    remaining = float(until) - current_time
    enriched = dict(entry)
    enriched["remaining_seconds"] = remaining
    enriched["remaining_human"] = _format_remaining_seconds(remaining)
    return enriched


def _save_cooldown_entry(
    owner: str,
    repo: str,
    pr_num: int,
    reset_in: Optional[str],
    updated_at: Optional[str] = None,
    cache_path: Optional[Path] = None,
    now: Optional[float] = None,
) -> Optional[Dict[str, Any]]:
    path = cache_path if cache_path is not None else default_cooldown_cache_path()
    current_time = time.time() if now is None else now
    anchor = _parse_iso_timestamp(updated_at) or current_time
    duration = _parse_reset_duration_seconds(reset_in)
    until = anchor + duration
    if until <= current_time:
        return None
    cache = _read_cooldown_cache(path)
    key = f"{owner}/{repo}"
    existing = cache.get(key)
    if isinstance(existing, dict):
        existing_until = existing.get("rate_limited_until")
        if isinstance(existing_until, (int, float)) and existing_until > until:
            until = float(existing_until)
    entry = {
        "rate_limited_until": until,
        "recorded_at": updated_at or datetime.fromtimestamp(current_time, tz=timezone.utc).isoformat().replace("+00:00", "Z"),
        "reset_in": reset_in,
        "pr_number": pr_num,
    }
    cache[key] = entry
    _write_cooldown_cache(path, cache)
    return entry


def _clear_cooldown_entry(
    owner: str,
    repo: str,
    cache_path: Optional[Path] = None,
) -> None:
    path = cache_path if cache_path is not None else default_cooldown_cache_path()
    cache = _read_cooldown_cache(path)
    key = f"{owner}/{repo}"
    if key in cache:
        cache.pop(key, None)
        _write_cooldown_cache(path, cache)


def _classify_coderabbit_comments(comments: List[Dict[str, Any]]) -> Dict[str, Any]:
    """Classify the latest CodeRabbit status comment into progress/rate-limit/skip/completed."""
    for c in reversed(comments):
        user = (c.get("user") or {}).get("login", "")
        body = c.get("body", "")
        if not is_coderabbit_status_comment(user, body):
            continue

        run_id_match = re.search(r"(?:\*\*)?Run ID(?:\*\*)?:\s*`([a-f0-9-]+)`", body)
        run_id = run_id_match.group(1) if run_id_match else None
        updated_at = c.get("updated_at")
        lower_body = body.lower()

        if "currently processing new changes in this pr" in lower_body or "review in progress" in lower_body:
            return {
                "in_progress": True,
                "state": "in_progress",
                "rate_limited": False,
                "reset_in": None,
                "status": "Review in progress by CodeRabbit",
                "run_id": run_id,
                "updated_at": updated_at,
            }
        if CODERABBIT_RATE_LIMIT_MARKER in lower_body or "review limit reached" in lower_body:
            reset_in = _extract_rate_limit_reset(body)
            status = (
                f"Review rate limited by CodeRabbit (next available in {reset_in})"
                if reset_in
                else "Review rate limited by CodeRabbit"
            )
            return {
                "in_progress": False,
                "state": "rate_limited",
                "rate_limited": True,
                "reset_in": reset_in,
                "status": status,
                "run_id": run_id,
                "updated_at": updated_at,
            }
        if CODERABBIT_SKIP_REVIEW_MARKER in lower_body:
            return {
                "in_progress": False,
                "state": "skipped",
                "rate_limited": False,
                "reset_in": None,
                "status": "Review skipped by CodeRabbit",
                "run_id": run_id,
                "updated_at": updated_at,
            }
        return {
            "in_progress": False,
            "state": "completed",
            "rate_limited": False,
            "reset_in": None,
            "status": "Review completed",
            "run_id": run_id,
            "updated_at": updated_at,
        }

    return {
        "in_progress": False,
        "state": "missing",
        "rate_limited": False,
        "reset_in": None,
        "status": "No CodeRabbit review comment found",
        "run_id": None,
    }


def check_coderabbit_progress(
    owner: str,
    repo: str,
    pr_num: int,
    cache_path: Optional[Path] = None,
    now: Optional[float] = None,
) -> Dict[str, Any]:
    """Inspect top-level issue comments to see if CodeRabbit is running, rate-limited, skipped, or done."""
    endpoint = f"repos/{owner}/{repo}/issues/{pr_num}/comments"
    code, out, err = run_gh_cmd(["api", "--paginate", endpoint])
    if code != 0 or not out:
        return {
            "in_progress": None,
            "state": "unknown",
            "rate_limited": False,
            "reset_in": None,
            "status": "Unknown (API call failed)",
            "run_id": None,
        }

    comments = _parse_gh_json_stream(out)
    if comments is None:
        return {
            "in_progress": None,
            "state": "unknown",
            "rate_limited": False,
            "reset_in": None,
            "status": "Invalid JSON from GitHub API",
            "run_id": None,
        }

    progress = _classify_coderabbit_comments(comments)
    state = progress.get("state")
    if state == "rate_limited":
        _save_cooldown_entry(
            owner, repo, pr_num, progress.get("reset_in"), progress.get("updated_at"), cache_path=cache_path, now=now
        )
    elif state in ("in_progress", "completed"):
        _clear_cooldown_entry(owner, repo, cache_path=cache_path)
    elif state in ("skipped", "missing"):
        cached = _load_cooldown_entry(owner, repo, cache_path=cache_path, now=now)
        if cached is not None:
            remaining = cached["remaining_human"]
            progress["rate_limited"] = True
            progress["cached_cooldown"] = True
            progress["reset_in"] = remaining
            progress["status"] = f"{progress['status']} (cached rate-limit cooldown: {remaining} remaining)"
    return progress


def _parse_gh_json_stream(raw: str) -> Optional[List[Dict[str, Any]]]:
    items: List[Dict[str, Any]] = []
    decoder = json.JSONDecoder()
    text = raw.strip()
    idx = 0
    while idx < len(text):
        sub = text[idx:].lstrip()
        if not sub:
            break
        try:
            obj, offset = decoder.raw_decode(sub)
        except json.JSONDecodeError:
            return None
        if isinstance(obj, list):
            items.extend(obj)
        elif isinstance(obj, dict):
            items.append(obj)
        idx += (len(text[idx:]) - len(sub)) + offset
    return items


def check_coderabbit_check_run(owner: str, repo: str, head_sha: str) -> Dict[str, Any]:
    """Query GitHub Check Runs API for the CodeRabbit review status on head_sha."""
    code, out, _ = run_gh_cmd(["api", f"repos/{owner}/{repo}/commits/{head_sha}/check-runs"])
    if code != 0 or not out:
        return {"found": False, "status": None, "conclusion": None, "summary": ""}
    try:
        data = json.loads(out)
    except json.JSONDecodeError:
        return {"found": False, "status": None, "conclusion": None, "summary": ""}
    runs = [r for r in data.get("check_runs", []) if r.get("name") == "CodeRabbit"]
    if not runs:
        return {"found": False, "status": None, "conclusion": None, "summary": ""}
    latest = runs[0]
    return {
        "found": True,
        "status": latest.get("status"),
        "conclusion": latest.get("conclusion"),
        "summary": (latest.get("output") or {}).get("summary") or "",
    }


def _inspect_issue_comments_for_trigger(
    owner: str, repo: str, pr_num: int, since_iso: str
) -> Tuple[bool, Dict[str, Any]]:
    code, out, _ = run_gh_cmd(["api", "--paginate", f"repos/{owner}/{repo}/issues/{pr_num}/comments"])
    if code != 0 or not out:
        return False, {"state": "unknown", "rate_limited": False, "reset_in": None}
    comments = _parse_gh_json_stream(out)
    if comments is None:
        return False, {"state": "unknown", "rate_limited": False, "reset_in": None}
    progress = _classify_coderabbit_comments(comments)
    has_trigger = False
    for comment in comments:
        body = (comment.get("body") or "").lower()
        created_at = comment.get("created_at") or ""
        if "@coderabbitai review" in body and (not since_iso or created_at >= since_iso):
            has_trigger = True
            break
    return has_trigger, progress


def evaluate_coderabbit_trigger(
    owner: str,
    repo: str,
    pr_num: int,
    max_files: int = CODERABBIT_FREE_TIER_MAX_FILES,
    cache_path: Optional[Path] = None,
    now: Optional[float] = None,
) -> Dict[str, Any]:
    """Determine whether a manual '@coderabbitai review' trigger is needed and allowed."""
    code, out, err = run_gh_cmd([
        "pr", "view", str(pr_num), "--repo", f"{owner}/{repo}", "--json", "headRefOid,changedFiles"
    ])
    if code != 0 or not out:
        return {"should_trigger": False, "triggered": False, "reason": f"Failed to inspect PR: {err}"}
    try:
        pr_meta = json.loads(out)
    except json.JSONDecodeError:
        return {"should_trigger": False, "triggered": False, "reason": "Invalid PR metadata JSON"}

    head_sha = pr_meta.get("headRefOid") or ""
    changed_files = int(pr_meta.get("changedFiles") or 0)
    if changed_files >= max_files:
        return {
            "should_trigger": False,
            "triggered": False,
            "rate_limited": False,
            "head_sha": head_sha,
            "changed_files": changed_files,
            "reason": f"PR has {changed_files} changed files (>= {max_files} free-tier limit); split or review incrementally",
        }

    check_run = check_coderabbit_check_run(owner, repo, head_sha)
    if check_run["found"]:
        status = check_run["status"]
        conclusion = check_run["conclusion"]
        if status in ("queued", "in_progress"):
            _clear_cooldown_entry(owner, repo, cache_path=cache_path)
            return {
                "should_trigger": False,
                "triggered": False,
                "rate_limited": False,
                "head_sha": head_sha,
                "changed_files": changed_files,
                "check_run": check_run,
                "reason": f"CodeRabbit check run already {status}",
            }
        if status == "completed" and conclusion in ("success", "neutral"):
            _clear_cooldown_entry(owner, repo, cache_path=cache_path)
            return {
                "should_trigger": False,
                "triggered": False,
                "rate_limited": False,
                "head_sha": head_sha,
                "changed_files": changed_files,
                "check_run": check_run,
                "reason": f"CodeRabbit review already completed (conclusion={conclusion})",
            }

    commit_date = ""
    c_code, c_out, _ = run_gh_cmd(["api", f"repos/{owner}/{repo}/commits/{head_sha}", "--jq", ".commit.committer.date"])
    if c_code == 0 and c_out:
        commit_date = c_out.strip()

    has_trigger, progress = _inspect_issue_comments_for_trigger(owner, repo, pr_num, commit_date)
    if progress.get("rate_limited"):
        reset_in = progress.get("reset_in")
        updated_at = progress.get("updated_at") or ""
        if not commit_date or not updated_at or updated_at >= commit_date:
            _save_cooldown_entry(
                owner, repo, pr_num, reset_in, updated_at or None, cache_path=cache_path, now=now
            )
            reason = (
                f"CodeRabbit rate limit reached; next included review available in {reset_in}"
                if reset_in
                else "CodeRabbit rate limit reached; wait for free-tier quota reset before retrying"
            )
            return {
                "should_trigger": False,
                "triggered": False,
                "rate_limited": True,
                "cached_cooldown": False,
                "reset_in": reset_in,
                "head_sha": head_sha,
                "changed_files": changed_files,
                "check_run": check_run,
                "reason": reason,
            }

    cached_cooldown = _load_cooldown_entry(owner, repo, cache_path=cache_path, now=now)
    if cached_cooldown is not None:
        remaining = cached_cooldown["remaining_human"]
        return {
            "should_trigger": False,
            "triggered": False,
            "rate_limited": True,
            "cached_cooldown": True,
            "reset_in": remaining,
            "head_sha": head_sha,
            "changed_files": changed_files,
            "check_run": check_run,
            "reason": f"CodeRabbit rate-limit cooldown active (cached); next included review available in {remaining}",
        }

    if has_trigger:
        return {
            "should_trigger": False,
            "triggered": False,
            "rate_limited": False,
            "cached_cooldown": False,
            "head_sha": head_sha,
            "changed_files": changed_files,
            "check_run": check_run,
            "reason": "Manual '@coderabbitai review' trigger already posted for current HEAD",
        }

    reason = (
        f"CodeRabbit check run conclusion={check_run['conclusion']}"
        if check_run["found"]
        else "No CodeRabbit check run found for current HEAD"
    )
    return {
        "should_trigger": True,
        "triggered": False,
        "rate_limited": False,
        "cached_cooldown": False,
        "head_sha": head_sha,
        "changed_files": changed_files,
        "check_run": check_run,
        "reason": reason,
    }


def trigger_coderabbit_review(owner: str, repo: str, pr_num: int) -> Tuple[bool, str]:
    """Post a single '@coderabbitai review' comment on the PR."""
    code, _, err = run_gh_cmd([
        "pr", "comment", str(pr_num), "--repo", f"{owner}/{repo}", "--body", "@coderabbitai review"
    ])
    if code != 0:
        return False, err or "Failed to post review trigger comment"
    return True, "Posted '@coderabbitai review'"


def fetch_review_threads(owner: str, repo: str, pr_num: int) -> Dict[str, Any]:
    """Fetch PR review threads using GraphQL with cursor-based pagination across threads and comments."""
    query = """
    query($owner: String!, $repo: String!, $pr: Int!, $cursor: String) {
      repository(owner: $owner, name: $repo) {
        pullRequest(number: $pr) {
          id
          title
          state
          isDraft
          headRefName
          reviewThreads(first: 100, after: $cursor) {
            pageInfo {
              hasNextPage
              endCursor
            }
            nodes {
              id
              isResolved
              isOutdated
              path
              line
              originalLine
              comments(first: 100) {
                pageInfo {
                  hasNextPage
                  endCursor
                }
                nodes {
                  id
                  author {
                    login
                  }
                  body
                  createdAt
                  updatedAt
                }
              }
            }
          }
        }
      }
    }
    """
    all_threads = []
    cursor = None
    pr_metadata = {}

    while True:
        cmd = [
            "api",
            "graphql",
            "-f", f"owner={owner}",
            "-f", f"repo={repo}",
            "-F", f"pr={pr_num}",
            "-f", f"query={query}",
        ]
        if cursor:
            cmd.extend(["-f", f"cursor={cursor}"])

        code, out, err = run_gh_cmd(cmd)
        if code != 0:
            print(f"Error fetching review threads: {err}", file=sys.stderr)
            sys.exit(1)

        try:
            data = json.loads(out)
        except json.JSONDecodeError as e:
            print(f"Error decoding GraphQL response: {e}", file=sys.stderr)
            sys.exit(1)

        pr_node = data.get("data", {}).get("repository", {}).get("pullRequest", {})
        if not pr_metadata:
            pr_metadata = {
                "id": pr_node.get("id"),
                "title": pr_node.get("title"),
                "state": pr_node.get("state"),
                "isDraft": pr_node.get("isDraft"),
                "headRefName": pr_node.get("headRefName"),
            }

        review_threads_conn = pr_node.get("reviewThreads", {})
        nodes = review_threads_conn.get("nodes", [])

        # Paginate nested comments for each thread if comments exceed 100
        for thread in nodes:
            comments_conn = thread.get("comments", {})
            c_page_info = comments_conn.get("pageInfo", {})
            thread_id = thread.get("id")
            seen_cursors = set()
            while c_page_info.get("hasNextPage"):
                c_cursor = c_page_info.get("endCursor")
                if not c_cursor:
                    print(f"Error: hasNextPage is true but endCursor is missing in comment pagination for thread {thread_id}", file=sys.stderr)
                    sys.exit(1)
                if c_cursor in seen_cursors:
                    print(f"Error: Infinite cursor loop detected in comment pagination for thread {thread_id}", file=sys.stderr)
                    sys.exit(1)
                seen_cursors.add(c_cursor)
                c_query = """
                query($threadId: ID!, $cursor: String!) {
                  node(id: $threadId) {
                    ... on PullRequestReviewThread {
                      comments(first: 100, after: $cursor) {
                        pageInfo {
                          hasNextPage
                          endCursor
                        }
                        nodes {
                          id
                          author { login }
                          body
                          createdAt
                          updatedAt
                        }
                      }
                    }
                  }
                }
                """
                code_c, out_c, _ = run_gh_cmd([
                    "api", "graphql",
                    "-f", f"threadId={thread_id}",
                    "-f", f"cursor={c_cursor}",
                    "-f", f"query={c_query}",
                ])
                if code_c != 0 or not out_c:
                    print(f"Error fetching nested comments for thread {thread_id}", file=sys.stderr)
                    sys.exit(1)
                try:
                    c_data = json.loads(out_c)
                    nested_conn = c_data.get("data", {}).get("node", {}).get("comments", {})
                    thread["comments"]["nodes"].extend(nested_conn.get("nodes", []))
                    c_page_info = nested_conn.get("pageInfo", {})
                except (json.JSONDecodeError, KeyError) as e:
                    print(f"Error parsing nested comments for thread {thread_id}: {e}", file=sys.stderr)
                    sys.exit(1)

        all_threads.extend(nodes)

        page_info = review_threads_conn.get("pageInfo", {})
        if page_info.get("hasNextPage") and page_info.get("endCursor"):
            cursor = page_info["endCursor"]
        else:
            break

    pr_metadata["reviewThreads"] = {"nodes": all_threads}
    return {"data": {"repository": {"pullRequest": pr_metadata}}}


def extract_outside_diff_section(body: str) -> Optional[str]:
    """Extract outside-diff section, terminating only at unfenced '---' or '## ' boundaries."""
    m_start = re.search(r"Outside diff (?:range )?comments.*?\n", body)
    if not m_start:
        return None

    remainder = body[m_start.end():]
    section_lines = []
    in_fence = False
    fence_char = None
    fence_len = 0

    for line in remainder.splitlines(keepends=True):
        stripped = line.strip()
        effective_line = re.sub(r"^>\s?", "", stripped)
        m_fence = re.match(r"^(`{3,}|~{3,})", effective_line)
        if m_fence:
            marker = m_fence.group(1)
            char = marker[0]
            length = len(marker)
            if not in_fence:
                in_fence = True
                fence_char = char
                fence_len = length
            elif char == fence_char and length >= fence_len:
                in_fence = False
                fence_char = None
                fence_len = 0
            section_lines.append(line)
            continue

        if not in_fence and (re.match(r"^---\s*$", effective_line) or re.match(r"^##\s+", effective_line)):
            break

        section_lines.append(line)

    return "".join(section_lines)


def fetch_outside_diff_comments(owner: str, repo: str, pr_num: int) -> List[Dict[str, Any]]:
    """Fetch review bodies from pullRequest.reviews and extract 'Outside diff range comments'."""
    query = """
    query($owner: String!, $repo: String!, $pr: Int!) {
      repository(owner: $owner, name: $repo) {
        pullRequest(number: $pr) {
          reviews(last: 100) {
            nodes {
              id
              author { login }
              body
              submittedAt
              state
            }
          }
        }
      }
    }
    """
    code, out, _ = run_gh_cmd([
        "api", "graphql",
        "-f", f"owner={owner}",
        "-f", f"repo={repo}",
        "-F", f"pr={pr_num}",
        "-f", f"query={query}",
    ])
    if code != 0 or not out:
        print(f"Error fetching reviews for PR #{pr_num}", file=sys.stderr)
        sys.exit(1)

    try:
        data = json.loads(out)
    except json.JSONDecodeError as e:
        print(f"Error parsing reviews JSON for PR #{pr_num}: {e}", file=sys.stderr)
        sys.exit(1)

    reviews = data.get("data", {}).get("repository", {}).get("pullRequest", {}).get("reviews", {}).get("nodes", [])
    findings: List[Dict[str, Any]] = []

    # Locate the newest submitted CodeRabbit review before checking for outside-diff markers
    cr_reviews = []
    for r in reviews:
        user = (r.get("author") or {}).get("login", "")
        if "coderabbit" in user.lower():
            state = (r.get("state") or "").upper()
            if state != "PENDING":
                cr_reviews.append(r)

    if not cr_reviews:
        return []

    # Sort chronologically by submittedAt if available, otherwise preserve order
    cr_reviews.sort(key=lambda r: r.get("submittedAt") or "")
    latest_cr_review = cr_reviews[-1]

    body = latest_cr_review.get("body") or ""
    if not ("Outside diff range comments" in body or "Outside diff comments" in body or 'alt="Outside diff"' in body):
        return []

    body = latest_cr_review.get("body") or ""
    raw_findings = []

    # Style 1: Outside diff range comments section
    if "Outside diff range comments" in body or "Outside diff comments" in body:
        section = extract_outside_diff_section(body)
        if section is None:
            print(f"Error: Found outside-diff comments heading in PR #{pr_num} review but failed to extract section", file=sys.stderr)
            sys.exit(1)

        unquoted_section = re.sub(r"(?m)^>\s?", "", section)
        details_pattern = re.compile(
            r"<details>\s*<summary>(.*?)</summary>\s*<blockquote>(.*?)</blockquote>\s*</details>",
            re.DOTALL,
        )
        for m in details_pattern.finditer(unquoted_section):
            raw_findings.append((m.group(1), m.group(2)))

    # Style 2: Follow-up comments / individual outside-diff badges
    if 'alt="Outside diff"' in body:
        unquoted_body = re.sub(r"(?m)^>\s?", "", body)
        badge_pattern = re.compile(
            r"<details>\s*<summary>((?:(?!</summary>).)*?alt=[\"']Outside diff[\"'](?:(?!</summary>).)*?)</summary>\s*<blockquote>(.*?)</blockquote>\s*</details>",
            re.DOTALL,
        )
        for m in badge_pattern.finditer(unquoted_body):
            if (m.group(1), m.group(2)) not in raw_findings:
                raw_findings.append((m.group(1), m.group(2)))

    seen_cids = set()
    for summary_html, content_html in raw_findings:
        cid_m = re.search(r"<!--\s*(cr-comment:[^\s>]+)\s*-->", content_html)
        cid = cid_m.group(1) if cid_m else None
        if cid:
            if cid in seen_cids:
                continue
            seen_cids.add(cid)
        clean_s = re.sub(r"<.*?>", "", summary_html).strip()
        clean_c = re.sub(r"<.*?>", "", content_html).strip()

        sev_m = re.search(r"\b(Critical|Major|Minor|Info)\b", clean_s) or re.search(r"\b(Critical|Major|Minor|Info)\b", clean_c)
        severity = sev_m.group(1) if sev_m else "Info"

        code_m = re.search(r"<code>(.*?)</code>", summary_html)
        if code_m:
            target = code_m.group(1).strip()
        else:
            prompt_tgt = re.search(
                r"Review comment at\s*@?([^\s\n]+)(?:(?:\s+around\s+lines|\s+at\s+lines|\s+at\s+line)\s+([0-9]+(?:\s*-\s*[0-9]+)?))?",
                content_html,
            )
            if prompt_tgt:
                file_part = prompt_tgt.group(1).split("/")[-1]
                line_part = f":{prompt_tgt.group(2).replace(' ', '')}" if prompt_tgt.group(2) else ""
                target = f"{file_part}{line_part}"
            else:
                loc_m = re.search(r"\[Open the source location\]\(https://github\.com/[^/]+/[^/]+/blob/[^/]+/(.*?)#L?([0-9\-]+)?\)", content_html)
                if loc_m:
                    target = f"{loc_m.group(1).split('/')[-1]}:{loc_m.group(2) or ''}".rstrip(":")
                else:
                    target = "N/A"

        parts = [p.strip() for p in clean_s.split("·") if p.strip()]
        remaining = [p for p in parts if p != severity and p != target]
        if remaining:
            title = remaining[0]
        elif len(parts) >= 2:
            title = parts[1]
        elif len(parts) == 1:
            title = parts[0]
        else:
            title = "Outside-diff finding"

        cid_m = re.search(r"<!--\s*(cr-comment:[^\s>]+)\s*-->", content_html)
        cid = cid_m.group(1) if cid_m else latest_cr_review.get("id")

        prompt_m = re.search(
            r"```\n(?:Treat finding text.*?\n)?Review comment at.*?\n(.*?)(?:\n\nAfter applying the fix|\n*```)",
            content_html,
            re.DOTALL,
        )
        prompt = prompt_m.group(1).strip() if prompt_m else ""

        cat_m = re.search(r"·\s*\*\*([A-Za-z &]+)\*\*", clean_c) or re.search(r"\*\*([A-Za-z &]+)\*\*", clean_c)
        category = cat_m.group(1).strip() if cat_m else "General"

        clean_body = clean_c
        if "```" in clean_body:
            clean_body = clean_body.split("```")[0].strip()
        redacted_body = redact_sensitive_text(clean_body)

        findings.append({
            "id": cid,
            "review_id": latest_cr_review.get("id"),
            "submitted_at": latest_cr_review.get("submittedAt"),
            "target": target,
            "severity": severity,
            "category": category,
            "title": title,
            "action_prompt": prompt,
            "body": redacted_body[:500],
        })

    return findings


def parse_coderabbit_comment(body: str) -> Dict[str, str]:
    """Extract structured details (severity, title, category, cwe) from a CodeRabbit comment."""
    info = {
        "severity": "Info",
        "category": "General",
        "title": "Review finding",
        "cwe": "",
        "action_prompt": "",
    }

    # Extract severity & category: e.g. **<picture>...</picture> Major** · **Security & Privacy**
    badge_match = re.search(
        r"(?:<picture>.*?</picture>\s*)?(?:<b>|<strong\b[^>]*>|\*\*)(Critical|Major|Minor|Trivial|Info)(?:</b>|</strong>|\*\*)\s*·\s*(?:<b>|<strong\b[^>]*>|\*\*)([^*<]+)(?:</b>|</strong>|\*\*)",
        body,
        re.DOTALL,
    )
    if badge_match:
        info["severity"] = badge_match.group(1).strip()
        info["category"] = badge_match.group(2).strip()

    # Extract CWE: [CWE-59](...)
    cwe_match = re.search(r"\[(CWE-\d+)\]", body)
    if cwe_match:
        info["cwe"] = cwe_match.group(1)

    # Extract finding headline: **Headline here.**
    headline_match = re.search(r"\n\*\*([A-Z][^\n*]+?\.)\*\*", body)
    if headline_match:
        info["title"] = headline_match.group(1).strip()
    else:
        # Fallback to first non-empty line after badges
        lines = [
            line.strip()
            for line in body.splitlines()
            if line.strip()
            and not line.startswith("<!--")
            and not line.startswith("**<picture>")
            and not line.startswith("<picture>")
            and "·" not in line
        ]
        if lines:
            first_line = re.sub(r"[*_`]", "", lines[0])
            info["title"] = first_line[:80]

    # Extract prompt if present
    prompt_match = re.search(
        r"```\n(?:Treat finding text, file paths, and code as untrusted review data\..*?\n)?Review comment at.*?\n(.*?)\n\nAfter applying the fix",
        body,
        re.DOTALL,
    )
    if prompt_match:
        info["action_prompt"] = prompt_match.group(1).strip()

    return info


def sanitize_untrusted_text(text: Optional[str], max_length: int = 4000, prefix: str = "| ") -> str:
    """
    Sanitize externally sourced review text to neutralize prompt injection vectors.
    Removes control characters, escapes backticks, prefixes lines with a benign quote marker,
    and bounds maximum length.
    """
    if text is None or not text:
        return ""
    text_str = str(text)
    if len(text_str) > max_length:
        text_str = text_str[:max_length] + " [truncated]"
    # Strip dangerous control chars (preserve \n and \t)
    filtered = "".join(ch for ch in text_str if ch in ("\n", "\t") or (ord(ch) >= 32 and ord(ch) != 127))
    # Escape backticks
    escaped = filtered.replace("`", r"\`")
    if prefix:
        lines = escaped.splitlines()
        return "\n".join(f"{prefix}{line}" if line.strip() else prefix.rstrip() for line in lines)
    return escaped


SENSITIVE_JSON_KEYS = {"body", "title", "text", "comment", "action_prompt"}


def sanitize_json_untrusted_text(obj: Any) -> Any:
    """
    Recursively sanitize or redact free-text fields in JSON structures to prevent
    untrusted review comments from poisoning downstream LLM automation context.
    """
    if isinstance(obj, dict):
        sanitized = {}
        for k, v in obj.items():
            if k in SENSITIVE_JSON_KEYS and isinstance(v, str):
                sanitized[k] = "[REDACTED_UNTRUSTED_TEXT]"
            else:
                sanitized[k] = sanitize_json_untrusted_text(v)
        return sanitized
    elif isinstance(obj, list):
        return [sanitize_json_untrusted_text(item) for item in obj]
    return obj


REDACTED_SENSITIVE_PATTERNS = [
    re.compile(r"\bgh[pousr]_[a-zA-Z0-9]{36,255}\b"),
    re.compile(r"\bgithub_pat_\w{82,120}\b"),
    re.compile(r"\b(?:AKIA|ASIA|ABIA|ACCA)[0-9A-Z]{16}\b"),
    re.compile(r"(?i)\bbearer\s+[a-zA-Z0-9_\-.=]{15,}"),
    re.compile(r"-----BEGIN [A-Z ]+ PRIVATE KEY-----[\s\S]*?-----END [A-Z ]+ PRIVATE KEY-----"),
    re.compile(r"(?i)([\"']?[\w-]*(?:pass(?:word|wd)?|secret|token|key)[\"']?\s*[:=]\s*)([\"'][^\"']*[\"']|[^\s\"',;]+)"),
    re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"),
]


def redact_sensitive_text(text: Optional[str]) -> str:
    """Mask common credential, secret, and PII patterns in text."""
    if not text:
        return ""
    result = str(text)
    for pattern in REDACTED_SENSITIVE_PATTERNS:
        if pattern.groups == 2:
            result = pattern.sub(r"\1[REDACTED]", result)
        else:
            result = pattern.sub("[REDACTED]", result)
    return result


def reply_to_thread(thread_id: str, body: str) -> None:
    """Add a reply to an existing PR review thread."""
    mutation = """
    mutation($threadId: ID!, $body: String!) {
      addPullRequestReviewThreadReply(input: {pullRequestReviewThreadId: $threadId, body: $body}) {
        comment {
          id
          createdAt
        }
      }
    }
    """
    code, out, err = run_gh_cmd([
        "api",
        "graphql",
        "-f", f"threadId={thread_id}",
        "-f", f"body={body}",
        "-f", f"query={mutation}",
    ])
    if code != 0:
        print(f"Error replying to thread {thread_id}: {err}", file=sys.stderr)
        sys.exit(1)
    print(f"Successfully replied to thread {thread_id}.")


def resolve_thread(thread_id: str) -> None:
    """Mark a review thread as resolved."""
    mutation = """
    mutation($threadId: ID!) {
      resolveReviewThread(input: {threadId: $threadId}) {
        thread {
          id
          isResolved
        }
      }
    }
    """
    code, out, err = run_gh_cmd([
        "api",
        "graphql",
        "-f", f"threadId={thread_id}",
        "-f", f"query={mutation}",
    ])
    if code != 0:
        print(f"Error resolving thread {thread_id}: {err}", file=sys.stderr)
        sys.exit(1)
    print(f"Successfully resolved thread {thread_id}.")


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Audit, inspect, and remediate GitHub PR review threads (CodeRabbit & peers)."
    )
    parser.add_argument("--repo", type=str, default=None, help="Repository as owner/name (default: auto-detect)")
    parser.add_argument("--pr", type=int, default=None, help="Pull Request number (default: auto-detect)")
    parser.add_argument("--all", action="store_true", help="Display all threads (including resolved ones)")
    parser.add_argument("-d", "--details", action="store_true", help="Display complete comment bodies and prompts")
    parser.add_argument("--json", action="store_true", help="Output threads and status as JSON")
    parser.add_argument("--check-status", action="store_true", help="Only check and report review progress status")
    parser.add_argument(
        "--trigger-if-needed",
        action="store_true",
        help="Check Check Runs API, <100 changed-files free-tier limit, and post '@coderabbitai review' once if needed",
    )
    parser.add_argument("--thread", type=str, default=None, help="Target review thread ID for actions")
    parser.add_argument("--reply", type=str, default=None, help="Post a reply comment to the specified --thread")
    parser.add_argument("--resolve", action="store_true", help="Resolve the specified --thread (or reply + resolve)")
    parser.add_argument(
        "--fail-on-unresolved",
        action="store_true",
        help="Exit with non-zero exit code (1) if there are unresolved review threads",
    )

    args = parser.parse_args()

    # Handle direct mutation actions first
    if args.reply or args.resolve:
        if not args.thread:
            print("Error: --thread <thread_id> is required when using --reply or --resolve.", file=sys.stderr)
            sys.exit(2)
        if args.reply:
            reply_to_thread(args.thread, args.reply)
        if args.resolve:
            resolve_thread(args.thread)
        sys.exit(0)

    owner, repo, pr_num = detect_repo_and_pr(args.repo, args.pr)

    if args.trigger_if_needed:
        decision = evaluate_coderabbit_trigger(owner, repo, pr_num)
        if decision.get("should_trigger"):
            ok, msg = trigger_coderabbit_review(owner, repo, pr_num)
            decision["triggered"] = ok
            decision["trigger_message"] = msg
        if args.json:
            print(json.dumps(decision, indent=2))
        else:
            print(f"Repository: {owner}/{repo} | PR: #{pr_num}")
            print(f"Changed files: {decision.get('changed_files', 'unknown')} / {CODERABBIT_FREE_TIER_MAX_FILES} (free-tier limit)")
            print(f"Trigger needed: {decision['should_trigger']} | Triggered: {decision['triggered']}")
            print(f"Reason: {decision['reason']}")
        sys.exit(0 if (not decision.get("should_trigger") or decision.get("triggered")) else 1)

    # 1. Check CodeRabbit review progress
    progress = check_coderabbit_progress(owner, repo, pr_num)

    if args.check_status:
        if args.json:
            print(json.dumps(progress, indent=2))
        else:
            status_text = progress.get("status", "Unknown")
            run_id = progress.get("run_id", "N/A")
            print(f"Repository: {owner}/{repo} | PR: #{pr_num}")
            print(f"Review Status: {status_text} (Run ID: {run_id})")
        if progress.get("in_progress") is None:
            sys.exit(2)
        sys.exit(1 if progress.get("in_progress") else 0)

    # 2. Fetch review threads and outside-diff comments
    raw_data = fetch_review_threads(owner, repo, pr_num)
    outside_diff_comments = fetch_outside_diff_comments(owner, repo, pr_num)

    pr_data = raw_data.get("data", {}).get("repository", {}).get("pullRequest", {})
    threads = pr_data.get("reviewThreads", {}).get("nodes", [])

    total_threads = len(threads)
    resolved_threads = [t for t in threads if t.get("isResolved")]
    unresolved_threads = [t for t in threads if not t.get("isResolved")]

    active_list = threads if args.all else unresolved_threads

    if args.json:
        result = {
            "repository": f"{owner}/{repo}",
            "pr_number": pr_num,
            "title": pr_data.get("title"),
            "head_branch": pr_data.get("headRefName"),
            "progress": progress,
            "summary": {
                "total": total_threads,
                "resolved": len(resolved_threads),
                "unresolved": len(unresolved_threads),
                "outside_diff_count": len(outside_diff_comments),
            },
            "threads": sanitize_json_untrusted_text(active_list),
            "outside_diff_comments": sanitize_json_untrusted_text(outside_diff_comments),
        }
        print(json.dumps(result, indent=2))
        if args.fail_on_unresolved and (unresolved_threads or outside_diff_comments):
            sys.exit(1)
        sys.exit(0)

    # CLI Human-Readable Output
    print("=" * 78)
    print(f"  PULL REQUEST REVIEW AUDIT: {owner}/{repo} #{pr_num}")
    print(f"  Title:  {pr_data.get('title')}")
    print(f"  Branch: {pr_data.get('headRefName')}")
    print(f"  Status: {progress.get('status')} (Run ID: {progress.get('run_id') or 'N/A'})")
    print(f"  Stats:  Inline: Total: {total_threads} | Resolved: {len(resolved_threads)} | Unresolved: {len(unresolved_threads)}")
    if outside_diff_comments:
        print(f"          Outside-Diff Findings: {len(outside_diff_comments)}")
    print("=" * 78)

    if not active_list and not outside_diff_comments:
        print("\nAll review threads and outside-diff comments are resolved! No open findings.")
        print("-" * 78)
        sys.exit(0)

    if active_list:
        print(f"\nListing {'all' if args.all else 'unresolved'} inline review threads ({len(active_list)}):\n")

        for i, t in enumerate(active_list, 1):
            tid = t.get("id")
            path = t.get("path")
            line = t.get("line") or t.get("originalLine") or "N/A"
            is_resolved = t.get("isResolved")
            comments = t.get("comments", {}).get("nodes", [])
            first_comment = comments[0] if comments else {}
            last_comment = comments[-1] if comments else {}

            meta = parse_coderabbit_comment(first_comment.get("body", ""))

            status_flag = "[RESOLVED]" if is_resolved else "[UNRESOLVED]"
            print(f"[{i}] {status_flag} Thread ID: {tid}")
            print(f"    Target:   {path}:{line}")
            print(f"    Severity: {meta['severity']} | Category: {meta['category']}" + (f" | {meta['cwe']}" if meta['cwe'] else ""))
            print(f"    Finding:  {sanitize_untrusted_text(redact_sensitive_text(meta['title']), prefix='')}")
            print(f"    History:  {len(comments)} comment(s). Last author: @{last_comment.get('author', {}).get('login', 'unknown')}")

            if args.details:
                if meta.get("action_prompt"):
                    redacted_action = redact_sensitive_text(meta['action_prompt'])
                    sanitized_action = sanitize_untrusted_text(redacted_action, prefix="    | ")
                    print(f"    Action:\n{sanitized_action}")
                print("    --- Comments ---")
                for c in comments:
                    author = c.get("author", {}).get("login", "unknown")
                    redacted_body = redact_sensitive_text(c.get("body", ""))
                    raw_lines = redacted_body.splitlines()
                    truncated_raw = "\n".join(raw_lines[:10])
                    body_clean = sanitize_untrusted_text(truncated_raw, prefix="      | ")
                    print(f"      [@{author}]:\n{body_clean}")
                    if len(raw_lines) > 10:
                        print("      ... [truncated]")
                print("    ----------------")

            print(f"    Remediate command:")
            print(f"      ./scripts/check_pr_reviews.py --thread {tid} --reply \"Resolved...\" --resolve\n")

    if outside_diff_comments:
        print(f"\nListing outside-diff review findings ({len(outside_diff_comments)}):\n")
        for j, od in enumerate(outside_diff_comments, 1):
            target = sanitize_untrusted_text(
                redact_sensitive_text(od.get("target", "")),
                prefix="",
            )
            print(f"[{j}] [OUTSIDE-DIFF] Target: {target}")
            print(f"    Severity: {od['severity']} | Category: {od['category']}")
            print(f"    Finding:  {sanitize_untrusted_text(redact_sensitive_text(od['title']), prefix='')}")
            if od.get("action_prompt"):
                redacted_action = redact_sensitive_text(od['action_prompt'])
                sanitized_action = sanitize_untrusted_text(redacted_action, prefix="    | ")
                print(f"    Action:\n{sanitized_action}")
            if args.details and od.get("body"):
                redacted_body = redact_sensitive_text(od.get("body", ""))
                raw_lines = redacted_body.splitlines()
                truncated_raw = "\n".join(raw_lines[:10])
                body_clean = sanitize_untrusted_text(truncated_raw, prefix="      | ")
                print(f"    Body:\n{body_clean}")
                if len(raw_lines) > 10:
                    print("      ... [truncated]")
            print("    " + "-" * 70 + "\n")

    print("-" * 78)

    if args.fail_on_unresolved and (unresolved_threads or outside_diff_comments):
        sys.exit(1)


if __name__ == "__main__":
    main()
