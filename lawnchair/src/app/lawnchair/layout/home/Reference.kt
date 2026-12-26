package app.lawnchair.layout.home

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Bounded geometric estimate only. A reference cannot select apps, request widgets or carry text.
 * Normalized centres are retained instead of the original Bitmap or URI.
 */
@ConsistentCopyVisibility
data class Reference internal constructor(
    val columns: Int,
    val rows: Int,
    val accent: Int,
    internal val centres: List<Pair<Float, Float>>,
    internal val background: Int,
    internal val dock: Boolean,
    internal val widgets: Int,
    private val observedColumns: Int = columns,
    private val observedRows: Int = rows,
) {
    init {
        require(columns in 1..32 && rows in 1..32) { "Use between 1 and 32 rows and columns." }
    }

    val summary: String
        get() {
            val margin = (100 * centres.minOf { min(it.first, 1f - it.first) }).toInt()
            val dockStatus = if (dock) "bottom band ignored" else "dock uncertain"
            val colors = "Background #%06X, accent #%06X".format(background and 0xffffff, accent and 0xffffff)
            return "Approx. $columns × $rows, ${centres.size} positions, $margin% side inset, $dockStatus. " +
                "$widgets possible widget regions ignored. $colors. Check spacing before applying."
        }

    internal fun fit(width: Int, height: Int): List<Cell> = centres.map { (x, y) ->
        fun mapAxis(value: Float, observed: Int, estimated: Int, actual: Int): Int {
            if (estimated == observed) return (value * actual).toInt().coerceIn(0, actual - 1)
            val slot = (value * estimated).toInt().coerceIn(0, estimated - 1)
            return ((slot + .5f) * actual / estimated).toInt().coerceAtMost(actual - 1)
        }
        Cell(mapAxis(x, observedColumns, columns, width), mapAxis(y, observedRows, rows, height))
    }
}

private data class Region(val x: Int, val y: Int, val width: Int, val height: Int, val area: Int)

private fun bucket(pixel: Int) = (pixel ushr 12 and 0xf00) or (pixel ushr 8 and 0xf0) or (pixel ushr 4 and 0xf)

private fun rgb(key: Int) = 0xff080808.toInt() or ((key and 0xf00) shl 12) or ((key and 0xf0) shl 8) or ((key and 0xf) shl 4)

private fun contrast(a: Int, b: Int): Int {
    fun delta(shift: Int) = abs((a ushr shift and 255) - (b ushr shift and 255))
    return max(delta(16), max(delta(8), delta(0)))
}

/** Estimate repeated icon-sized connected components on a dominant background. Fail closed on busy images. */
internal fun estimateReference(width: Int, height: Int, pixels: IntArray): Reference {
    val unclear = "No clear icon pattern. Choose a simpler screenshot or use a local arrangement."
    require(width in 32..512 && height in 32..512 && pixels.size == width * height) { unclear }
    val colors = IntArray(4096)
    for (pixel in pixels) colors[bucket(pixel)]++
    val primary = colors.indices.maxBy { colors[it] }
    require(colors[primary] >= pixels.size / 6) { unclear }
    val background = rgb(primary)
    colors[primary] = 0
    val mask = BooleanArray(pixels.size) { i ->
        pixels[i] ushr 24 > 160 && contrast(pixels[i], background) > 48
    }
    val queue = IntArray(pixels.size)
    val boxes = mutableListOf<Region>()
    val minSize = min(width, height) / 24
    for (index in mask.indices) {
        if (!mask[index]) continue
        queue[0] = index
        mask[index] = false
        var head = 0
        var tail = 1
        var left = width
        var top = height
        var right = 0
        var bottom = 0
        while (head < tail) {
            val i = queue[head++]
            val x = i % width
            val y = i / width
            left = min(left, x)
            top = min(top, y)
            right = max(right, x)
            bottom = max(bottom, y)
            fun add(position: Int) {
                if (mask[position]) {
                    mask[position] = false
                    queue[tail++] = position
                }
            }
            if (x > 0) add(i - 1)
            if (x + 1 < width) add(i + 1)
            if (y > 0) add(i - width)
            if (y + 1 < height) add(i + width)
        }
        val w = right - left + 1
        val h = bottom - top + 1
        if (min(w, h) >= minSize && tail >= w * h / 4) {
            boxes += Region((left + right) / 2, (top + bottom) / 2, w, h, tail)
            require(boxes.size <= 256) { unclear }
        }
    }

    val icons = boxes.filter {
        it.width in minSize..min(width, height) / 5 && it.height in (it.width * 2 / 3)..(it.width * 3 / 2) &&
            it.y in height / 20..height * 97 / 100 && it.area > 8
    }
    val bottom = icons.filter { it.y >= height * 86 / 100 }
    val dock = bottom.size >= 2
    val body = if (dock) icons - bottom.toSet() else icons
    require(body.size in 4..128) { unclear }
    fun bands(centres: List<Int>): List<Int> {
        val result = mutableListOf<Int>()
        for (value in centres.sorted()) {
            if (result.isEmpty() || value - result.last() > minSize) result += value
        }
        return result
    }
    val xs = bands(body.map { it.x })
    val ys = bands(body.map { it.y })
    require(xs.size in 2..12 && ys.size in 2..16 && body.size * 3 >= xs.size * ys.size) { unclear }
    val widgets = boxes.count { it.width >= width / 3 && it.height >= height / 14 }
    val accent = colors.indices.maxBy { key -> if (contrast(rgb(key), background) > 48) colors[key] else 0 }
    val usableHeight = if (dock) height * .86f else height.toFloat()
    val centres = body.sortedBy { it.y * width + it.x }.map { it.x.toFloat() / width to it.y / usableHeight }
    return Reference(xs.size, ys.size, rgb(accent), centres, background, dock, widgets)
}
