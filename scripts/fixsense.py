#!/usr/bin/env python3
"""FixSense AI: analyze failed Build APK logs and open a PR with a fix proposal."""
import json
import os
import subprocess
import sys
import urllib.request

API_URL = os.environ.get("FIXSENSE_API_URL", "https://api.openai.com/v1/chat/completions").rstrip("/")
MODEL = os.environ.get("FIXSENSE_MODEL", "gpt-4o-mini")
API_KEY = os.environ.get("FIXSENSE_API_KEY", "")
GH_TOKEN = os.environ.get("GITHUB_TOKEN", "")
RUN_ID = os.environ.get("RUN_ID", "unknown")
HEAD_BRANCH = os.environ.get("HEAD_BRANCH", "main")

if not API_KEY:
    print("FIXSENSE_API_KEY is not set; skipping AI analysis.")
    sys.exit(0)

log = ""
if os.path.exists("failed.log"):
    with open("failed.log", "r", errors="ignore") as f:
        log = f.read()[-24000:]

prompt = (
    "You are FixSense, an Android/Gradle CI auto-fix assistant.\n"
    "Analyze the following failed GitHub Actions log for the Gap Android project and produce:\n"
    "1. Root cause (short).\n"
    "2. Exact files and lines to change.\n"
    "3. A concrete unified diff or code snippet that fixes the failure.\n"
    "Be concise and do not invent unrelated changes.\n\n"
    "=== FAILED LOG ===\n" + log
)

payload = {
    "model": MODEL,
    "messages": [
        {"role": "system", "content": "You fix Android Gradle CI failures. Reply in Markdown."},
        {"role": "user", "content": prompt},
    ],
    "temperature": 0.2,
}
req = urllib.request.Request(
    API_URL,
    data=json.dumps(payload).encode("utf-8"),
    headers={
        "Authorization": "Bearer " + API_KEY,
        "Content-Type": "application/json",
    },
    method="POST",
)
try:
    with urllib.request.urlopen(req, timeout=180) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    analysis = data["choices"][0]["message"]["content"]
except Exception as e:
    print("FixSense API error:", e)
    sys.exit(1)

report = (
    "# FixSense AI auto-fix proposal\n\n"
    f"Failed run: `{RUN_ID}` on `{HEAD_BRANCH}`\n\n"
    + analysis
    + "\n"
)
with open("fixsense-report.md", "w", encoding="utf-8") as f:
    f.write(report)

branch = f"fixsense/auto-fix-{RUN_ID}"
subprocess.run(["git", "config", "user.name", "FixSense AI"], check=True)
subprocess.run(["git", "config", "user.email", "fixsense@users.noreply.github.com"], check=True)
subprocess.run(["git", "checkout", "-b", branch], check=True)
subprocess.run(["git", "add", "fixsense-report.md"], check=True)
subprocess.run(["git", "commit", "-m", f"FixSense: propose fix for run {RUN_ID}"], check=True)
subprocess.run(["git", "push", "--set-upstream", "origin", branch], check=True)

env = os.environ.copy()
env["GH_TOKEN"] = GH_TOKEN
subprocess.run(
    [
        "gh", "pr", "create",
        "--base", HEAD_BRANCH,
        "--head", branch,
        "--title", f"FixSense AI: fix failed build {RUN_ID}",
        "--body", report[:6000],
    ],
    env=env,
    check=True,
)
print("FixSense PR created.")
