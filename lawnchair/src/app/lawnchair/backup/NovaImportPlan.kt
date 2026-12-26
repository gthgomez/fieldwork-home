package app.lawnchair.backup

import kotlin.math.roundToInt

internal enum class NovaKind { APP, SHORTCUT, FOLDER, WIDGET, OTHER }

internal enum class NovaSkip {
    PROFILE,
    GEOMETRY,
    UNSUPPORTED,
    REBIND,
    MISSING_WIDGET,
    UNRESOLVED,
    FOLDER,
    OVERFLOW,
}

internal data class NovaGrid(
    val columns: Int,
    val rows: Int,
    val profile: Long,
    val firstPage: Int,
    val database: String,
) {
    init {
        require(columns in 1..32 && rows in 1..32 && profile >= 0)
        require(firstPage in 1..(Int.MAX_VALUE - 32))
    }
}

/** Only resolved, locally generated intents can reach the model. */
internal data class NovaTarget(val title: String, val intent: String?)

internal data class NovaItem(
    val id: Int,
    val profile: Long?,
    val kind: NovaKind,
    val container: Int,
    val screen: Int,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val target: NovaTarget?,
    val smartContainer: Int? = null,
    val installedWidget: Boolean = false,
)

internal data class NovaPlacement(
    val source: Int,
    val kind: NovaKind,
    val target: NovaTarget,
    val page: Int,
    val x: Int,
    val y: Int,
    val folder: Int? = null,
    val rank: Int = 0,
    val adjusted: Boolean = false,
)

internal data class NovaImportPlan(
    val grid: NovaGrid,
    val placements: List<NovaPlacement>,
    val skipped: Map<Int, NovaSkip>,
)

internal const val NOVA_MAX_ITEMS = 1024
private const val MAX_PAGES = 32
private const val DESKTOP = -100
private const val DOCK = -101

/** Source identifiers never become SQL. Missing fields stay unknown. */
internal fun novaQuery(names: Set<String>): String {
    val columns = listOf(
        "_id", "itemType", "container", "screen", "cellX", "cellY", "spanX", "spanY",
        "profileId", "title", "intent", "appWidgetProvider",
    ).joinToString { if (it in names) it else "NULL" }
    return "SELECT $columns FROM favorites LIMIT ${NOVA_MAX_ITEMS + 1}"
}

/** Preserve all live pages, including the dock. Only append supported items to new pages. */
internal fun planNovaImport(rows: List<NovaItem>, grid: NovaGrid): NovaImportPlan {
    require(rows.size in 1..NOVA_MAX_ITEMS)
    require(rows.all { it.id >= 0 } && rows.distinctBy { it.id }.size == rows.size)
    val skipped = sortedMapOf<Int, NovaSkip>()
    val order = compareBy<NovaItem>({ it.screen }, { it.y }, { it.x }, { it.id })
    val eligible = rows.sortedWith(order).filter { row ->
        val reason = when {
            row.profile != grid.profile -> NovaSkip.PROFILE

            row.kind == NovaKind.WIDGET -> if (row.installedWidget) NovaSkip.REBIND else NovaSkip.MISSING_WIDGET

            row.kind == NovaKind.OTHER -> NovaSkip.UNSUPPORTED

            row.width != 1.0 || row.height != 1.0 || row.screen < 0 ||
                row.x !in 0.0..1024.0 || row.y !in 0.0..1024.0 -> NovaSkip.GEOMETRY

            row.target == null -> NovaSkip.UNRESOLVED

            row.kind == NovaKind.FOLDER && row.container != DESKTOP && row.container != DOCK -> NovaSkip.FOLDER

            else -> null
        }
        if (reason != null) skipped[row.id] = reason
        reason == null
    }

    val roots = eligible.filter { it.container == DESKTOP || it.container == DOCK }
    val folders = roots.filter { it.kind == NovaKind.FOLDER }
    val folderIds = folders.map { it.id }.toSet()
    val aliases = folders.groupBy { it.smartContainer }
    val children = mutableMapOf<Int, MutableList<NovaItem>>()
    for (child in eligible) {
        val parent = when (val key = child.container) {
            DESKTOP, DOCK -> continue
            in folderIds -> key
            in -299..-200 -> aliases[key]?.singleOrNull()?.id
            else -> null
        }
        if (parent == null) {
            skipped[child.id] = NovaSkip.FOLDER
        } else {
            children.getOrPut(parent) { mutableListOf() }.add(child)
        }
    }

    val placements = mutableListOf<NovaPlacement>()
    var page = grid.firstPage - 1
    val capacity = grid.rows * grid.columns
    val pages = roots.groupBy { if (it.container == DOCK) -1 else it.screen }
    for ((sourcePage, items) in pages.entries.sortedBy { it.key.toUInt() }) {
        var occupied = mutableSetOf<Int>()
        for (item in items) {
            val members = children[item.id].orEmpty()
            if (item.kind == NovaKind.FOLDER && members.size < 2) {
                // Launcher dissolves singleton folders. Avoid promising a different result.
                skipped[item.id] = NovaSkip.FOLDER
                members.forEach { skipped[it.id] = NovaSkip.FOLDER }
                continue
            }
            if (occupied.isEmpty() || occupied.size == capacity) {
                if (page + 1 >= grid.firstPage + MAX_PAGES) {
                    skipped[item.id] = NovaSkip.OVERFLOW
                    members.forEach { skipped[it.id] = NovaSkip.OVERFLOW }
                    continue
                }
                occupied = mutableSetOf()
                page++
            }
            val wantedX = item.x.roundToInt()
            val wantedY = if (sourcePage < 0) grid.rows - 1 else item.y.roundToInt()
            val wanted = wantedY * grid.columns + wantedX
            val cell = if (wantedX < grid.columns && wantedY < grid.rows && wanted !in occupied) {
                wanted
            } else {
                (0 until capacity).first { it !in occupied }
            }
            occupied += cell
            val x = cell % grid.columns
            val y = cell / grid.columns
            placements += NovaPlacement(
                item.id,
                item.kind,
                checkNotNull(item.target),
                page,
                x,
                y,
                adjusted = sourcePage < 0 || item.x != x.toDouble() || item.y != y.toDouble(),
            )
            members.forEachIndexed { rank, child ->
                placements += NovaPlacement(
                    child.id,
                    child.kind,
                    checkNotNull(child.target),
                    0,
                    0,
                    0,
                    folder = item.id,
                    rank = rank,
                )
            }
        }
    }
    check(placements.size + skipped.size == rows.size)
    return NovaImportPlan(grid, placements, skipped)
}

/** The caller owns a single transaction. Failure here must escape before marking it successful. */
internal inline fun commitNovaImport(
    plan: NovaImportPlan,
    verifyStaging: () -> Boolean,
    currentGrid: () -> NovaGrid,
    insert: (NovaPlacement) -> Unit,
    readBack: () -> Boolean,
) {
    require(plan.placements.isNotEmpty())
    check(verifyStaging()) { "Staged Nova layout failed validation" }
    check(currentGrid() == plan.grid) { "Home changed during review" }
    plan.placements.forEach(insert)
    check(readBack()) { "Imported layout did not match review" }
}
