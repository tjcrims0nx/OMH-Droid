#!/usr/bin/env python3
"""Turn the Android runner's raw status protocol into evidence, failing closed."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

FIELDS = frozenset(("class", "current", "id", "numtests", "test"))
TERMUX = "com.openmind.harness.InstalledTermuxTest#userOpensSignedTermuxAndUsesInteractiveShell"


def verify(lines, expected):
    capture = {}
    passed = []
    active = None
    codes = []
    summaries = []
    for line in lines:
        if not line:
            continue
        if codes:
            raise ValueError("Unexpected data after terminal instrumentation result")
        if line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED", "FAILURES!!!",
                            "INSTRUMENTATION_RESULT: shortMsg=", "INSTRUMENTATION_RESULT: longMsg=")):
            raise ValueError(f"Android runner reported failure: {line}")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            name, sep, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            if sep and name in FIELDS:
                if name in capture:
                    raise ValueError(f"Duplicate Android status field: {name}")
                capture[name] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            code = line.partition(":")[2].strip()
            if code not in {"1", "0"} or capture.keys() != FIELDS:
                raise ValueError(f"Invalid, failed or skipped Android test status: {code}")
            test = capture["class"] + "#" + capture["test"]
            if (capture["id"] != "AndroidJUnitRunner" or int(capture["numtests"]) != len(expected)
                    or int(capture["current"]) != len(passed) + 1
                    or test not in expected or test in passed):
                raise ValueError(f"Unexpected Android runner identity, count or test: {test}")
            if code == "1":
                if active is not None:
                    raise ValueError("An Android test was started without finishing its predecessor")
                active = test
            else:
                if test != active:
                    raise ValueError(f"Android test did not complete from its own start: {test}")
                passed.append(test)
                active = None
            capture = {}
        elif line.startswith("INSTRUMENTATION_CODE:"):
            codes.append(line.partition(":")[2].strip())
        elif re.fullmatch(r"OK \([0-9]+ tests?\)", line):
            summaries.append(line)
    expected_summary = f"OK ({len(expected)} test{'s' if len(expected) != 1 else ''})"
    if active is not None or capture or set(passed) != expected or codes != ["-1"] or summaries != [expected_summary]:
        raise ValueError(f"Android runner did not finish the complete suite: {len(passed)}/{len(expected)} "
                         f"complete; missing {sorted(expected-set(passed))}; codes={codes}; summaries={summaries}")
    return passed


if __name__ == "__main__":
    suite, raw, output = sys.argv[1:]
    if suite == "ordinary":
        expected_cases = Path(__file__).with_name("ordinary-tests.txt").read_text().splitlines()
        if len(expected_cases) != 35 or len(set(expected_cases)) != 35 or TERMUX in expected_cases:
            raise SystemExit("The exact 35-test ordinary inventory is invalid.")
    elif suite == "termux":
        expected_cases = [TERMUX]
    else:
        raise SystemExit("Expected ordinary or termux suite.")
    try:
        cases = verify(Path(raw).read_text().splitlines(), set(expected_cases))
    except ValueError as error:
        raise SystemExit(str(error))
    results = ET.Element("testsuite", name=suite, tests=str(len(cases)), failures="0", errors="0", skipped="0")
    for case in cases:
        owner, test = case.split("#")
        ET.SubElement(results, "testcase", classname=owner, name=test)
    ET.indent(results)
    ET.ElementTree(results).write(output, encoding="utf-8", xml_declaration=True)
    print(f"{suite}: {len(cases)}/{len(expected_cases)} exact Android tests passed; 0 skipped")
