#!/usr/bin/env python3
"""Fast source sanity checks for SWDS Pocket. Does not replace an Android Gradle build."""
from __future__ import annotations
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
errors: list[str] = []
checks = 0

def check(condition: bool, message: str) -> None:
    global checks
    checks += 1
    if not condition:
        errors.append(message)

# XML resources and manifest
xml_files = list(APP.rglob("*.xml"))
for path in xml_files:
    try:
        ET.parse(path)
        check(True, "")
    except Exception as exc:
        check(False, f"Invalid XML {path.relative_to(ROOT)}: {exc}")

# Local Android assets referenced by Kotlin
main_activity = (APP / "java/ru/skywige/swds/MainActivity.kt").read_text(encoding="utf-8")
for asset in re.findall(r'file:///android_asset/([A-Za-z0-9_./-]+)', main_activity):
    check((APP / "assets" / asset).is_file(), f"Missing Android asset: {asset}")

# API signature migration: all direct Api.open calls must pass Context.
for path in (APP / "java").rglob("*.kt"):
    text = path.read_text(encoding="utf-8")
    for match in re.finditer(r"Api\.open\(([^,\n]+),", text):
        first = match.group(1).strip()
        check(first in {"ctx", "this", "act", "applicationContext"}, 
              f"Unexpected Api.open first argument in {path.relative_to(ROOT)}: {first}")

# Web bridge methods used by local pages must exist on MainActivity.PageBridge.
bridge = main_activity[main_activity.find("inner class PageBridge"):]
required = {
    "dashboard", "connection", "retryConnection", "openModule", "openServerHome",
    "openActivity", "openPc", "toggleFavorite", "activity", "clearActivity", "transfers",
    "flushTransfers", "openServerFiles", "performQuick", "refreshDashboard",
    "openOffline", "openSettings", "openSettingsSection", "sendFiles", "assistant",
}
for method in sorted(required):
    check(bool(re.search(rf"@JavascriptInterface\s+fun\s+{re.escape(method)}\b", bridge)),
          f"Missing JS bridge method: {method}")

# Inline JavaScript syntax (if Node.js is available).
node = shutil.which("node")
html_files = list((APP / "assets").rglob("*.html"))
if node:
    script_count = 0
    with tempfile.TemporaryDirectory(prefix="swds-pocket-check-") as temp:
        for html in html_files:
            content = html.read_text(encoding="utf-8", errors="replace")
            for match in re.finditer(r"<script\b[^>]*>(.*?)</script\s*>", content, re.I | re.S):
                script = match.group(1).strip()
                if not script:
                    continue
                script_count += 1
                js = Path(temp) / f"script-{script_count}.js"
                js.write_text(script, encoding="utf-8")
                result = subprocess.run([node, "--check", str(js)], capture_output=True, text=True)
                check(result.returncode == 0,
                      f"JavaScript syntax error in {html.relative_to(ROOT)} script #{script_count}: {result.stderr.strip()}")
    print(f"Inline JavaScript checked: {script_count}")
else:
    print("Node.js not found: inline JavaScript syntax checks skipped.")

print(f"XML files checked: {len(xml_files)}")
print(f"Source checks: {checks}")
if errors:
    print("FAILED:")
    for error in errors:
        print(" -", error)
    sys.exit(1)
print("PASS: static source checks completed.")
print("Note: an Android Gradle build and device-level tests are still required.")
