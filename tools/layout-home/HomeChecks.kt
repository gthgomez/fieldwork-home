package app.lawnchair.layout.home

import com.android.launcher3.util.GridOccupancy
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.Random

private var assertions = 0
private fun verify(value: Boolean) {
    check(value)
    assertions++
}

private fun rejected(block: () -> Unit) {
    val result = runCatching(block).exceptionOrNull()
    verify(result is IllegalStateException || result is IllegalArgumentException)
}

private fun gridChecks() {
    var vacancy = 0
    var fit = 0
    for (mask in 0 until (1 shl 12)) {
        val grid = Occupied(4, 3)
        val upstream = GridOccupancy(4, 3)
        for (i in 0 until 12) {
            if ((mask and (1 shl i)) == 0) continue
            grid.reserve(i % 4, i / 4, 1, 1)
            upstream.markCells(i % 4, i / 4, 1, 1, true)
        }
        for (w in 1..5) for (h in 1..4) {
            var first: Cell? = null
            for (y in -1..3) for (x in -1..4) {
                var free = true
                for (j in y until y + h) for (i in x until x + w) {
                    if (i !in 0..3 || j !in 0..2 || (mask and (1 shl (j * 4 + i))) != 0) free = false
                }
                if (free && first == null) first = Cell(x, y)
                verify(grid.vacant(x, y, w, h) == free)
                verify(upstream.isRegionVacant(x, y, w, h) == free)
                vacancy++
            }
            val cell = IntArray(2)
            val found = upstream.findVacantCell(cell, w, h)
            verify((if (found) Cell(cell[0], cell[1]) else null) == first)
            verify(grid.firstFit(w, h) == first)
            fit++
        }
    }
    verify(vacancy == 2457600 && fit == 81920)
    val grid = Occupied(5, 6)
    grid.reserve(0, 0, 5, 1)
    grid.reserve(0, 1, 3, 2)
    verify(grid.firstFit(2, 2) == Cell(3, 1))
    for (bad in listOf(0, -1, Int.MIN_VALUE, Int.MAX_VALUE, 7)) {
        verify(grid.firstFit(1, bad) == null && grid.firstFit(bad, 1) == null)
        verify(!grid.vacant(3, 1, 1, bad) && !grid.vacant(3, 1, bad, 1))
        rejected { grid.reserve(3, 1, bad, 1) }
    }
    verify(!grid.vacant(Int.MAX_VALUE, 4, 1, 1))
    val full = Occupied(5, 6)
    full.reserve(0, 0, 5, 6)
    verify(full.firstFit(1, 1) == null)
    println("4 × 3 exhaustive grid: $vacancy vacancy checks, $fit fits compared against independent oracle and upstream. 5 × 6 fit (3,1).")
}

