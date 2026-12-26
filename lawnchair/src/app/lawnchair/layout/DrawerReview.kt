package app.lawnchair.layout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lawnchair.layout.core.Action
import app.lawnchair.layout.core.Choice
import app.lawnchair.layout.core.Drawer
import app.lawnchair.layout.core.Entry
import app.lawnchair.layout.core.Organizer
import app.lawnchair.layout.core.Plan
import app.lawnchair.layout.core.safeLabel
import app.lawnchair.layout.core.validName

internal fun LazyListScope.drawer(
    m: LayoutModel,
    plan: Plan,
    edit: (Entry) -> Unit,
    consent: () -> Unit,
    import: () -> Unit,
) {
    val before = plan.base.drawer
    val after = plan.after
    val catalog = plan.base.catalog
    val draft = plan.draft
    val groups = after.groups.sortedBy { it.rank }
    val changed = groups.filter { group ->
        before.byId[group.id] != group || before.contents[group.id] != after.contents[group.id]
    }
    val visibleChanges = catalog.apps.filter { before.outside(it.key, catalog) != after.outside(it.key, catalog) }
    val affected = plan.choices.keys + draft.ruleEdits.keys + visibleChanges.map { it.key }
    item {
        Panel {
            Text("Offline rules", style = MaterialTheme.typography.titleMedium)
            if (!catalog.manual) {
                Text("Caddy groups apps automatically. This is a preview of your separate manual folders. Switch mode separately to edit them.")
                ActionButton("Switch to manual now") { m.manual() }
            }
            Text("${affected.size} affected · ${changed.size} folders · ${draft.locks.size} locked · ${plan.questions.size} undecided")
            Text(
                (if (catalog.hideSingles) "Single-app folders stay hidden." else "Single-app folders appear.") +
                    (if (catalog.hideMembers) " Visible groups replace loose icons." else " Loose icons remain."),
            )
            if (draft.locks.isNotEmpty()) Text("Locked · " + draft.locks.mapNotNull { catalog.byKey[it]?.label }.joinToString())
            plan.errors.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            Actions {
                ActionButton("By purpose") { m.edit(draft.copy(purposes = Organizer.purposes.keys, general = false)) }
                ActionButton("By category") { m.edit(draft.copy(general = true, purposes = emptySet())) }
                ActionButton("Manual") { m.edit(draft.copy(general = false, purposes = emptySet())) }
            }
            Actions {
                ActionButton(if (m.allApps) "Only changes" else "All ${catalog.apps.size} apps") { m.allApps = !m.allApps }
                ActionButton(if (m.showFolders) "Only affected folders" else "Manage folders") { m.showFolders = !m.showFolders }
            }
            if (draft.excludedGroups.isNotEmpty()) {
                ActionButton("Restore excluded groups") { m.edit(draft.copy(excludedGroups = emptySet())) }
            }
        }
    }
    items(if (m.showFolders) groups else changed) { group ->
        val old = before.byId[group.id]
        fun summary(state: Drawer): String {
            val row = state.byId[group.id] ?: return "New folder"
            val count = state.contents[row.id].orEmpty().count { it.key in catalog.byKey }
            val visibility = if (state.shown(row.id, catalog)) "shown" else "hidden"
            return "${row.rank + 1}. ${safeLabel(row.title)} · $count apps · $visibility"
        }
        Panel {
            Text(summary(before) + "  →  " + summary(after), style = MaterialTheme.typography.titleMedium)
            var title by remember(group) { mutableStateOf(group.title) }
            OutlinedTextField(title, { title = it.take(40) }, label = { Text("Folder name") }, singleLine = true)
            Actions {
                ActionButton("Rename", validName(title) && title != group.title) {
                    if (old != null) {
                        val retarget = plan.choices.filterValues { it.target.equals(group.title, true) }
                            .mapValues { it.value.copy(target = title) }
                        m.edit(draft.copy(rename = draft.rename + (group.id to title), corrections = draft.corrections + retarget))
                    } else {
                        val changes = plan.choices.filterValues { it.target == group.title }.mapValues { it.value.copy(target = title) }
                        m.edit(draft.copy(corrections = draft.corrections + changes))
                    }
                }
                if (old == null) {
                    ActionButton("Exclude folder") { m.edit(draft.copy(excludedGroups = draft.excludedGroups + group.title)) }
                } else {
                    val ids = draft.order ?: before.groups.sortedBy { it.rank }.map { it.id }
                    val index = ids.indexOf(old.id)
                    fun shift(delta: Int) {
                        val reordered = ids.toMutableList()
                        reordered.add(index + delta, reordered.removeAt(index))
                        m.edit(draft.copy(order = reordered))
                    }
                    ActionButton("Earlier", index > 0) { shift(-1) }
                    ActionButton("Later", index < ids.lastIndex) { shift(1) }
                    if (old.title != group.title) {
                        ActionButton("Keep name") {
                            m.edit(
                                draft.copy(
                                    rename = draft.rename - old.id,
                                    corrections = draft.corrections.mapValues { (_, choice) ->
                                        if (choice.target == group.title) choice.copy(target = old.title) else choice
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
    item {
        Column {
            if (plan.questions.isNotEmpty()) {
                Text("Select undecided apps for a second opinion. Up to 8 for Nano or 20 for a file. Nothing is shared automatically.")
                Actions {
                    ActionButton("Nano (${m.selected.size})", m.selected.size in 1..8, consent)
                    ActionButton("Review export", m.selected.isNotEmpty()) { m.prepareExport() }
                    if (m.ticket != null) {
                        ActionButton("Import proposal", true, import)
                        ActionButton("Revoke") { m.revoke() }
                    }
                }
            }
            OutlinedTextField(
                m.filter,
                { m.filter = it.take(80) },
                label = { Text("Find a personal app") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    val apps = catalog.apps.filter {
        (
            m.filter.isNotBlank() || m.allApps || it.key in affected || it.key in draft.locks ||
                it.key in plan.questions || it.key in draft.rejected || it.key in after.rules
            ) &&
            it.label.contains(m.filter, ignoreCase = true)
    }.sortedWith(compareBy<Entry> { it.key !in affected }.thenBy { it.key !in draft.locks }.thenBy { it.label })
    items(apps, key = { it.key }) { app ->
        val key = app.key
        val choice = plan.choices[key]
        val locked = key in draft.locks
        val rejected = key in draft.rejected
        val question = plan.questions[key]
        fun where(state: Drawer): String {
            val names = state.names(key).map(::safeLabel).toMutableList()
            if (state.outside(key, catalog)) names.add("Loose")
            return names.joinToString(" + ")
        }
        Panel {
            Text(app.label, style = MaterialTheme.typography.titleMedium)
            Text(key.substringBeforeLast('#'), style = MaterialTheme.typography.bodySmall)
            Text(where(before) + if (where(before) == where(after)) " · unchanged" else "  →  " + where(after))
            when {
                locked -> Text("Locked for this review")
                rejected -> Text("Excluded from this review")
                choice != null -> Text("${choice.action} · ${choice.reason}")
                question != null -> Text(if (question.isEmpty()) "No clear match" else "Conflict · ${question.joinToString()}")
            }
            val rule = after.rules[key]
            if (rule != null) {
                Text("Rule · ${rule.destination} · " + if (rule.active) "active" else "paused")
                if (!locked) {
                    Actions {
                        ActionButton(if (rule.active) "Pause" else "Resume") {
                            m.edit(draft.copy(ruleEdits = draft.ruleEdits + (key to rule.copy(active = !rule.active))))
                        }
                        ActionButton("Forget rule") { m.edit(draft.copy(ruleEdits = draft.ruleEdits + (key to null))) }
                    }
                }
            } else if (key in before.rules) {
                Text("Rule will be removed")
            }
            Actions {
                if (!locked) {
                    ActionButton("Edit") { edit(app) }
                    if (choice != null) ActionButton("Exclude") { m.edit(draft.reject(key)) }
                    if (rejected) ActionButton("Restore") { m.edit(draft.copy(rejected = draft.rejected - key)) }
                    ActionButton("Lock") { m.edit(draft.copy(locks = draft.locks + key, ruleEdits = draft.ruleEdits - key)) }
                } else {
                    ActionButton("Unlock") { m.edit(draft.copy(locks = draft.locks - key)) }
                }
            }
            if (question != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        key in m.selected,
                        {
                            m.selected = if (it) m.selected + key else m.selected - key
                            m.revoke()
                        },
                        Modifier.semantics { contentDescription = "Select ${app.label} for suggestions" },
                        enabled = key in m.selected || m.selected.size < 20,
                    )
                    Text("Select for suggestions")
                }
            }
        }
    }
}

@Composable
internal fun EditEntry(m: LayoutModel, plan: Plan, app: Entry, close: () -> Unit) {
    val key = app.key
    var name by remember { mutableStateOf(plan.choices[key]?.target ?: plan.after.rules[key]?.destination.orEmpty()) }
    var persist by remember { mutableStateOf(false) }
    val existing = plan.base.drawer.names(key)
    fun save(action: Action) {
        m.edit(plan.draft.correct(key, Choice(name, "Your correction", action), persist && action != Action.REMOVE))
        close()
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Edit suggestion", style = MaterialTheme.typography.headlineMedium)
            Text(safeLabel(app.label), style = MaterialTheme.typography.titleLarge)
            Text(key.substringBeforeLast('#'), style = MaterialTheme.typography.bodySmall)
            Text("Current folders · " + existing.map(::safeLabel).ifEmpty { listOf("None") }.joinToString())
            Text("This edits the preview. Apply the review separately to save it.")
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Folder") }, singleLine = true)
            Actions {
                (Organizer.purposes.keys + plan.after.groups.map { it.title }).forEach { target ->
                    TextButton(onClick = { name = target }) { Text(safeLabel(target)) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(persist, { persist = it }, Modifier.semantics { contentDescription = "Save as a personal rule" })
                Text("Save as a personal rule")
            }
            Text("Add keeps other memberships. Move removes this app from its other folders. Remove leaves the app installed.")
            ActionButton("Move only here", validName(name) && existing.isNotEmpty()) { save(Action.MOVE) }
            ActionButton("Remove from folder", name in existing) { save(Action.REMOVE) }
        }
        Actions {
            TextButton(onClick = close) { Text("Cancel") }
            Button(onClick = { save(Action.ADD) }, enabled = validName(name)) { Text("Add") }
        }
    }
}
