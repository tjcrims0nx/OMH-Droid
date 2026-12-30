#!/usr/bin/env python3
"""CI gate: require the full phone or tablet instrumentation suite, with no omissions."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

EXPECTED = 39
REQUIRED = {
    "editorImportsRealLocalDocumentAndReviewsAppliesUndoes",
    "editorKeyboardRotationAndDirtyBackPreserveDraft",
    "staticCheckReceiptInvalidatesOnEditAndFileSwitch",
    "stagedSourceRequiresConsentAndIsExcludedFromLaterChat",
    "termuxOperatorCancelAndAbsentPackage",
    "customProviderFormUsesKeystoreAndRealTlsWithoutForwardingBearer",
    "startupStatusTerminalPaintsBeforeRestoredNativeWorkspace",
    "visiblePhoneTabletNavigationAndAllSettingsRoutes",
    "nativeLaunchSendsThroughProviderAndKeepsChatsSeparate",
    "nativeOpenUIShowsThinkingThenPartialThenInlineCard",
    "nativeStopCancelsPartialAndSuppressesLateProviderFrames",
    "nativeProviderErrorRestoresSendWithoutShowingProviderBody",
    "nativeRecoveryPreservesChatsAndCredentials",
    "screenRotation",
    "onlyApprovalGatedMcpActivityIsRegistered",
    "evidencePanelRequiresApprovalAndShowsRealResult",
    "executesFiveRealReadOnlyToolsOverJson",
    "executesFiveRealReadOnlyToolsOverSse",
    "structuredReplyRendersBeforeProviderFinishes",
    "suggestionDraftSurvivesRotation",
}
folder = Path(sys.argv[1]) if len(sys.argv) == 2 else Path("app/build/outputs/androidTest-results")
paths = sorted(folder.rglob("TEST-*.xml"))
if len(paths) != 1:
    sys.exit(f"Expected one Android device report, got {len(paths)}.")
suite = ET.parse(paths[0]).getroot()
cases = suite.findall(".//testcase")
counts = {key: int(suite.get(key, "-1")) for key in ("tests", "failures", "errors", "skipped")}
if counts != {"tests": EXPECTED, "failures": 0, "errors": 0, "skipped": 0}:
    sys.exit(f"Android suite counts not exact: {counts}.")
case_ids = {(case.get("classname"), case.get("name")) for case in cases}
missing = REQUIRED.difference(case.get("name") for case in cases)
bad = [case.get("name") for case in cases if any(case.find(flag) is not None
       for flag in ("failure", "error", "skipped"))]
if len(cases) != EXPECTED or len(case_ids) != EXPECTED or missing or bad:
    sys.exit(f"Android case evidence incomplete: {len(cases)=}, {len(case_ids)=}, {missing=}, {bad=}.")
print(f"Android {EXPECTED}/{EXPECTED} native tests: 0 errors, failures, and skips. All named parity and MCP checks ran.")
