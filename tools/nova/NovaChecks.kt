package app.lawnchair.backup

import com.android.launcher3.pm.ProfileHistory
import com.android.launcher3.pm.deferredProfileItems
import com.android.launcher3.widget.WidgetDropResult
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

private var assertions = 0

private fun verify(condition: Boolean, description: String) {
    check(condition) { description }
    assertions++
}

private fun rejects(description: String, operation: () -> Unit) {
    verify(runCatching(operation).isFailure, description)
}

private fun File.open() = DriverManager.getConnection("jdbc:sqlite:$absolutePath")

// Keep identities synthetic. The Settings row can also resolve on a stock AOSP emulator.
private fun fixture(out: File): File {
    val db = File(out, "fixture.db")
    db.open().use { sql ->
        sql.createStatement().use { stmt ->
            stmt.executeUpdate(
                """CREATE TABLE favorites(_id INTEGER PRIMARY KEY, itemType INTEGER, container INTEGER,
                  screen INTEGER, cellX REAL, cellY REAL, spanX REAL, spanY REAL, profileId INTEGER,
                  title TEXT, intent TEXT, appWidgetProvider TEXT)""",
            )
            val app = "#Intent;action=android.intent.action.MAIN;component=com.android.settings/.Settings;end"
            val smart = "#Intent;component=com.teslacoilsw.launcher/FOLDER%3A-208;end"
            stmt.executeUpdate(
                """INSERT INTO favorites VALUES
                  (1,0,-100,0,0.5,1,1,1,0,'Settings','$app',NULL),
                  (2,0,-100,0,1,1,1,1,0,'Settings','$app',NULL),
                  (3,0,-101,0,2,0,1,1,0,'Settings','$app',NULL),
                  (4,0,-100,0,1,0,1,1,42,'RESTRICTED_MARKER','$app',NULL),
                  (5,2,-100,0,3,2,1,1,0,'Tools','$smart',NULL),
                  (6,0,-208,0,1,0,1,1,0,'Settings','$app',NULL),
                  (7,0,5,0,0,0,1,1,0,'Settings','$app',NULL),
                  (8,2,5,0,2,0,1,1,0,'Nested',NULL,NULL),
                  (9,4,-100,0,0,3,2,2,0,'Missing',NULL,'example.missing/.Widget'),
                  (10,0,-100,1,3,0,0,1,0,'Bad span','$app',NULL),
                  (11,0,-100,1,2,0,1,1,NULL,'Unknown','$app',NULL),
                  (12,6,-100,1,1,1,1,1,0,'Bad shortcut',NULL,NULL)""",
            )
        }
    }
    return File(out, "synthetic.novabackup").also {
        it.zip(
            "nova.db" to db.readBytes(),
            "nova.xml" to """<map><string name="desktop_grid">6x5</string>
                <int name="dock_grid_cols" value="5"/></map>""".toByteArray(),
        )
    }
}

private fun File.zip(vararg entries: Pair<String, ByteArray>) {
    ZipOutputStream(outputStream()).use { zip ->
        for ((name, bytes) in entries) {
            zip.putNextEntry(ZipEntry(name).apply { time = 0 })
            zip.write(bytes)
            zip.closeEntry()
        }
    }
}

private fun extract(out: File, archive: File, rename: Boolean = true): File {
    val dir = File(out, archive.name + if (rename) ".extracted" else ".failed")
    check(dir.mkdir())
    archive.inputStream().use { NovaArchive.extract(it, dir) { from, to -> rename && from.renameTo(to) } }
    return File(dir, "nova.db")
}

private fun checkArchives(out: File): File {
    val good = fixture(out)
    val db = extract(out, good)
    verify(db.readBytes().contentEquals(File(out, "fixture.db").readBytes()), "staged database")
    rejects("false rename") { extract(out, good, false) }
    val truncated = File(out, "truncated.novabackup")
    truncated.writeBytes(good.readBytes().dropLast(10).toByteArray())
    rejects("truncated ZIP") { extract(out, truncated) }
    val invalid = File(out, "malformed.novabackup")
    invalid.writeText("bad archive")
    rejects("invalid ZIP") { extract(out, invalid) }
    val traversal = File(out, "traversal.novabackup")
    traversal.zip("../outside" to byteArrayOf(1), "nova.db" to byteArrayOf(2), "nova.xml" to byteArrayOf(3))
    rejects("traversal") { extract(out, traversal) }
    verify(!File(out, "outside").exists(), "traversal must leave parent intact")
    val huge = File(out, "oversized.novabackup")
    huge.zip("nova.xml" to ByteArray(1_048_577), "nova.db" to byteArrayOf(1))
    rejects("oversized XML") { extract(out, huge) }
    return db
}

private val grid = NovaGrid(5, 6, 0, 2, "live.db")