private class JdbcStore(
    private val conn: Connection,
    private val killAt: Int = 0,
) : HomeStore {
    var serial = "ready"
    var columnCount = 5
    var hiddenId: Long? = null
    var skipId: Long? = null
    var modelLoaded = true
    private var writes = 0

    override fun run(sql: String, vararg parameters: Any) {
        if (skipId != null && sql.startsWith("UPDATE favorites SET cellX") && parameters.getOrNull(2) == skipId) return
        conn.prepareStatement(sql).use { statement ->
            parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.execute()
        }
        if (++writes == killAt) Runtime.getRuntime().halt(42)
    }

    override fun scalar(sql: String): String? = conn.createStatement().use { query ->
        query.executeQuery(sql).use { if (it.next()) it.getString(1) else null }
    }

    override fun readWorkspace(): WorkspaceSnapshot {
        val items = mutableListOf<Placement>()
        val immutable = mutableListOf(serial)
        conn.createStatement().use { query ->
            query.executeQuery("SELECT * FROM favorites ORDER BY _id").use { rows ->
                while (rows.next()) {
                    val id = rows.getLong("_id")
                    if (rows.getInt("container") != -100) {
                        immutable.add((1..rows.metaData.columnCount).joinToString { rows.getString(it) })
                        continue
                    }
                    val stamp = fingerprint((1..rows.metaData.columnCount).filter { it !in 4..5 }.map { rows.getString(it) })
                    val movable = rows.getInt("itemType") == 0 && rows.getInt("profile") == 0 && id != hiddenId
                    items += Placement(
                        id, rows.getInt("screen"), rows.getInt("cellX"), rows.getInt("cellY"),
                        rows.getInt("spanX"), rows.getInt("spanY"), stamp,
                        if (movable) rows.getString("label") else null,
                    )
                }
            }
        }
        return WorkspaceSnapshot(columnCount, 6, columnCount, fingerprint(immutable), items = items)
    }

    fun fixture() {
        run("CREATE TABLE favorites (_id INTEGER PRIMARY KEY, container, screen, cellX, cellY, spanX, spanY, itemType, profile, label, intent, widgetId, rank)")
        run(
            """INSERT INTO favorites VALUES
                (1,-100,0,0,1,3,2,4,0,'Weather',NULL,401,0),
                (2,-100,0,3,1,1,1,6,0,'Chat #1','same#chat1',-1,0),
                (3,-100,0,4,1,1,1,6,0,'Chat #2','same#chat2',-1,1),
                (4,-100,0,4,2,1,1,0,0,'Teams','teams/.App',-1,2),
                (5,-100,0,0,3,1,1,0,0,'Mail','suite/.Mail',-1,3),
                (6,-100,0,1,3,1,1,0,0,'Calendar','suite/.Calendar',-1,4),
                (7,-100,0,2,3,1,1,0,1,'CANARY WORK','suite/.Mail',-1,5),
                (8,-100,0,3,3,1,1,0,2,'CANARY PRIVATE','suite/.Mail',-1,6),
                (9,-100,1,0,0,1,1,0,0,'Mail','suite/.Mail',-1,7),
                (10,-100,1,1,0,1,1,2,0,'Folder',NULL,-1,8),
                (11,-101,0,0,0,1,1,0,0,'Dock','dialer/.App',-1,9),
                (12,10,0,1,0,1,1,0,0,'Member','contacts/.App',-1,0)
            """.trimIndent(),
        )
    }

    fun plan() = snapshot().plan(HomeStyle.LOWER, lockedLabels = setOf("Teams"))
    fun transaction(plan: HomePlan? = null, redo: Boolean = false): WorkspaceSnapshot {
        conn.autoCommit = false
        val staged = try {
            stage(plan, redo) { check(modelLoaded) }.also { conn.commit() }
        } catch (e: Throwable) {
            conn.rollback()
            throw e
        } finally {
            conn.autoCommit = true
        }
        if (killAt == 6) Runtime.getRuntime().halt(42)
        verify(staged == snapshot())
        return staged
    }
}

private fun <T> withDb(file: File, killAt: Int = 0, block: JdbcStore.() -> T): T =
    DriverManager.getConnection("jdbc:sqlite:$file").use { JdbcStore(it, killAt).block() }

private fun crashChecks(directory: File) {
    // Crash after each of 3 moves, DDL, inverse write, or commit. Read the same file in a new process/connection.
    for (boundary in 1..6) {
        val file = File(directory, "crash-$boundary.db")
        val before = withDb(file) { fixture(); snapshot() }
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-cp", System.getProperty("java.class.path"),
            "app.lawnchair.layout.home.HomeChecksKt", file.path, boundary.toString(),
        ).inheritIO().start()
        verify(process.waitFor() == 42)
        withDb(file) {
            if (boundary < 6) {
                verify(snapshot() == before)
                rejected { transaction() }
            } else {
                val expected = before.moved(before.plan(HomeStyle.LOWER, lockedLabels = setOf("Teams")).moves)
                verify(readWorkspace() == expected.copy(historyRevision = ""))
                transaction()
                verify(readWorkspace() == before.copy(historyRevision = ""))
            }
        }
    }
    println("Real SQLite process death: 5 rollbacks before commit, 1 recovered inverse after commit.")
}

