"""Turn failed and errored tests in Surefire XML reports into GitHub Actions error annotations.

Usage: python3 surefire_annotations.py <surefire-reports dir>

Actions logs are not always at hand, but annotations are listed on the check run, so a red test job names the
tests that failed and the first line of each failure.
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

MAX_ANNOTATIONS = 40


def escape(text):
    """Escape a value for a workflow command (percent, CR and LF)."""
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def failures(report_dir):
    """Yield (test name, kind, first message line) for each failed or errored test case."""
    for report in sorted(Path(report_dir).glob("TEST-*.xml")):
        root = ET.parse(report).getroot()
        for case in root.iter("testcase"):
            for kind in ("failure", "error"):
                for problem in case.findall(kind):
                    detail = problem.get("message") or (problem.text or "").strip() or problem.get("type", "")
                    first_line = detail.strip().splitlines()[0] if detail.strip() else "(no message)"
                    name = f"{case.get('classname', '?')}.{case.get('name', '?')}"
                    yield name, kind, f"{problem.get('type', '')}: {first_line}"[:500]


def main(argv):
    if len(argv) != 2:
        print("usage: surefire_annotations.py <surefire-reports dir>", file=sys.stderr)
        return 2
    report_dir = Path(argv[1])
    if not report_dir.is_dir():
        print(f"::error::No Surefire reports in {escape(str(report_dir))}")
        return 0
    found = list(failures(report_dir))
    for name, kind, message in found[:MAX_ANNOTATIONS]:
        print(f"::error title={escape(kind + ' ' + name)}::{escape(message)}")
    print(f"::notice::{len(found)} failed or errored test case(s) in {escape(str(report_dir))}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
