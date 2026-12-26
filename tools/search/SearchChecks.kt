package app.lawnchair.search.algorithms.engine.provider.apps

import app.lawnchair.ui.preferences.components.HiddenAppsInSearch
import java.util.Locale

private data class Entry(val title: String, val key: String)

fun main() {
    Locale.setDefault(Locale.US)
    var assertions = 0
    fun expect(value: Any?, expected: Any?) {
        check(value == expected) { "Expected $expected, got $value" }
        assertions++
    }

    fun rank(query: String, names: List<String>, limit: Int = names.size) =
        AppMatcher(query).rank(names.asSequence(), limit) { it }

    val names = listOf("City Maps", "Masp", "Maps for Travelers", "Maps", "Maps Pro", "Calendar")
    expect(rank("maps", names), listOf("Maps", "Maps Pro", "Maps for Travelers", "City Maps", "Masp"))
    expect(rank("Maps", names, 2), listOf("Maps", "Maps Pro"))
    expect(rank("map", names, 0), emptyList<String>())
    expect(rank("  \t ", names), emptyList<String>())
    expect(rank("gM", listOf("TGMail", "Google Maps", "Gmail")), listOf("Gmail", "Google Maps", "TGMail"))
    expect(rank("googel", listOf("Google Maps", "Google Play", "Google")), listOf("Google", "Google Maps", "Google Play"))
    expect(rank("ma goo", listOf("Calendar", "Google Maps")), listOf("Google Maps"))
    expect(rank("cafe", listOf("Cafe Tools", "Café", "CAFE\u0301")), listOf("Café", "CAFE\u0301", "Cafe Tools"))
    expect(rank("学校", listOf("学校", "学校の時間", "時間学校")), listOf("学校", "学校の時間", "時間学校"))
    for ((query, expected) in listOf(
        "Google Maps" to MatchType.EXACT_MATCH,
        "goo" to MatchType.DIRECT_PREFIX,
        "gm" to MatchType.INITIALS,
        "goo ma" to MatchType.TOKEN_PREFIX_ORDERED,
        "gle" to MatchType.SUBSTRING,
        "ma goo" to MatchType.ALL_TOKENS_PRESENT,
        "googel" to MatchType.FUZZY,
        "goole" to MatchType.FUZZY,
        "gogggle" to MatchType.FUZZY,
        "mops" to MatchType.FUZZY,
        "mp" to MatchType.NO_MATCH,
        "\u0301" to MatchType.NO_MATCH,
        "z".repeat(10000) to MatchType.NO_MATCH,
    )) {
        expect(AppMatcher(query).match("Google Maps").type, expected)
    }

    val visible = Entry("Teams", "example/Main#0")
    val hidden = Entry("Teams", "example/Other#0")
    val work = Entry("Teams", "example/Main#10")
    val catalog = sequenceOf(visible, hidden, work)
    fun simulateSearch(query: String, mode: String) = AppMatcher(query).rank(
        catalog.filter { it.key != hidden.key || HiddenAppsInSearch.showHidden(mode, it.title, query.lowercase()) },
        4,
    ) { it.title }
    expect(simulateSearch("Teams", HiddenAppsInSearch.NEVER), listOf(visible, work))
    expect(simulateSearch("Teams", "invalid"), listOf(visible, work))
    expect(simulateSearch("Tea", HiddenAppsInSearch.ALWAYS), listOf(visible, hidden, work))
    expect(simulateSearch("Team", HiddenAppsInSearch.IF_NAME_TYPED), listOf(visible, work))
    expect(simulateSearch("Teasm", HiddenAppsInSearch.IF_NAME_TYPED), listOf(visible, work))
    expect(simulateSearch("téams", HiddenAppsInSearch.IF_NAME_TYPED), listOf(visible, work))
    expect(simulateSearch("Teams", HiddenAppsInSearch.IF_NAME_TYPED), listOf(visible, hidden, work))
    expect(HiddenAppsInSearch.showHidden(HiddenAppsInSearch.IF_NAME_TYPED, "Café", "cafe"), false)
    expect(HiddenAppsInSearch.showHidden(HiddenAppsInSearch.IF_NAME_TYPED, "Café", "café"), true)

    val many = (0 until 500).map { "Maps Number $it" }
    expect(rank("maps", many, 10), many.take(10))
    val observed = mutableListOf<Long>()
    repeat(35) {
        val start = System.nanoTime()
        val results = rank("masp", many, 10)
        val elapsed = System.nanoTime() - start
        expect(results, many.take(10))
        if (it >= 5) observed += elapsed
    }
    observed.sort()
    println("PASS $assertions search assertions")
    println("500 synthetic titles, typo query, 5 warmups, 30 JVM samples in ns: $observed")
}
