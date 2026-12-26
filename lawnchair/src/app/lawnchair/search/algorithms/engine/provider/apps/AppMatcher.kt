package app.lawnchair.search.algorithms.engine.provider.apps

import java.text.Normalizer
import java.util.Locale

internal data class MatchResult(val score: Float, val type: MatchType, val tokenOnly: Boolean = false)

internal enum class MatchType(val priority: Int) {
    EXACT_MATCH(0),
    DIRECT_PREFIX(1),
    INITIALS(2),
    TOKEN_PREFIX_ORDERED(3),
    SUBSTRING(4),
    ALL_TOKENS_PRESENT(5),
    FUZZY(6),
    NO_MATCH(7),
}

/** One query shared by the drawer, taskbar and device search. Callers filter visibility first. */
internal class AppMatcher(rawQuery: String) {
    private val locale = Locale.getDefault()
    private val query = stripDiacritics(rawQuery.lowercase(locale)).trim()
    private val queryTokens = query.split(whitespace)

    // Sort the item itself with its score. Equal labels can have different components or users.
    fun <T> rank(items: Sequence<T>, limit: Int, title: (T) -> String): List<T> {
        if (query.isEmpty() || limit <= 0) return emptyList()
        return items.mapNotNull { item ->
            val result = match(title(item))
            if (result.type == MatchType.NO_MATCH) null else item to result
        }.sortedWith(compareBy({ it.second.type.priority }, { -it.second.score }, { it.second.tokenOnly }))
            .take(limit)
            .map { it.first }
            .toList()
    }

    fun match(appName: String): MatchResult {
        if (query.isEmpty()) return noMatch
        val app = stripDiacritics(appName.lowercase(locale))

        if (app == query) return MatchResult(1.0f, MatchType.EXACT_MATCH)

        if (app.startsWith(query)) {
            val ratio = query.length.toFloat() / app.length
            return MatchResult(0.9f + 0.05f * ratio, MatchType.DIRECT_PREFIX)
        }

        val tokens = app.split(whitespace).filter { it.isNotEmpty() }
        if (queryTokens.size == 1 && query.length <= tokens.size &&
            query.indices.all { tokens[it].first() == query[it] }
        ) {
            return MatchResult(0.88f, MatchType.INITIALS)
        }

        if (queryTokens.size <= tokens.size && queryTokens.indices.all { tokens[it].startsWith(queryTokens[it]) }) {
            return MatchResult(0.82f, MatchType.TOKEN_PREFIX_ORDERED)
        }

        if (app.contains(query)) return MatchResult(0.72f, MatchType.SUBSTRING)

        if (queryTokens.size in 2..MAX_FUZZY_LENGTH && queryTokens.all { part -> tokens.any { it.startsWith(part) } }) {
            return MatchResult(0.68f, MatchType.ALL_TOKENS_PRESENT)
        }

        // Do not offer guesses for short queries, or run unbounded edit distance on pasted text.
        if (query.length !in 3..MAX_FUZZY_LENGTH) return noMatch
        val whole = similarity(app)
        var score = whole
        if (tokens.size > 1) {
            for (token in tokens) score = maxOf(score, similarity(token))
        }
        return if (score >= MIN_SIMILARITY) MatchResult(score, MatchType.FUZZY, tokenOnly = score > whole) else noMatch
    }

    /**
     * Normalized optimal string alignment distance. A missing, extra or substituted character
     * and a single swap of adjacent characters each cost one edit. Only three rows are needed.
     */
    private fun similarity(text: String): Float {
        val length = maxOf(text.length, query.length)
        if (length > MAX_FUZZY_LENGTH || minOf(text.length, query.length) < length * MIN_SIMILARITY) return 0f
        var older = IntArray(query.length + 1)
        var previous = IntArray(query.length + 1) { it }
        var current = IntArray(query.length + 1)
        for (i in 1..text.length) {
            current[0] = i
            for (j in 1..query.length) {
                val replace = if (text[i - 1] == query[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + replace)
                if (i > 1 && j > 1 && text[i - 1] == query[j - 2] && text[i - 2] == query[j - 1]) {
                    current[j] = minOf(current[j], older[j - 2] + 1)
                }
            }
            val spare = older
            older = previous
            previous = current
            current = spare
        }
        return 1f - previous[query.length].toFloat() / length
    }

    companion object {
        private const val MIN_SIMILARITY = 0.65f
        private const val MAX_FUZZY_LENGTH = 64
        private val noMatch = MatchResult(0f, MatchType.NO_MATCH)
        private val whitespace = Regex("\\s+")
        private val diacritics = Regex("\\p{M}+")

        fun stripDiacritics(text: String): String {
            if (text.all { it.code < 128 }) return text
            return Normalizer.normalize(text, Normalizer.Form.NFKD).replace(diacritics, "")
        }
    }
}