// JDBC driver and controlled component resolver replace the Android-only cursor and service.
private fun readSource(db: File): List<NovaItem> = db.open().use { conn ->
    conn.createStatement().use { stmt ->
        val fields = stmt.executeQuery("PRAGMA table_info(favorites)").use { rows ->
            buildSet { while (rows.next()) add(rows.getString("name")) }
        }
        stmt.executeQuery(novaQuery(fields)).use { rows ->
            buildList {
                while (rows.next()) {
                    val kind = when (rows.getInt(2)) {
                        0 -> NovaKind.APP
                        2 -> NovaKind.FOLDER
                        4 -> NovaKind.WIDGET
                        6 -> NovaKind.SHORTCUT
                        else -> NovaKind.OTHER
                    }
                    val raw = rows.getString(11).orEmpty()
                    add(
                        NovaItem(
                            rows.getInt(1),
                            rows.getLong(9).takeUnless { rows.wasNull() },
                            kind,
                            rows.getInt(3),
                            rows.getInt(4),
                            rows.getDouble(5),
                            rows.getDouble(6),
                            rows.getDouble(7),
                            rows.getDouble(8),
                            when (kind) {
                                NovaKind.FOLDER -> NovaTarget(rows.getString(10), null)
                                NovaKind.APP -> NovaTarget(rows.getString(10), "resolved:settings")
                                else -> null
                            },
                            if ("FOLDER%3A-208;" in raw) -208 else null,
                        ),
                    )
                }
            }
        }
    }
}

private fun checkPlanner(rows: List<NovaItem>): NovaImportPlan {
    val plan = planNovaImport(rows, grid)
    verify(plan.placements.map { it.source } == listOf(1, 2, 5, 7, 6, 3), "smart and direct members by rank")
    verify(plan.placements[0].adjusted && plan.placements[1].adjusted, "fractional and collision adjustments")
    verify(plan.placements[5].page == 3 && plan.placements[5].y == 5, "source dock moves to new page")
    verify(plan.skipped == mapOf(
        4 to NovaSkip.PROFILE, 8 to NovaSkip.FOLDER, 9 to NovaSkip.MISSING_WIDGET,
        10 to NovaSkip.GEOMETRY, 11 to NovaSkip.PROFILE, 12 to NovaSkip.UNRESOLVED,
    ), "skip reasons")
    verify("RESTRICTED_MARKER" !in plan.toString(), "redacted profile")
    verify("#Intent" !in plan.toString(), "no source intents in the resolved plan")
    verify("DELETE" !in novaQuery(setOf("DELETE FROM favorites")), "fixed projections only")
    verify(plan == planNovaImport(rows.reversed(), grid), "deterministic order")
    rejects("repeated row id") { planNovaImport(rows + rows.first(), grid) }
    rejects("empty input") { planNovaImport(emptyList(), grid) }
    rejects("invalid grid") { grid.copy(columns = 0) }
    val extra = listOf(
        rows.first().copy(id = 101, width = -1.0),
        rows.first().copy(id = 102, y = Double.NaN),
        rows.first().copy(id = 103, x = Double.POSITIVE_INFINITY),
        rows.first().copy(id = 104, container = -110),
        rows.first().copy(id = 105, container = 8),
        rows.first().copy(id = 106, kind = NovaKind.WIDGET, installedWidget = true),
    )
    val rejected = planNovaImport(extra, grid)
    verify(rejected.placements.isEmpty() && rejected.skipped[106] == NovaSkip.REBIND, "invalid geometry and unresolved providers")
    repeat(150) { seed ->
        val random = Random(seed)
        val target = grid.copy(rows = random.nextInt(1, 8), columns = random.nextInt(1, 8))
        val items = List(100) {
            rows.first().copy(id = it, x = random.nextDouble(0.0, 10.0), y = random.nextDouble(0.0, 10.0))
        }
        val result = planNovaImport(items, target)
        verify(result.placements.size == minOf(100, target.rows * target.columns * 32), "overflow seed $seed")
        verify(result.placements.all {
            it.x in 0 until target.columns && it.y in 0 until target.rows && it.page >= 2
        }, "bounds seed $seed")
        verify(result.placements.distinctBy { Triple(it.page, it.x, it.y) }.size == result.placements.size, "collision seed $seed")
    }
    return plan
}

private fun Connection.state() = createStatement().use { stmt ->
    stmt.executeQuery("SELECT id, value FROM favorites ORDER BY id").use { cursor ->
        buildMap { while (cursor.next()) put(cursor.getInt(1), cursor.getString(2)) }
    }
}

private val prior = mapOf(-1 to "dock", -2 to "widget-93", -3 to "shortcut-one", -4 to "shortcut-two")

