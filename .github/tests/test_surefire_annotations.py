"""Tests of .github/scripts/surefire_annotations.py: Surefire XML reports -> GitHub Actions error annotations."""
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import surefire_annotations as sa  # noqa: E402

REPORT = """<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="org.artifactory.FooTest" tests="4" failures="1" errors="2">
  <testcase classname="org.artifactory.FooTest" name="passes"/>
  <testcase classname="org.artifactory.FooTest" name="fails">
    <failure message="expected:&lt;1&gt; but was:&lt;2&gt;&#10;second line" type="java.lang.AssertionError">trace</failure>
  </testcase>
  <testcase classname="org.artifactory.FooTest" name="throws">
    <error type="java.lang.IllegalStateException">
      boom
      at org.artifactory.Foo.bar(Foo.java:10)
    </error>
  </testcase>
  <testcase name="bare">
    <error type="java.lang.OutOfMemoryError"/>
  </testcase>
</testsuite>
"""


def write_report(directory, name="TEST-org.artifactory.FooTest.xml", body=REPORT):
    directory.mkdir(parents=True, exist_ok=True)
    (directory / name).write_text(body, encoding="utf-8")
    return directory


def test_escape_encodes_the_workflow_command_specials():
    assert sa.escape("50% done\r\nnext") == "50%25 done%0D%0Anext"
    assert sa.escape("plain") == "plain"


def test_failures_lists_failed_and_errored_cases_with_their_first_message_line(tmp_path):
    reports = write_report(tmp_path / "surefire-reports")
    (reports / "other.xml").write_text("<not-a-report/>", encoding="utf-8")       # not TEST-*.xml: ignored
    assert list(sa.failures(reports)) == [
        ("org.artifactory.FooTest.fails", "failure", "java.lang.AssertionError: expected:<1> but was:<2>"),
        ("org.artifactory.FooTest.throws", "error", "java.lang.IllegalStateException: boom"),
        ("?.bare", "error", "java.lang.OutOfMemoryError: java.lang.OutOfMemoryError"),
    ]


def test_failures_cuts_long_messages(tmp_path):
    long = "x" * 2000
    body = (f'<testsuite><testcase classname="C" name="n"><failure message="{long}" type="T"/></testcase>'
            "</testsuite>")
    ((_, _, message),) = sa.failures(write_report(tmp_path / "r", body=body))
    assert len(message) == 500
    assert message.startswith("T: xxx")


def test_main_prints_one_annotation_per_case_and_a_count(tmp_path, capsys):
    reports = write_report(tmp_path / "surefire-reports")
    assert sa.main(["surefire_annotations.py", str(reports)]) == 0
    out = capsys.readouterr().out.splitlines()
    assert out == [
        "::error title=failure org.artifactory.FooTest.fails::java.lang.AssertionError: expected:<1> but was:<2>",
        "::error title=error org.artifactory.FooTest.throws::java.lang.IllegalStateException: boom",
        "::error title=error ?.bare::java.lang.OutOfMemoryError: java.lang.OutOfMemoryError",
        f"::notice::3 failed or errored test case(s) in {reports}",
    ]


def test_main_stops_annotating_at_the_limit(tmp_path, capsys, monkeypatch):
    monkeypatch.setattr(sa, "MAX_ANNOTATIONS", 1)
    reports = write_report(tmp_path / "surefire-reports")
    assert sa.main(["surefire_annotations.py", str(reports)]) == 0
    out = capsys.readouterr().out.splitlines()
    assert len(out) == 2
    assert out[0].startswith("::error title=failure ")
    assert out[1].startswith("::notice::3 ")


def test_main_reports_a_missing_report_directory_without_failing(tmp_path, capsys):
    assert sa.main(["surefire_annotations.py", str(tmp_path / "none")]) == 0
    assert capsys.readouterr().out == f"::error::No Surefire reports in {tmp_path / 'none'}\n"


@pytest.mark.parametrize("argv", [["surefire_annotations.py"], ["surefire_annotations.py", "a", "b"]])
def test_main_needs_exactly_one_argument(argv, capsys):
    assert sa.main(argv) == 2
    assert capsys.readouterr().err.startswith("usage: surefire_annotations.py")


def test_runs_as_a_script(tmp_path, monkeypatch, capsys):
    import runpy
    reports = write_report(tmp_path / "surefire-reports")
    monkeypatch.setattr(sys, "argv", ["surefire_annotations.py", str(reports)])
    with pytest.raises(SystemExit) as done:
        runpy.run_path(sa.__file__, run_name="__main__")
    assert done.value.code == 0
    assert capsys.readouterr().out.endswith(f"::notice::3 failed or errored test case(s) in {reports}\n")


def test_first_line_falls_back_to_the_text_then_the_type():
    import xml.etree.ElementTree as ET
    assert sa.first_line(ET.fromstring('<failure message=" m1&#10;m2 " type="T">text</failure>')) == "m1"
    assert sa.first_line(ET.fromstring('<error type="T">\n  t1\n  t2\n</error>')) == "t1"
    assert sa.first_line(ET.fromstring('<error type="T"/>')) == "T"
    assert sa.first_line(ET.fromstring('<error/>')) == "(no message)"