private fun storageChecks(directory: File) {
    val file = File(directory, "fixture.db")
    val before = withDb(file) { fixture(); snapshot() }
    val originalBytes = file.readBytes()
    val approved = withDb(file) {
        val preview = plan()
        verify(preview.moves.map { it.id }.sorted() == listOf(5L, 6L, 9L))
        verify(preview.moves.none { "CANARY" in it.label })
        verify(preview.base.plan(HomeStyle.LOWER, setOf(5L)).moves.none { it.id == 5L })
        verify(preview.base.plan(HomeStyle.LOWER, lockedLabels = setOf("Missing")).conflicts.isNotEmpty())
        verify(preview.base.plan(HomeStyle.COMPACT).moves != preview.moves)
        verify(preview.base.plan(HomeStyle.REFERENCE).conflicts.isNotEmpty())
        rejected { preview.base.moved(preview.moves + preview.moves.first()) }
        rejected { preview.base.moved(listOf(preview.moves.first().copy(toX = 0, toY = 1))) }
        rejected { preview.base.moved(listOf(preview.moves.first().copy(toX = 0, toY = 0))) }
        rejected { preview.base.moved(listOf(preview.moves.first().copy(id = 7))) }
        preview
    }
    verify(originalBytes.contentEquals(file.readBytes()))
    withDb(file) {
        serial = "reloading"
        rejected { transaction(approved) }
        serial = "ready"
        columnCount = 6
        rejected { transaction(approved) }
        columnCount = 5
        hiddenId = 6
        rejected { transaction(approved) }
        hiddenId = null
        skipId = 6
        rejected { transaction(approved) }
        skipId = null
        modelLoaded = false
        rejected { transaction(approved) }
        modelLoaded = true
        verify(snapshot() == before)
        transaction(approved)
        rejected { transaction(approved) }
        rejected { transaction(redo = true) }
        verify(readWorkspace() == before.moved(approved.moves).copy(historyRevision = ""))
        val receipt = checkNotNull(scalar("SELECT receipt FROM editor_home_history_v1"))
        verify(listOf("CANARY", "suite", "Mail", "Teams", "chat").none { it in receipt })
    }
    withDb(file) {
        run("UPDATE favorites SET rank=42 WHERE _id=12")
        transaction()
        verify(snapshot().items == before.items)
        verify(scalar("SELECT rank FROM favorites WHERE _id=12") == "42")
        rejected { transaction() }
        transaction(redo = true)
        run("UPDATE favorites SET intent='suite/.NewActivity' WHERE _id=5")
        val edited = snapshot()
        rejected { transaction() }
        verify(snapshot() == edited)
        run("UPDATE favorites SET intent='suite/.Mail' WHERE _id=5")
        run("UPDATE favorites SET cellX=0,cellY=3 WHERE _id=7")
        rejected { transaction() }
        run("UPDATE favorites SET cellX=2,cellY=3 WHERE _id=7")
        transaction()
        run("UPDATE favorites SET rank=0 WHERE _id=12")
        rejected { transaction(approved) } // Identical workspace, different receipt.
        transaction(plan())
        run("UPDATE editor_home_history_v1 SET receipt='corrupt'")
        val corrupt = snapshot()
        rejected { transaction() }
        verify(snapshot() == corrupt)
    }
    println("Preview/cancel bytes preserved, duplicate activities and placements, locked Teams, stale grid/profile, silent skip, conflict-aware undo and redo verified.")
}

private fun referenceChecks() {
    val width = 240
    val height = 400
    val pixels = IntArray(width * height) { 0xff101010.toInt() }
    rejected { estimateReference(width, height, pixels) }
    rejected { estimateReference(Int.MAX_VALUE, height, pixels) }
    fun box(x: Int, y: Int, w: Int, h: Int) {
        for (i in x until x + w) for (j in y until y + h) pixels[j * width + i] = 0xffef2020.toInt()
    }
    box(12, 25, 160, 45)
    for (y in listOf(92, 152, 212, 272, 356)) for (x in listOf(15, 75, 135, 195)) box(x, y, 30, 30)
    val pattern = estimateReference(width, height, pixels)
    verify(pattern.columns == 4 && pattern.rows == 4 && pattern.widgets == 1 && pattern.dock)
    verify(pattern.fit(5, 6).distinct().size == 16)
    verify(pattern.copy(columns = 5).fit(4, 6).all { it.x in 0..3 && it.y in 0..5 })
    rejected { pattern.copy(rows = 0) }
    val random = Random(7301L)
    repeat(1000) { index ->
        val w = 2 + random.nextInt(10)
        val h = 2 + random.nextInt(10)
        val items = (0 until w * h).mapNotNull { slot ->
            if (index != 0 && random.nextInt(4) == 0) return@mapNotNull null
            Placement(slot.toLong(), 1, slot % w, slot / w, 1, 1, "fixed-$slot", if (slot % 3 == 2) null else "App")
        }
        val snapshot = WorkspaceSnapshot(w, h, w, "fixture", items = items)
        for (style in HomeStyle.entries) {
            val plan = snapshot.plan(style, setOf(0), pattern)
            val moved = snapshot.moved(plan.moves)
            verify(plan.moves.none { it.id == 0L || it.id % 3L == 2L })
            verify(moved.items.map { it.id } == items.map { it.id })
            verify(moved.items.distinctBy { it.x to it.y }.size == items.size)
            verify(moved.moved(plan.moves.map { it.inverse() }) == snapshot)
            verify(snapshot.plan(style, setOf(0), pattern).moves == plan.moves)
            if (index == 0) verify(plan.moves.isEmpty() && "Full pages" in plan.summary)
        }
    }
    println("Synthetic reference: ${pattern.summary} 1,000 seed-7301 grids × 3 styles checked.")
}

fun main(args: Array<String>) {
    Class.forName("org.sqlite.JDBC")
    val path = File(args.first())
    if (args.size == 2) {
        withDb(path, args[1].toInt()) { transaction(plan()) }
        error("Crash injection missed")
    }
    gridChecks()
    storageChecks(path)
    crashChecks(path)
    referenceChecks()
    check(assertions > 5_000_000)
    println("PASS: $assertions assertions")
}
