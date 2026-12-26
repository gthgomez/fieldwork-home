"""Check assertion totals and exact English AOSP fixture outcome. Fail if the fixture differs."""
from pathlib import Path
import sys


def check(condition, detail):
    if not condition:
        raise SystemExit("Unverified result. Inspect " + detail)


def verify(stage, log, rows=None):
    total = {"formats": 8, "cancel": 13, "apply": 18, "undo": 14}[stage]
    lines = log.splitlines()
    check(lines.count("INSTRUMENTATION_STATUS_CODE: 1") == total, "assertion count")
    check(lines.count(f"PASS stage {stage} assertions={total}") == 1, "stage result")
    check(lines[-1] == "INSTRUMENTATION_CODE: -1" and "FAIL stage" not in log, "instrumentation exit")
    if rows is None:
        return
    data = rows.splitlines()
    check(data[:2] == ["ok", "4"], "Room integrity and version")
    if stage != "apply":
        check(data[2:4] == ["0", "0"], "expected empty drawer groups after " + stage)
        if stage == "undo":
            check(data[4] == "1", "expected undo receipt")
        return
    check(data[2:5] == ["2", "10", "1"] and len(data) == 18, "unexpected catalog or receipt counts")
    groups = [line.split("|") for line in data[5:7]]
    check([g[1:4] for g in groups] == [["School", "0", "0"], ["Work", "0", "1"]], "folder titles or ranks")
    actual = {g[0]: [] for g in groups}
    for row in data[7:17]:
        identity, parent, rank, activity, _ = row.split("|")
        check(parent in actual and rank == str(len(actual[parent])), "parent or member rank")
        actual[parent].append(activity)
    expected = [[1, 10, 11, 2, 7, 8], [12, 3, 4, 9]]
    check(list(actual.values()) == [
        [f"local.fixture.catalog/local.fixture.catalog.Item{i}#0" for i in group] for group in expected
    ], "activity, user or rank differs from the reference. Compare the actual preview and catalog")


if __name__ == "__main__":
    verify(sys.argv[1], Path(sys.argv[2]).read_text(),
           Path(sys.argv[3]).read_text() if len(sys.argv) > 3 else None)
