package app.lawnchair.layout.core

/** Portable style tokens only. Ordered, closed grammar. No file names, packages or executable values. */
data class Recipe(val accent: String, val black: Boolean, val labelPercent: Int) {
    init {
        require(accent.matches(Regex("[0-9a-f]{6}")) && labelPercent in 90..125)
    }

    fun encode() = """{"v":1,"accent":"$accent","blackDrawer":$black,"labels":$labelPercent}"""

    companion object {
        private val format = Regex("""\{"v":1,"accent":"([0-9a-f]{6})","blackDrawer":(true|false),"labels":([0-9]{2,3})\}""")

        fun decode(text: String): Recipe {
            val match = format.matchEntire(text.trim()) ?: error("Unknown style")
            return Recipe(match.groupValues[1], match.groupValues[2].toBooleanStrict(), match.groupValues[3].toInt())
        }
    }
}
