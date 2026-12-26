package app.lawnchair.layout.home

import kotlin.math.abs

enum class HomeStyle { LOWER, COMPACT, REFERENCE }

data class HomeMove(
    val id: Long,
    val label: String,
    val screen: Int,
    val fromX: Int,
    val fromY: Int,
    val toX: Int,
    val toY: Int,
) {
    internal fun inverse() = copy(fromX = toX, fromY = toY, toX = fromX, toY = fromY)
}

internal data class Cell(val x: Int, val y: Int)

// Only an eligible personal launcher activity has a label. Every other rectangle is fixed.
// stamp fingerprints identity and all non-coordinate fields, never used as an app identifier.
internal data class Placement(
    val id: Long,
    val screen: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val stamp: String,
    val label: String? = null,
)

internal data class WorkspaceSnapshot(
    val columns: Int,
    val rows: Int,
    val reservedFirstRow: Int,
    val revision: String,
    val historyRevision: String = "",
    val items: List<Placement>,
) {
    fun cells(): Map<Int, Occupied> {
        check(reservedFirstRow in 0..columns) { "Smartspace changed. Refresh Home." }
        check(items.distinctBy { it.id }.size == items.size) { "Duplicate placement ID." }
        val result = mutableMapOf<Int, Occupied>()
        for (item in items) {
            check(item.screen >= 0) { "Home has a temporary page. Try again." }
            val grid = result.getOrPut(item.screen) {
                Occupied(columns, rows).also {
                    if (item.screen == 0 && reservedFirstRow > 0) it.reserve(0, 0, reservedFirstRow, 1)
                }
            }
            grid.reserve(item.x, item.y, item.width, item.height)
        }
        return result
    }

    // Validate the entire final state, allowing swaps but never overwriting a fixed rectangle.
    fun moved(moves: List<HomeMove>): WorkspaceSnapshot {
        val byId = moves.associateBy { it.id }
        check(byId.size == moves.size) { "Repeated Home move." }
        val next = items.map { item ->
            val move = byId[item.id] ?: return@map item
            check(
                item.screen == move.screen && item.x == move.fromX && item.y == move.fromY &&
                    item.label == move.label && item.width == 1 && item.height == 1,
            ) { "Icon changed or locked. Review Home again." }
            item.copy(x = move.toX, y = move.toY)
        }
        check(next.count { it.id in byId } == moves.size) { "An icon was removed." }
        return copy(items = next).also { it.cells() }
    }
}

/** Check dimensions before addition or indexing, including malicious Int.MAX_VALUE inputs. */
internal class Occupied(private val columns: Int, private val rows: Int) {
    init {
        require(columns in 1..32 && rows in 1..32) { "Unsupported Home grid." }
    }

    private val used = BooleanArray(columns * rows)

    fun vacant(x: Int, y: Int, width: Int, height: Int): Boolean {
        if (width !in 1..columns || height !in 1..rows || x !in 0..columns - width || y !in 0..rows - height) return false
        for (row in y until y + height) {
            for (column in x until x + width) {
                if (used[row * columns + column]) return false
            }
        }
        return true
    }

    fun reserve(x: Int, y: Int, width: Int, height: Int) {
        check(vacant(x, y, width, height)) { "Home contains an overlap or invalid span. Resolve it before moving icons." }
        for (row in y until y + height) {
            for (column in x until x + width) used[row * columns + column] = true
        }
    }

    fun firstFit(width: Int, height: Int): Cell? {
        for (y in 0 until rows) {
            for (x in 0 until columns) if (vacant(x, y, width, height)) return Cell(x, y)
        }
        return null
    }
}

class HomePlan internal constructor(
    internal val base: WorkspaceSnapshot,
    internal val style: HomeStyle,
    internal val locked: Set<Long>,
    internal val reference: Reference?,
    internal val lockedLabels: Set<String>,
    val moves: List<HomeMove>,
    val summary: String,
    val conflicts: List<String>,
) {
    val columns get() = base.columns
    val rows get() = base.rows
}

internal fun WorkspaceSnapshot.plan(
    style: HomeStyle,
    locked: Set<Long> = emptySet(),
    reference: Reference? = null,
    lockedLabels: Set<String> = emptySet(),
): HomePlan {
    val occupancy = cells()
    val conflicts = mutableListOf<String>()
    val moves = mutableListOf<HomeMove>()
    val locks = lockedLabels.map { it.trim().lowercase() }.toSet()
    val matched = mutableSetOf<String>()
    val eligible = items.filter { item ->
        val name = item.label?.lowercase() ?: return@filter false
        val protected = locks.filter { it.isNotBlank() && it in name }
        matched.addAll(protected)
        protected.isEmpty() && item.id !in locked
    }
    if (matched != locks) conflicts.add("A requested lock could not be matched. Check app names.")
    if (style == HomeStyle.REFERENCE && reference == null) conflicts.add("Choose an image first.")
    var skipped = 0
    var full = 0
    for ((screen, page) in eligible.groupBy { it.screen }.toSortedMap()) {
        val grid = occupancy.getValue(screen)
        val icons = page.sortedWith(compareBy({ it.y }, { it.x }, { it.id }))
        val occupied = icons.associateBy { Cell(it.x, it.y) }
        val spaces = buildList {
            for (y in 0 until rows) {
                for (x in 0 until columns) {
                    if (grid.vacant(x, y, 1, 1) || Cell(x, y) in occupied) add(Cell(x, y))
                }
            }
        }
        if (grid.firstFit(1, 1) == null) full++
        val targets = when (style) {
            HomeStyle.COMPACT -> spaces

            HomeStyle.LOWER -> spaces.sortedByDescending { it.y }

            HomeStyle.REFERENCE -> {
                val desired = reference?.fit(columns, rows).orEmpty()
                val usable = desired.distinct().filter { it in spaces }
                skipped += desired.size - minOf(usable.size, icons.size)
                usable
            }
        }.take(icons.size)
        // Keep every icon already on a chosen cell. Reassign only the remaining icons.
        val remaining = icons.filterNot { Cell(it.x, it.y) in targets }.toMutableList()
        for (cell in targets) {
            if (cell in occupied) continue
            val icon = remaining.minBy { abs(cell.x - it.x) + abs(cell.y - it.y) }
            remaining.remove(icon)
            moves += HomeMove(icon.id, checkNotNull(icon.label), screen, icon.x, icon.y, cell.x, cell.y)
        }
    }
    moved(moves)
    val summary = buildString {
        append("$columns×$rows • ${moves.size} moves on existing pages. ")
        append("Dock, widgets, folders, shortcuts and locked placements stay fixed.")
        if (full > 0) append(" Full pages: $full. No pages added.")
        if (style == HomeStyle.REFERENCE) {
            append(" Pattern repeated per page. $skipped positions unavailable or unfilled. No image identities imported.")
        }
    }
    return HomePlan(this, style, locked.toSet(), reference, lockedLabels.toSet(), moves.toList(), summary, conflicts.toList())
}