private fun write(db: File, plan: NovaImportPlan, fault: String) {
    db.open().use { conn ->
        conn.autoCommit = false
        try {
            commitNovaImport(
                plan,
                verifyStaging = { fault != "false" },
                currentGrid = { if (fault == "stale") grid.copy(columns = 4) else grid },
                insert = { item ->
                    conn.prepareStatement("INSERT INTO favorites VALUES (?, ?)").use { stmt ->
                        stmt.setInt(1, if (fault == "constraint" && item.source == 2) 1 else item.source)
                        stmt.setString(2, item.toString())
                        stmt.executeUpdate()
                    }
                    if (fault == "interrupt") Runtime.getRuntime().halt(73)
                },
                readBack = { fault != "mismatch" && conn.state() == prior + plan.placements.associate { it.source to it.toString() } },
            )
            conn.commit()
            if (fault == "after") Runtime.getRuntime().halt(74)
        } catch (failure: Exception) {
            conn.rollback()
            throw failure
        }
    }
}

private fun checkStorage(out: File, plan: NovaImportPlan) {
    val db = File(out, "live.db")
    db.open().use { conn ->
        conn.createStatement().use { stmt ->
            stmt.executeUpdate("CREATE TABLE favorites(id INTEGER PRIMARY KEY, value TEXT)")
            prior.forEach { (id, value) -> stmt.executeUpdate("INSERT INTO favorites VALUES ($id, '$value')") }
        }
    }
    for (fault in listOf("false", "stale", "constraint", "mismatch")) {
        rejects("fault $fault") { write(db, plan, fault) }
        verify(db.open().use { it.state() } == prior, "reopen after $fault")
    }
    for ((failure, code) in listOf("interrupt" to 73, "after" to 74)) {
        val result = ProcessBuilder(
            "java", "-cp", System.getProperty("java.class.path"), "app.lawnchair.backup.NovaChecksKt", out.path, failure,
        ).inheritIO().start().waitFor()
        verify(result == code, "child stopped at $failure")
        val expected = if (failure == "after") prior + plan.placements.associate { it.source to it.toString() } else prior
        verify(db.open().use { it.state() } == expected, "durable state after $failure")
    }
}

private fun checkProfiles() {
    val tracker = ProfileHistory<Int>()
    val serial = (1L shl 33) + 42
    tracker.seen(0, 0)
    tracker.seen(14, serial)
    tracker.seen(14, -1)
    verify(!tracker.wasRemoved(serial), "temporary disappearance or incomplete lookup")
    tracker.removed(17)
    verify(!tracker.wasRemoved(serial), "unknown removal")
    tracker.removed(14)
    verify(tracker.wasRemoved(serial), "confirmed profile removal")
    verify(!tracker.wasRemoved(42L), "preserve full serial width")
    tracker.seen(14, 77)
    verify(!tracker.wasRemoved(77), "new profile with reused handle")
    tracker.seen(10, serial)
    verify(!tracker.wasRemoved(serial), "visible serial never removed")
    val groups = mapOf(1 to -100, 2 to 1, 3 to 2, 4 to 2, 5 to 1, 6 to -100, 7 to -101)
    verify(deferredProfileItems(setOf(3), groups) == setOf(1, 2, 3, 4, 5), "hide incomplete nested pair")
    verify(deferredProfileItems(setOf(6), groups) == setOf(6), "only affected row deferred")
    verify(deferredProfileItems(setOf(1), mapOf(1 to 2, 2 to 1)) == setOf(1, 2), "cycle terminates")
}

private fun checkWidgets() {
    val ids = mutableSetOf(31, 32, 33)
    val owned = 33
    verify(WidgetDropResult.resolve(owned, -1, false) == WidgetDropResult.CANCEL, "null denied bind")
    verify(WidgetDropResult.resolve(owned, 32, true) == WidgetDropResult.CANCEL, "wrong config id")
    verify(WidgetDropResult.resolve(owned, 32, false) == WidgetDropResult.CANCEL, "wrong canceled id")
    verify(WidgetDropResult.resolve(owned, -1, true) == WidgetDropResult.ACCEPT, "missing result id")
    verify(WidgetDropResult.resolve(owned, owned, true) == WidgetDropResult.ACCEPT, "valid result")
    verify(WidgetDropResult.resolve(-1, 31, false) == WidgetDropResult.IGNORE, "stale result")
    if (WidgetDropResult.resolve(owned, 31, false) == WidgetDropResult.CANCEL) ids.remove(owned)
    verify(ids == setOf(31, 32), "retain unrelated widget ids")
}

fun main(args: Array<String>) {
    val out = File(args[0])
    if (args.size > 1) {
        write(File(out, "live.db"), planNovaImport(readSource(File(out, "fixture.db")), grid), args[1])
        error("injected stop did not run")
    }
    val plan = checkPlanner(readSource(checkArchives(out)))
    checkStorage(out, plan)
    checkWidgets()
    checkProfiles()
    println("PASS $assertions host assertions. Archive, plans, JDBC rollback and restart, profile and widget decisions.")
    println("Android services, restore sanitizer, UI, widget host and real backups remain separate checks.")
}
