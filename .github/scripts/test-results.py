from html import escape
import os
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


variant = sys.argv[1]
build = Path("app/build")
suites = {
    "Unit": build / f"test-results/test{variant}DebugUnitTest",
    "Android TV": build / f"outputs/androidTest-results/connected/debug/flavors/{variant.lower()}",
}
summary = [f"### {variant} debug", "", "| Suite | Passed | Failed | Skipped |", "|---|---:|---:|---:|"]
failures = []
missing = []
for name, directory in suites.items():
    passed = failed = skipped = 0
    for report in sorted(directory.glob("TEST-*.xml")):
        for test in ET.parse(report).iter("testcase"):
            if test.find("failure") is not None or test.find("error") is not None:
                failed += 1
                case = f"{test.get('classname')}.{test.get('name')}"
                failures.append(" ".join(case.split())[:250])
            elif test.find("skipped") is not None:
                skipped += 1
            else:
                passed += 1
    summary.append(f"| {name} | {passed} | {failed} | {skipped} |")
    if not passed and not failed:
        missing.append(name)

if failures:
    summary.extend(["", "#### Failed tests"])
    for case in failures[:50]:
        summary.append(f"- <code>{escape(case)}</code>")
        print("::error title=Test failed::" + case.replace("%", "%25"))
    if len(failures) > 50:
        summary.append("See the test reports for the remaining failures.")
for name in missing:
    summary.extend(["", f"**{name}** produced no executed test cases."])

with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as output:
    print("\n".join(summary), file=output)
if failures or missing:
    sys.exit(1)
