#!/usr/bin/env python3
"""Offline example. Reads a single scoped export from stdin. Emits a proposal on stdout."""
import json
import sys
import re


def propose(snapshot):
    assert snapshot["v"] == 1 and snapshot["scope"] == "drawer"
    assert 0 < len(snapshot["items"]) <= 20
    result = {k: snapshot[k] for k in ("v", "scope", "session", "revision")}
    assert all(re.fullmatch("[0-9a-f]{20}", result[k]) for k in ("session", "revision"))
    actions = []
    for app in snapshot["items"]:
        choices = {"Education": "School", "Productivity": "Work", "Business": "Work",
                   "Tools": "Development", "Books And Reference": "School"}
        targets = {choices[hint] for hint in app["hints"] if hint in choices}
        if len(targets) == 1 and targets.issubset(snapshot["allowed"]):
            actions.append([app["ref"], targets.pop()])
    return dict(result, complete=True, add=actions)


if __name__ == "__main__":
    data = sys.stdin.buffer.read(16385)
    if len(data) > 16384:
        raise ValueError("oversize")
    print(json.dumps(propose(json.loads(data)), separators=(",", ":")))
