#!/usr/bin/env python3
"""
Optional autonomous cloud improvement step for PanamaMatrix (GitHub Actions).

Uses only Python stdlib + GEMINI_API_KEY from environment secrets.
- Inspects existing repository files & recent git history.
- Requests ONE small, meaningful, verified code/UI/perf/test improvement.
- Applies changes strictly inside allowed paths (never touches .github/ or secrets).
- Runs `mvn -B test`; automatically reverts everything if compilation or tests fail.
- Writes target/ai-commit-msg.txt only when genuine passing changes exist.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

ALLOWED_PREFIXES = (
    "src/main/java/",
    "src/main/resources/",
    "src/test/java/",
    "README.md",
    "BENCHMARK_RESULTS.md",
    "TECHNICAL_EXPLANATION.md",
    "ARCHITECTURE.md",
    "SETUP_GUIDE.md",
)

FORBIDDEN_SUBSTRINGS = ("..", ".github/", ".git/", "secrets", "credentials")


def run(cmd: list[str], check: bool = True) -> subprocess.CompletedProcess[str]:
    return subprocess.run(cmd, check=check, text=True, capture_output=True)


def is_allowed(rel_path: str) -> bool:
    norm = rel_path.replace("\\", "/").lstrip("./")
    if any(bad in norm for bad in FORBIDDEN_SUBSTRINGS):
        return False
    return any(norm == p or norm.startswith(p) for p in ALLOWED_PREFIXES)


def collect_context() -> str:
    log = run(["git", "log", "--oneline", "-10"]).stdout.strip()
    files = sorted(
        str(p.as_posix())
        for p in Path("src").rglob("*")
        if p.is_file() and p.suffix in {".java", ".html"}
    )
    key_files = [
        "src/main/java/com/panamamatrix/simulation/MonteCarloEngine.java",
        "src/main/java/com/panamamatrix/pricing/VectorizedPricingEngine.java",
        "src/main/java/com/panamamatrix/web/DashboardServer.java",
        "src/main/resources/dashboard.html",
    ]
    snippets = []
    for kf in key_files:
        path = Path(kf)
        if path.is_file():
            content = path.read_text(encoding="utf-8")
            if len(content) <= 18_000:
                snippets.append(f"--- FILE: {kf} ---\n{content}")
    return (
        f"Recent commits:\n{log}\n\n"
        f"Source files ({len(files)}):\n" + "\n".join(files) + "\n\n"
        + "\n\n".join(snippets)
    )


def discover_models(api_key: str, preferred: str) -> list[str]:
    url = f"https://generativelanguage.googleapis.com/v1beta/models?key={api_key}"
    available: list[str] = []
    try:
        with urllib.request.urlopen(url, timeout=30) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        for m in data.get("models", []):
            methods = m.get("supportedGenerationMethods") or []
            name = (m.get("name") or "").removeprefix("models/")
            if "generateContent" in methods and "gemini" in name:
                if any(bad in name for bad in ("-tts", "image", "robotics", "computer-use", "embedding")):
                    continue
                available.append(name)
    except Exception as e:
        print(f"Model discovery warning: {e}", file=sys.stderr)

    ordered: list[str] = []
    for candidate in [preferred, "gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"]:
        if candidate and (not available or candidate in available) and candidate not in ordered:
            ordered.append(candidate)
    for name in available:
        if "flash" in name and name not in ordered:
            ordered.append(name)
    for name in available:
        if name not in ordered:
            ordered.append(name)
    return ordered or [preferred]


def call_gemini(api_key: str, model: str, prompt: str) -> dict:
    models_to_try = discover_models(api_key, model)
    payload = {
        "contents": [{"parts": [{"text": prompt}]}],
        "generationConfig": {
            "responseMimeType": "application/json",
            "temperature": 0.2,
        },
    }
    last_err = None
    for m in models_to_try:
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{m}:generateContent?key={api_key}"
        req = urllib.request.Request(
            url,
            data=json.dumps(payload).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=120) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            text = data["candidates"][0]["content"]["parts"][0]["text"]
            return json.loads(text)
        except urllib.error.HTTPError as e:
            body = e.read().decode("utf-8", errors="replace")[:300]
            last_err = f"HTTP {e.code} on {m}: {body}"
            if e.code in (404, 429, 500, 503):
                continue
            raise RuntimeError(last_err) from e
    raise RuntimeError(last_err or "All Gemini models failed")


def revert_all() -> None:
    run(["git", "checkout", "--", "."], check=False)
    run(["git", "clean", "-fd", "src/"], check=False)


def main() -> int:
    api_key = os.environ.get("GEMINI_API_KEY", "").strip()
    model = os.environ.get("GEMINI_MODEL", "gemini-2.5-flash").strip()
    if not api_key:
        print("GEMINI_API_KEY missing; nothing to do.")
        return 0

    context = collect_context()
    prompt = f"""You are an autonomous Senior Java 25 HPC Engineer improving PanamaMatrix.
Inspect the repository context below and propose ONE small, genuine, high-value improvement
(e.g., better numerical test coverage, SIMD Monte Carlo enhancement, cleaner edge-case handling,
dashboard UX/chart polish, or a small perf optimization). Do NOT break existing APIs or tests.
Return ONLY valid JSON with this exact schema:
{{
  "skip": false,
  "commit_message": "Short imperative commit message",
  "summary": "Brief description of what changed and why",
  "edits": [
    {{
      "path": "src/test/java/...",
      "content": "FULL replacement file content"
    }}
  ]
}}
If no safe, meaningful improvement is clear, return {{"skip": true, "reason": "..."}}.
Keep edits focused (1 to 2 files max). Every edited file must be complete and compilable with Java 25.

{context}
"""
    try:
        result = call_gemini(api_key, model, prompt)
    except Exception as e:
        print(f"LLM request failed: {e}", file=sys.stderr)
        return 0

    if result.get("skip"):
        print(f"Skipped: {result.get('reason', 'no meaningful change suggested')}")
        return 0

    edits = result.get("edits") or []
    commit_msg = (result.get("commit_message") or "").strip()
    if not edits or not commit_msg:
        print("No valid edits or commit message returned; skipping.")
        return 0

    applied = []
    for edit in edits[:2]:
        rel = edit.get("path", "")
        content = edit.get("content")
        if not is_allowed(rel) or not isinstance(content, str) or len(content) < 20:
            print(f"Rejected unsafe/invalid edit path: {rel}")
            revert_all()
            return 0
        target = Path(rel)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        applied.append(rel)

    print(f"Applied {len(applied)} file(s): {applied}. Running mvn -B test...")
    test_res = run(["mvn", "-B", "test"], check=False)
    if test_res.returncode != 0:
        print("Tests FAILED after AI edit; reverting changes.")
        print(test_res.stdout[-2000:])
        print(test_res.stderr[-1000:])
        revert_all()
        return 0

    status = run(["git", "status", "--porcelain"]).stdout.strip()
    if not status:
        print("No net file changes after applying edits.")
        return 0

    Path("target").mkdir(exist_ok=True)
    Path("target/ai-commit-msg.txt").write_text(commit_msg + "\n", encoding="utf-8")
    print(f"AI edit PASSED all tests. Ready to commit: {commit_msg}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
