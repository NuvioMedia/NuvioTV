#!/usr/bin/env python3
"""Turns an upstream Nuvio checkout into the "Nuvio Ev" build, at build time only.

Done here instead of in committed edits so that rebasing onto upstream never conflicts on
build.gradle.kts or strings.xml.
"""
import glob
import os
import re
import subprocess
import sys

repo = sys.argv[1] if len(sys.argv) > 1 else "owner/repo"
owner, name = repo.split("/", 1)
gradle = "app/build.gradle.kts"
src = open(gradle, encoding="utf-8", newline="").read()

upstream_version = re.search(r'versionName\s*=\s*"([^"]+)"', src).group(1)
m = re.match(r"(\d+)\.(\d+)", upstream_version)
major, minor = (m.group(1), m.group(2)) if m else ("1", "0")
# Monotonic across upstream bumps and our own rebuilds.
count = int(subprocess.check_output(["git", "rev-list", "--count", "HEAD"]).decode().strip())
version = f"{major}.{minor}.{count}"
version_code = 2_000_000 + count

def sub(pattern, repl, text, required=True):
    new, n = re.subn(pattern, repl, text)
    if required and n == 0:
        sys.exit(f"apply_identity: pattern not found: {pattern}")
    return new

src = sub(r'applicationId\s*=\s*"com\.nuvio\.tv"', 'applicationId = "com.nuvio.tv.ev"', src)
src = sub(r'versionCode\s*=\s*\d+', f"versionCode = {version_code}", src)
src = sub(r'versionName\s*=\s*"[^"]+"', f'versionName = "{version}"', src)
src = sub(r'buildConfigField\("String", "GITHUB_OWNER", "\\"[^"\\]*\\""\)',
          f'buildConfigField("String", "GITHUB_OWNER", "\\\\"{owner}\\\\"")', src)
src = sub(r'buildConfigField\("String", "GITHUB_REPO", "\\"[^"\\]*\\""\)',
          f'buildConfigField("String", "GITHUB_REPO", "\\\\"{name}\\\\"")', src)
# The TV is 32-bit only; one small APK builds faster and keeps the updater simple.
src = sub(r'include\("armeabi-v7a", "arm64-v8a", "x86", "x86_64"\)', 'include("armeabi-v7a")', src)
src = sub(r'isUniversalApk\s*=\s*true', "isUniversalApk = false", src)
open(gradle, "w", encoding="utf-8", newline="").write(src)

for path in glob.glob("app/src/*/res/values*/strings.xml"):
    s = open(path, encoding="utf-8", newline="").read()
    s2 = re.sub(r'(<string name="app_name"[^>]*>)([^<]*)(</string>)', r"\1Nuvio Ev\3", s)
    if s2 != s:
        open(path, "w", encoding="utf-8", newline="").write(s2)

out = os.environ.get("GITHUB_OUTPUT")
if out:
    with open(out, "a") as f:
        f.write(f"version={version}\nupstream={upstream_version}\n")
print(f"Nuvio Ev {version} (code {version_code}) from upstream {upstream_version} -> {repo}")
