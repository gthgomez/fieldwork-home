package app.lawnchair.layout.core

import kotlinx.serialization.Serializable

/** Only changed rows go into private history. A folder is never replaced to edit its title. */
@Serializable
data class Slice(
    val groups: List<Group>,
    val members: List<Member>,
    val rules: Map<String, Rule>,
)

@Serializable
data class Receipt(
    val id: String,
    val before: Slice,
    val after: Slice,
    val owners: Map<String, List<Int>>,
    val parentNames: Map<Int, String>,
) {
    companion object {
        fun from(id: String, old: Drawer, new: Drawer): Receipt {
            fun difference(a: Drawer, b: Drawer) = Slice(
                a.groups - b.groups.toSet(),
                a.members - b.members.toSet(),
                a.rules.filter { it.value != b.rules[it.key] },
            )
            val left = difference(old, new)
            val right = difference(new, old)
            val keys = (left.members + right.members).map { requireNotNull(it.key) }.distinct()
            val changed = (left.groups + right.groups).map { it.id }
            val parents = (left.members + right.members).map { it.parent }.distinct() - changed.toSet()
            return Receipt(
                id,
                left,
                right,
                keys.associateWith { key -> old.memberships[key].orEmpty().map { it.parent }.sorted() },
                parents.associateWith { old.byId.getValue(it).title },
            )
        }
    }

    fun invert(current: Drawer, catalog: Catalog, undo: Boolean): Drawer {
        fun guard(ok: Boolean) = check(ok) { "History conflicts with a later edit or profile change. Review again." }
        guard(catalog.manual)
        val expected = if (undo) after else before
        val wanted = if (undo) before else after
        val groups = (expected.groups + wanted.groups).map { it.id }.toSet()
        val members = (expected.members + wanted.members).map { it.id }.toSet()
        val rules = expected.rules.keys + wanted.rules.keys
        guard(current.groups.filter { it.id in groups } == expected.groups)
        guard(current.members.filter { it.id in members } == expected.members)
        guard(current.rules.filterKeys { it in rules } == expected.rules)
        guard((rules + owners.keys).all { it in catalog.byKey })
        guard(parentNames.all { current.byId[it.key]?.title == it.value })
        for ((key, original) in owners) {
            val destinations = if (undo) {
                (original - before.members.filter { it.key == key }.map { it.parent }.toSet()) +
                    after.members.filter { it.key == key }.map { it.parent }
            } else {
                original
            }
            guard(current.memberships[key].orEmpty().map { it.parent }.sorted() == destinations.sorted())
        }

        val result = Drawer(
            (current.groups.filterNot { it.id in groups } + wanted.groups).sortedBy { it.id },
            (current.members.filterNot { it.id in members } + wanted.members).sortedBy { it.id },
            current.rules - rules + wanted.rules,
        )
        guard(result.members.all { it.parent in result.byId })
        guard(result.groups.distinctBy { it.title.lowercase() }.size == result.groups.size)
        guard(result.members.distinctBy { it.parent to it.key }.size == result.members.size)
        guard(wanted.members.all { added -> result.contents.getValue(added.parent).count { it.rank == added.rank } == 1 })
        guard(wanted.groups.all { added -> result.groups.count { it.rank == added.rank } == 1 })
        return result
    }
}

@Serializable
data class Journal(
    val generation: Long = 0,
    val rules: Map<String, Rule> = emptyMap(),
    val undo: List<Receipt> = emptyList(),
    val redo: List<Receipt> = emptyList(),
) {
    fun commit(approved: Plan, current: Snapshot, id: String): Journal {
        check(current == approved.base && generation == current.generation) { "Stale review. Refresh and inspect the new layout." }
        check(approved.ready && Organizer.plan(current, approved.draft, approved.stamp) == approved)
        check((undo + redo).none { it.id == id })
        val receipt = Receipt.from(id, current.drawer, approved.after)
        check(receipt.invert(approved.after, current.catalog, true) == current.drawer)
        return Journal(generation + 1, approved.after.rules, (undo + receipt).takeLast(8))
    }

    fun step(current: Snapshot, back: Boolean): Pair<Drawer, Journal> {
        check(current.generation == generation)
        val entry = (if (back) undo else redo).lastOrNull() ?: error("No matching history")
        val target = entry.invert(current.drawer, current.catalog, back)
        val next = if (back) {
            copy(undo = undo.dropLast(1), redo = redo + entry)
        } else {
            copy(redo = redo.dropLast(1), undo = undo + entry)
        }
        return target to next.copy(generation = generation + 1, rules = target.rules)
    }
}

/** The caller owns a single transaction including save, readback and journal update. */
interface Rows {
    fun deleteMember(id: Int)
    fun deleteEmpty(id: Int)
    fun put(group: Group, existing: Boolean)
    fun insert(member: Member)
}

fun Rows.writeChanges(old: Drawer, target: Drawer) {
    for (member in old.members - target.members.toSet()) deleteMember(member.id)
    for (group in old.groups) if (group.id !in target.byId) deleteEmpty(group.id)
    for (group in target.groups - old.groups.toSet()) put(group, group.id in old.byId)
    for (member in target.members - old.members.toSet()) insert(member)
}
