package app.lawnchair.layout.core

import kotlinx.serialization.Serializable

/** The key is ComponentKey.toString() including the user. Only projected personal entries cross this boundary. */
data class Entry(val key: String, val label: String, val hints: List<String> = emptyList())

@Serializable
data class Group(val id: Int, val title: String, val rank: Int, val stamp: Long, val hidden: Boolean = false)

@Serializable
data class Member(val id: Int, val parent: Int, val key: String?, val rank: Int, val stamp: Long)

@Serializable
data class Rule(val destination: String, val active: Boolean = true)

data class Catalog(
    val apps: List<Entry>,
    val manual: Boolean = true,
    val hideSingles: Boolean = true,
    val hideMembers: Boolean = true,
    val policy: String = "",
) {
    val byKey = apps.associateBy { it.key }

    init {
        require(byKey.size == apps.size)
    }
}

data class Drawer(
    val groups: List<Group> = emptyList(),
    val members: List<Member> = emptyList(),
    val rules: Map<String, Rule> = emptyMap(),
) {
    val byId = groups.associateBy { it.id }
    val memberships = members.groupBy { it.key }
    val contents = members.groupBy { it.parent }

    fun names(key: String) = memberships[key].orEmpty().mapNotNull { byId[it.parent]?.title }

    fun shown(id: Int, catalog: Catalog): Boolean = contents[id].orEmpty().mapNotNull { it.key }
        .distinct().count { it in catalog.byKey } >= if (catalog.hideSingles) 2 else 1

    fun outside(key: String, catalog: Catalog) = !catalog.hideMembers || memberships[key].orEmpty().none { shown(it.parent, catalog) }
}

data class Snapshot(
    val catalog: Catalog,
    val drawer: Drawer,
    val generation: Long = 0,
    val nextGroup: Int = 1,
    val nextMember: Int = 1,
)

enum class Action { ADD, MOVE, REMOVE }

data class Choice(val target: String, val reason: String, val action: Action = Action.ADD)

data class Draft(
    val purposes: Set<String> = emptySet(),
    val general: Boolean = false,
    val locks: Set<String> = emptySet(),
    val rejected: Set<String> = emptySet(),
    val corrections: Map<String, Choice> = emptyMap(),
    val ruleEdits: Map<String, Rule?> = emptyMap(),
    val rename: Map<Int, String> = emptyMap(),
    val order: List<Int>? = null,
    val excludedGroups: Set<String> = emptySet(),
) {
    fun correct(key: String, choice: Choice, remember: Boolean): Draft {
        require(key !in locks)
        return copy(
            corrections = corrections + (key to choice),
            rejected = rejected - key,
            ruleEdits = if (remember) ruleEdits + (key to Rule(choice.target)) else ruleEdits - key,
        )
    }

    fun reject(key: String) = copy(rejected = rejected + key, ruleEdits = ruleEdits - key)
}

data class Plan(
    val base: Snapshot,
    val draft: Draft,
    val after: Drawer,
    val choices: Map<String, Choice>,
    val questions: Map<String, List<String>>,
    val errors: List<String>,
    val stamp: Long,
) {
    val ready get() = base.catalog.manual && errors.isEmpty() && base.drawer != after
}

fun safeLabel(text: String) = text.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").trim().take(72)

fun validName(s: String) = s.length in 1..40 && s == safeLabel(s) && '/' !in s && '#' !in s

object Organizer {
    val purposes = linkedMapOf(
        "School" to Regex("""\b(school|college|university|study|class(es|room)?|education|campus|moodle|canvas|quizlet|blackboard|duolingo|coursera|academics?|homework|student|learning)\b"""),
        "Work" to Regex("""\b(work|job|office|business|productivity|slack|teams|outlook|meet|zoom|asana|jira|professional|company|workplace)\b"""),
        "Development" to Regex("""\b(development|developers?|coding|code|programming|github|gitlab|termux|ide)\b"""),
    )

    /** Constraints only accumulate. A withdrawal discards the entire session at the UI boundary. */
    fun refine(draft: Draft, text: String, apps: List<Entry>): Draft {
        val lower = text.lowercase().trim().replace(Regex(""" and (?=leave |keep |lock |skip |exclude )"""), ", ")
        require(lower.length in 1..500)
        require(!Regex("""\b(delete|uninstall|hide|wipe|erase|gesture|reset|remove)\b""").containsMatchIn(lower)) {
            "Use the individual membership controls for removals. Other actions are unsupported."
        }
        val locks = draft.locks.toMutableSet()
        val keep = Regex("""\b(?:leave|lock|except|skip|keep|exclude|don't move|do not move)\s+(?:the\s+)?([^,.;!?]+)""")
        keep.findAll(lower).forEach { match ->
            val clause = match.groupValues[1].split(" where ", " in place", " alone", " as is", " unchanged", " fixed").first()
            for (name in clause.split(" and ")) {
                if (name.trim() in setOf("dock", "hotseat", "widgets", "shortcuts")) continue
                val found = apps.filter { it.label.equals(name.trim(), true) || it.label.lowercase().endsWith(" ${name.trim()}") }
                require(found.isNotEmpty()) { "Select the app to lock by hand. I couldn’t match that name." }
                locks.addAll(found.map { it.key })
            }
        }
        val positive = keep.replace(lower, "")
        val goals = purposes.filterValues { it.containsMatchIn(positive) }.keys
        val generic = Regex("""\b(sort|organize|group|categories|categorize|tidy)\b""").containsMatchIn(positive)
        require(goals.isNotEmpty() || generic || keep.containsMatchIn(lower) || "why" in lower || "explain" in lower) {
            "Try School, Work, Development or “group by category”. You can also edit any app below."
        }
        return draft.copy(
            purposes = draft.purposes + goals,
            general = draft.general || (generic && goals.isEmpty() && draft.purposes.isEmpty()),
            locks = locks,
            ruleEdits = draft.ruleEdits - locks,
        )
    }

