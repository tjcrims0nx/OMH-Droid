#!/usr/bin/env python3
"""Explicit parser self-check only; these synthetic event records are not a device result."""
from pathlib import Path
import runpy

source = Path(__file__).with_name("verify-instrumentation.py")
native = runpy.run_path(str(source))
verify = native["verify"]
termux = native["TERMUX"]
tests = source.with_name("ordinary-tests.txt").read_text().splitlines()


def events(cases):
    result = []
    for i, case in enumerate(cases, 1):
        owner, test = case.split("#")
        for code in (1, 0):
            result += [f"INSTRUMENTATION_STATUS: {k}={v}" for k, v in
                       {"class": owner, "current": i, "id": "AndroidJUnitRunner",
                        "numtests": len(cases), "stream": "", "test": test}.items()]
            result.append(f"INSTRUMENTATION_STATUS_CODE: {code}")
    result += ["INSTRUMENTATION_RESULT: stream=", "", "Time: 5",
               f"OK ({len(cases)} test{'s' if len(cases) != 1 else ''})", "INSTRUMENTATION_CODE: -1"]
    return result


normal = events(tests)
assert verify(normal, set(tests)) == tests
assert verify(events([termux]), {termux}) == [termux]
assert verify(normal[:5]+["Human-readable stream continuation"]+normal[5:], set(tests)) == tests
bad = (
    normal[:-1],
    normal[:-3]+["INSTRUMENTATION_CODE: -1"],
    normal[:13]+["INSTRUMENTATION_STATUS_CODE: -3"]+normal[14:],
    normal[:13]+["INSTRUMENTATION_STATUS_CODE: -2"]+normal[14:],
    normal[:13]+["INSTRUMENTATION_STATUS_CODE: -1"]+normal[14:],
    normal[:13]+["INSTRUMENTATION_STATUS_CODE: 1"]+normal[14:],
    normal[7:],
    normal[:14]+normal,
    normal+["INSTRUMENTATION_CODE: -1"],
    normal[:14]+["INSTRUMENTATION_RESULT: shortMsg=Process crashed"]+normal[14:],
    [line.replace("numtests=39", "numtests=38") for line in normal],
    [line.replace("AndroidJUnitRunner", "different") for line in normal],
    events(tests[:-1]+[termux]),
    events(tests[:-1]),
)
for candidate in bad:
    try:
        verify(candidate, set(tests))
    except ValueError:
        continue
    raise AssertionError("Invalid device evidence passed the parser")
print(f"Exact APK gate parser: {3+len(bad)}/{3+len(bad)} local checks")
