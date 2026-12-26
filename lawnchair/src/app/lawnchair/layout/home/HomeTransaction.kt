package app.lawnchair.layout.home

import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

private const val HISTORY = "editor_home_history_v1"
private const val MAX_MOVES = 512
private const val CORRUPT = "Home history is invalid. Make a fresh preview."
private const val STALE = "Home changed. Review a fresh preview."

internal fun fingerprint(parts: Iterable<String?>): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        // Length prefix distinguishes separators and nulls in labels or intent URIs.
        hash.update("${part?.length ?: -1}:".toByteArray())
        if (part != null) hash.update(part.toByteArray())
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(hash.digest())
}

/** Bound to the active launcher SQLite connection. The caller owns the transaction. */
internal interface HomeStore {
    fun readWorkspace(): WorkspaceSnapshot
    fun run(sql: String, vararg parameters: Any)
    fun scalar(sql: String): String?
}

private fun HomeStore.history(): String? {
    if (scalar("SELECT name FROM sqlite_master WHERE type='table' AND name='$HISTORY'") == null) return null
    return scalar("SELECT substr(receipt,1,65537) FROM $HISTORY WHERE id=1")
}

internal fun HomeStore.snapshot(): WorkspaceSnapshot {
    val layout = readWorkspace()
    return layout.copy(historyRevision = fingerprint(listOf(history())))
}

private fun WorkspaceSnapshot.encodeInverse(moves: List<HomeMove>, redo: Boolean): String {
    val byId = items.associateBy { it.id }
    val payload = buildString {
        append("1,$columns,$rows,$reservedFirstRow,$redo,${UUID.randomUUID()}")
        for (move in moves) {
            val item = byId.getValue(move.id)
            append("\n${item.id},${item.stamp},${item.screen},${move.toX},${move.toY},${move.fromX},${move.fromY}")
        }
    }
    return fingerprint(listOf(payload)) + "\n" + payload
}

private fun WorkspaceSnapshot.decodeInverse(receipt: String, redo: Boolean): List<HomeMove> {
    check(receipt.length <= 65536) { CORRUPT }
    val payload = receipt.substringAfter('\n')
    check(receipt.substringBefore('\n') == fingerprint(listOf(payload))) { CORRUPT }
    val rows = payload.lines()
    check(rows.size in 2..MAX_MOVES + 1) { CORRUPT }
    val header = rows.first().split(',')
    check(header.size == 6 && header[0] == "1") { CORRUPT }
    check(header[1] == columns.toString() && header[2] == this.rows.toString() && header[3] == reservedFirstRow.toString()) { STALE }
    check(header[4] == redo.toString()) { if (redo) "Nothing to redo on Home." else "Nothing to undo on Home." }
    val byId = items.associateBy { it.id }
    return rows.drop(1).map { row ->
        val fields = row.split(',')
        check(fields.size == 7) { CORRUPT }
        val item = byId[fields[0].toLongOrNull()] ?: error(STALE)
        check(item.stamp == fields[1] && item.label != null) { STALE }
        fun number(index: Int) = fields[index].toIntOrNull() ?: error(CORRUPT)
        HomeMove(item.id, item.label, number(2), number(3), number(4), number(5), number(6))
    }
}

/**
 * One durable action and its inverse live together in the active favorites DB.
 * Replacing an old action discards redo. No package name, label, intent or image enters history.
 */
internal fun HomeStore.stage(
    plan: HomePlan?,
    redo: Boolean = false,
    verifyLoaded: (WorkspaceSnapshot) -> Unit = {},
): WorkspaceSnapshot {
    val current = snapshot()
    current.cells()
    val moves = if (plan != null) {
        check(plan.base == current) { STALE }
        val canonical = current.plan(plan.style, plan.locked, plan.reference, plan.lockedLabels)
        check(canonical.conflicts.isEmpty() && canonical.moves == plan.moves) { STALE }
        canonical.moves
    } else {
        val inverse = history() ?: error("No Home edit to restore.")
        current.decodeInverse(inverse, redo)
    }
    check(moves.size in 1..MAX_MOVES) { "Choose between 1 and $MAX_MOVES changes." }
    val expected = current.moved(moves)
    val receipt = current.encodeInverse(moves, redo = plan == null && !redo)
    for (move in moves) {
        run(
            "UPDATE favorites SET cellX=?,cellY=? WHERE _id=? AND screen=? AND cellX=? AND cellY=? " +
                "AND container=-100 AND itemType=0 AND spanX=1 AND spanY=1",
            move.toX,
            move.toY,
            move.id,
            move.screen,
            move.fromX,
            move.fromY,
        )
    }
    run("CREATE TABLE IF NOT EXISTS $HISTORY (id INTEGER PRIMARY KEY CHECK(id=1),receipt TEXT NOT NULL)")
    run("INSERT OR REPLACE INTO $HISTORY(id,receipt) VALUES(1,?)", receipt)
    check(history() == receipt) { CORRUPT }
    val actual = snapshot()
    check(actual == expected.copy(historyRevision = fingerprint(listOf(receipt)))) { STALE }
    verifyLoaded(current)
    return actual
}
