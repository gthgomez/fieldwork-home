"""Verify the final Android host test report, APK and inventory from the launcher root."""
import hashlib
import json
import sys
import xml.etree.ElementTree as XML
from pathlib import Path
from zipfile import ZipFile

apk, inventory = map(Path, sys.argv[1:])
expected = {
    "firstCategoryRequestDoesNotWaitForMainLooper",
    "backupCheckpointIncludesCommittedFoldersAndHistoryInMainFile",
    "blackDrawerLabelsLeaveFolderAndSearchSurfacesAlone",
    "personalSerialRequiresUnlockedPrimaryAndKnownIdentity",
    "cancelThenExcludeApplyReopenAndUndo",
    "correctAndExcludeInTwoHundredEntriesThenUndoAfterIndependentEdit",
    "childInsertFailureRollsBackParentAndReceiptAndStaleReplayIsRefused",
    "largeTextRtlReviewKeepsConfirmationAndCancelReachable",
    "referenceStreamHonorsRotationAndRejectsUnsafeInputs",
    "circuitBreakerCountsOnlyEditorFailuresAndDelegatesEachTime",
    "migratePreviousDatabaseAndPreserveUnrelatedEditsAcrossUndo",
    "stagingRejectsOtherProfilesAndRollsBackFailedSanitization",
    "widgetCancellationCannotAcceptAnotherProviderId",
    "changedEligibilityAndFailedRefreshRevokeReviewBeforeDisclosure",
    "darkAccentOnBlackShowsLowContrastWarningWithoutApplyingAnything",
}
passed = set()
out = Path("build/test-results/testLawnWithQuickstepPlayDebugUnitTest")
for test in sorted(out.glob("TEST-app.lawnchair.layout.*.xml")):
    suite = XML.parse(test).getroot()
    if any(int(suite.get(field, "0")) for field in ("skipped", "failures", "errors")):
        raise SystemExit(f"Unsuccessful or skipped tests in {test}")
    for case in suite.iter("testcase"):
        if any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
            raise SystemExit(f"Invalid result {case.attrib}")
        passed.add(case.attrib["name"])
        print("PASS", case.attrib["name"])
if expected - passed:
    raise SystemExit(f"Missing named Android host tests: {expected - passed}")
for capture in ("preview", "correction", "applied", "undo", "rtl-large", "contrast", "edit", "catalog"):
    png = (Path("build/reports/layout") / (capture + ".png")).read_bytes()
    if not png.startswith(b"\x89PNG\r\n\x1a\n"):
        raise SystemExit(f"Missing image at {capture}")
    print(capture, hashlib.sha256(png).hexdigest())

data = json.loads(inventory.read_text())
if not data["graph"]["commandSucceeded"] or data["graph"]["unresolved"] or "me.xdrop" in str(data["graph"]):
    raise SystemExit("Incomplete or unexpected dependency graph")
packaged = data["packaged"]
if hashlib.sha256(apk.read_bytes()).hexdigest() != packaged["sha256"]:
    raise SystemExit("Inventory does not match APK")
if not any("genai-prompt" in str(r) for r in packaged["licensee"]):
    raise SystemExit("Missing private provider dependency disclosure")
with ZipFile(apk) as archive:
    if archive.testzip() or any(s.endswith((".jks", ".keystore", ".db")) for s in archive.namelist()):
        raise SystemExit("Unexpected file or corrupt APK")
    dex = b"".join(archive.read(d["name"]) for d in packaged["dex"])
    for marker in (b"me/xdrop/", b"fuzzywuzzy", b"LayoutJourneyTest", b"LargeCatalogTest", b"com/phoneuse/mcp/McpClient"):
        if marker in dex:
            raise SystemExit(f"Unexpected DEX marker {marker!r}")
    for text in (b"Edit suggestion", b"This edits the preview", b"No personal app list", b"Low contrast for normal text"):
        if text not in dex:
            raise SystemExit(f"Missing reviewed editor change {text!r}")
    for name in ("layout/LayoutActivity", "layout/DrawerStore", "layout/home/HomeEditor",
                 "layout/Nano", "data/AppDatabase_Impl", "backup/NovaBackupConverter"):
        if ("Lapp/lawnchair/" + name + ";").encode() not in dex:
            raise SystemExit(f"Missing implementation {name}")
print("Verified", len(passed), "Android host tests and", len(packaged["dex"]), "DEX files for", packaged["sha256"])