    fun plan(base: Snapshot, draft: Draft, stamp: Long): Plan {
        val before = base.drawer
        val catalog = base.catalog
        val groups = before.groups.toMutableList()
        val members = before.members.toMutableList()
        val rules = before.rules.toMutableMap()
        val choices = linkedMapOf<String, Choice>()
        val questions = linkedMapOf<String, List<String>>()
        val errors = mutableListOf<String>()
        var groupId = base.nextGroup
        var itemId = base.nextMember
        var rank = groups.maxOfOrNull { it.rank } ?: -1
        val blocked = draft.locks + draft.rejected
        val order = draft.order
        if (order != null && (order.size != groups.size || order.toSet() != before.byId.keys)) errors += "Folder order changed"
        if (draft.rename.keys.any { it !in before.byId }) errors += "Unknown folder"
        for ((index, group) in groups.withIndex()) {
            val title = draft.rename[group.id] ?: group.title
            val next = order?.indexOf(group.id) ?: group.rank
            if (title == group.title && next == group.rank) continue
            if (!validName(title)) errors += "Enter a folder name of 1–40 characters"
            if (before.contents[group.id].orEmpty().any { it.key in draft.locks || it.key !in catalog.byKey }) {
                errors += "This folder contains a protected item"
            }
            groups[index] = group.copy(title = title, rank = next, stamp = stamp)
        }
        if (groups.distinctBy { it.title.lowercase() }.size != groups.size) errors += "Resolve duplicate folder names first"
        if ((draft.ruleEdits.keys + draft.corrections.keys).any { it !in catalog.byKey }) errors += "App no longer eligible"
        for ((key, value) in draft.ruleEdits) {
            if (key in blocked) continue
            if (value == null) {
                rules.remove(key)
            } else if (validName(value.destination)) {
                rules[key] = value
            } else {
                errors += "Invalid rule"
            }
        }
        val byName = groups.associateBy { it.title.lowercase() }.toMutableMap()
        val ranks = before.contents.mapValues { (_, items) -> items.maxOf { it.rank } }.toMutableMap()
        for (app in catalog.apps) {
            val key = app.key
            if (key in blocked) continue
            val existing = before.memberships[key].orEmpty()
            val explicit = draft.corrections[key]
            val rule = rules[key]?.takeIf { it.active && (draft.general || it.destination in draft.purposes) }
            val choice = when {
                explicit != null -> explicit

                rule != null -> Choice(rule.destination, "Saved rule")

                existing.isNotEmpty() -> continue

                else -> {
                    val label = app.label.lowercase()
                    val direct = draft.purposes.filter { purposes.getValue(it).containsMatchIn(label) }
                    val hints = app.hints.filter(::validName)
                    val matches = direct.ifEmpty {
                        draft.purposes.filter { purpose -> hints.any { purposes.getValue(purpose).containsMatchIn(it.lowercase()) } }
                    }.ifEmpty { if (draft.general) hints.distinct() else emptyList() }
                    if (matches.size != 1) {
                        if (draft.general || draft.purposes.isNotEmpty()) questions[key] = matches
                        continue
                    }
                    Choice(matches.single(), if (direct.isNotEmpty()) "Name matches purpose" else "Category · ${hints.joinToString()}")
                }
            }
            if (choice.target in draft.excludedGroups) continue
            if (!validName(choice.target)) {
                errors += "Check the proposed folder name"
                continue
            }
            val target = byName[choice.target.lowercase()]
            if (choice.action == Action.REMOVE) {
                val removed = existing.singleOrNull { it.parent == target?.id }
                if (removed == null) errors += "Membership changed" else members.remove(removed)
            } else {
                val destination = target ?: Group(groupId++, choice.target, ++rank, stamp).also {
                    groups.add(it)
                    byName[it.title.lowercase()] = it
                }
                if (choice.action == Action.MOVE) members.removeAll(existing.filter { it.parent != destination.id }.toSet())
                if (existing.none { it.parent == destination.id }) {
                    val next = (ranks[destination.id] ?: -1) + 1
                    ranks[destination.id] = next
                    members.add(Member(itemId++, destination.id, key, next, stamp))
                } else if (choice.action != Action.MOVE || existing.size == 1) {
                    continue
                }
            }
            choices[key] = choice
        }
        val after = Drawer(groups.sortedBy { it.id }, members.sortedBy { it.id }, rules)
        if (draft.locks.any { key ->
                before.memberships[key].orEmpty().any { before.shown(it.parent, catalog) != after.shown(it.parent, catalog) }
            }
        ) {
            errors += "A locked app would change visibility. Exclude the changes to its folder."
        }
        if (after.members.distinctBy { it.parent to it.key }.size != members.size) errors += "Resolve duplicate memberships first"
        if (choices.size > 500 || groupId - base.nextGroup > 64) errors += "Break this into smaller reviews"
        if (after.groups.any { it.id <= 0 || it.rank < 0 } || after.members.any { it.id <= 0 || it.rank < 0 }) {
            errors += "Invalid folder or member order"
        }
        if (catalog.apps.isEmpty()) errors += "No eligible apps. Nothing will change."
        return Plan(base, draft, after, choices, questions, errors.distinct(), stamp)
    }
}
