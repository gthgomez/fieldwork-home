"""Check actual merged inputs, the v3 to v4 migration, and SQLite effects after death."""
import json
import re
import sqlite3
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

out = Path(sys.argv[1])
base = Path("schemas/app.lawnchair.data.AppDatabase")
manifest = next(Path("build/intermediates/merged_manifests/lawnWithQuickstepPlayDebug").glob("*/AndroidManifest.xml"))
root = ET.parse(manifest).getroot()
a = "{http://schemas.android.com/apk/res/android}"
app = root.find("application")
package = root.attrib["package"]
assert package == "app.lawnchair.play.layout.debug"
assert app.attrib[a+"allowBackup"] == "false" and app.attrib[a+"icon"] == "@drawable/fieldwork_home"
assert root.find("uses-sdk").attrib[a+"targetSdkVersion"] == "37"
permissions = {n.attrib[a+"name"]: n for n in root.findall("uses-permission")}
for forbidden in ("MANAGE_EXTERNAL_STORAGE", "READ_HISTORY_BOOKMARKS", "WRITE_HISTORY_BOOKMARKS"):
    assert "android.permission." + forbidden not in permissions
assert permissions["android.permission.READ_EXTERNAL_STORAGE"].attrib[a+"maxSdkVersion"] == "32"
activities = {n.attrib[a+"name"]: n for n in app.findall("activity")}
assert activities["app.lawnchair.layout.LayoutActivity"].attrib[a+"exported"] == "false"
assert "android.intent.category.HOME" in {n.attrib[a+"name"] for n in activities["app.lawnchair.LawnchairLauncher"].iter("category")}
providers = app.findall("provider")
assert all(package in n.attrib[a+"authorities"] and "MlKitInit" not in n.attrib[a+"name"] for n in providers)
assert len(providers) == len({n.attrib[a+"authorities"] for n in providers})
assert not any("layout." in s.attrib[a+"name"] for s in app.findall("service"))
print(f"{package} HOME, private editor, no model initializer, {len(permissions)} permissions, {len(providers)} unique namespaced provider authorities")
def schema(v):
    db = sqlite3.connect(":memory:")
    for table in json.loads((base/f"{v}.json").read_text())["database"]["entities"]:
        for item in [table]+table.get("indices", []):
            db.execute(item["createSql"].replace("${TABLE_NAME}", table["tableName"]))
    return db
def shape(db):
    return {name: [db.execute(f"PRAGMA {p}('{name}')").fetchall() for p in ("table_info", "foreign_key_list", "index_list")]
            for (name,) in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
with schema(3) as db:
    db.execute("INSERT INTO Folders VALUES (22,'Untouched',0,8,42)")
    db.execute("INSERT INTO FolderItems VALUES (9,22,4,'example/.A#0',42)")
    src = Path("lawnchair/src/app/lawnchair/data/AppDatabase.kt").read_text()
    db.execute(re.search('database.execSQL\\("(CREATE TABLE IF NOT EXISTS LayoutJournal .+)"\\)', src)[1])
    assert shape(db) == shape(schema(4))
    assert db.execute("SELECT * FROM FolderItems").fetchall()==[(9,22,4,'example/.A#0',42)]
    assert db.execute("SELECT * FROM Folders").fetchall()==[(22,'Untouched',0,8,42)]
    assert db.execute("PRAGMA foreign_key_check").fetchall()==[]
    print("v3 migration SQL matches generated v4 table metadata. Fixture parent, child, ranks, foreign keys and row IDs intact")
paths = sorted(out.glob("drawer-*.db"))
assert len(paths) >= 6
for f in paths:
    with sqlite3.connect(f.resolve().as_uri()+"?mode=ro", uri=True) as db:
        assert db.execute("PRAGMA integrity_check").fetchone()==("ok",)
        assert db.execute("PRAGMA foreign_key_check").fetchall()==[]
        members = db.execute("SELECT title,item_info,FolderItems.rank FROM FolderItems JOIN Folders ON Folders.id=folderId").fetchall()
        if f.name.startswith("drawer-commit"):
            assert ("Pinned","test.office/Teams#0",0) in members
            assert any(name=="School" and key=="test.study/Main#0" for name,key,_ in members)
            assert not any(key=="test.study/Chat#0" for _,key,_ in members)
            assert any(name=="Development" and key=="test.school/B#0" for name,key,_ in members)
            assert db.execute("SELECT title FROM Folders WHERE id=999").fetchone()==("Unrelated",)
            assert json.loads(db.execute("SELECT payload FROM LayoutJournal").fetchone()[0])["generation"]==3
        else:
            assert members==[("Pinned","test.office/Teams#0",0)]
            assert db.execute("SELECT COUNT(*) FROM LayoutJournal").fetchone()==(0,)
        print(f.name,len(members),"verified memberships and journal")
