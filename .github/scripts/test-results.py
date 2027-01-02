from html import escape
import os
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


reports = Path("app/build/test-results/testFullDebugUnitTest")
passed = skipped = 0
failures = []
for report in sorted(reports.glob("TEST-*.xml")):
    for test in ET.parse(report).iter("testcase"):
        if test.find("failure") is not None or test.find("error") is not None:
            case = f"{test.get('classname')}.{test.get('name')}"
            failures.append(" ".join(case.split())[:250])
        elif test.find("skipped") is not None:
            skipped += 1
        else:
            passed += 1

summary = ["### Full debug unit tests", "", f"{passed} passed, {len(failures)} failed, {skipped} skipped"]
if failures:
    summary.extend(["", "#### Failed tests"])
    for case in failures[:50]:
        summary.append(f"- <code>{escape(case)}</code>")
        print("::error title=Test failed::" + case.replace("%", "%25"))
    if len(failures) > 50:
        summary.append("See the test reports for the remaining failures.")
elif not passed:
    summary.extend(["", "No unit tests ran."])

with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as output:
    print("\n".join(summary), file=output)
if failures or not passed:
    sys.exit(1)
