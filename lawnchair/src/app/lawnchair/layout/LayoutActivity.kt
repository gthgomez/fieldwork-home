package app.lawnchair.layout

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import app.lawnchair.layout.core.Entry
import app.lawnchair.layout.core.Recipe
import app.lawnchair.layout.core.safeLabel
import app.lawnchair.layout.home.HomeStyle
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.ui.theme.LawnchairTheme

class LayoutActivity : ComponentActivity() {
    private val model by viewModels<LayoutModel>()
    private var recovery: EditorRecovery? = null

    override fun onDestroy() {
        recovery?.detach()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!PreferenceManager.getInstance(this).layoutEditor.get()) {
            finish()
            return
        }
        val prefs = PreferenceManager.getInstance(this)
        recovery = EditorRecovery(prefs.sp, prefs.layoutEditor.key).also { it.install() }
        setContent {
            LawnchairTheme {
                Editor(model, ::finish) {
                    startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                }
            }
        }
    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun Actions(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
internal fun ActionButton(title: String, enabled: Boolean = true, run: () -> Unit) {
    FilledTonalButton(onClick = run, enabled = enabled) { Text(title) }
}

@Composable
internal fun Editor(m: LayoutModel, close: () -> Unit, settings: () -> Unit) {
    val picture = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(m::image) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(m::read) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it == null) m.revoke() else m.write(it)
    }
    val importFile = {
        m.pickingStyle = m.page == Surface.Style
        open.launch(arrayOf("application/json", "text/plain"))
    }
    var consent by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Entry?>(null) }
    val plan = m.plan
    val placement = m.placement
    val ready = when (m.page) {
        Surface.Drawer -> plan?.ready == true
        Surface.Home -> placement != null && placement.moves.isNotEmpty() && placement.conflicts.isEmpty()
        Surface.Style -> m.style?.let { m.look?.styled(it) != m.look } == true && m.look != null
    }
    val reviewList = rememberLazyListState()
    BackHandler(enabled = m.busy) { if (!m.writing) m.cancelPending() }
    androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(horizontal = 16.dp)) {
            val editingEntry = editing
            if (plan != null && editingEntry != null) {
                BackHandler { editing = null }
                EditEntry(m, plan, editingEntry) { editing = null }
                return@Column
            }
            Actions {
                Surface.entries.forEach { tab ->
                    if (tab == m.page) {
                        Button(onClick = {}) { Text(tab.name) }
                    } else {
                        TextButton(
                            onClick = {
                                m.page = tab
                                m.refresh()
                            },
                            enabled = !m.busy,
                        ) { Text(tab.name) }
                    }
                }
            }
            if (m.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (m.status.isNotEmpty()) {
                Text(
                    m.status,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 6.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                )
            }
            LazyColumn(
                Modifier.weight(1f),
                state = reviewList,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                userScrollEnabled = !m.writing,
            ) {
                item {
                    Text("Layout editor", style = MaterialTheme.typography.headlineMedium)
                    Text("Only ${m.page.name} changes in this review. Switching tabs starts a new review. Dock, widgets and shortcuts stay put.")
                    if (m.turns.isNotEmpty()) Text(m.turns.joinToString("\n"), color = MaterialTheme.colorScheme.primary)
                }
                item {
                    val example = when (m.page) {
                        Surface.Drawer -> "Separate school and work, keep the dock, and leave Teams where it is"
                        Surface.Home -> "Move lower and leave Teams where it is"
                        Surface.Style -> "OLED dark with red accents and larger labels"
                    }
                    OutlinedTextField(
                        m.request,
                        { m.request = it.take(500) },
                        label = { Text(if (m.turns.isEmpty()) "Describe a layout" else "Refine your request") },
                        placeholder = { Text(example) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !m.busy,
                        maxLines = 4,
                    )
                    Actions {
                        Button(onClick = m::describe, enabled = !m.busy && m.request.isNotBlank()) { Text("Preview") }
                        TextButton(onClick = { m.request = example }, enabled = !m.busy) { Text("Use example") }
                    }
                }
                if (!m.busy) {
                    when (m.page) {
                        Surface.Drawer -> if (plan != null) drawer(m, plan, { editing = it }, { consent = true }, importFile)
                        Surface.Home -> home(m) { picture.launch("image/*") }
                        Surface.Style -> appearance(m, importFile)
                    }
                    item {
                        Actions {
                            ActionButton("Undo") { confirmation = "Undo" }
                            ActionButton("Redo") { confirmation = "Redo" }
                            TextButton(onClick = { m.refresh() }) { Text("Refresh") }
                            TextButton(onClick = settings) { Text("System Home settings") }
                        }
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = {
                    m.cancelPending()
                    close()
                }, enabled = !m.writing) { Text("Cancel") }
                if (m.page == Surface.Drawer && m.filter.isNotBlank()) {
                    Button(onClick = { m.filter = "" }, enabled = !m.busy) { Text("Clear filter to review") }
                } else {
                    Button(onClick = { confirmation = "Apply" }, enabled = ready && !m.busy && m.request.isBlank()) {
                        Text("Apply ${m.page.name}")
                    }
                }
            }
        }
    }
    confirmation?.let { action ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text("$action ${m.page.name} changes?") },
            text = {
                Text(
                    if (action == "Apply") {
                        val summary = when (m.page) {
                            Surface.Drawer -> {
                                val approved = checkNotNull(plan)
                                val previous = approved.base.drawer
                                val count = approved.after.groups.count { folder ->
                                    previous.byId[folder.id] != folder || previous.contents[folder.id] != approved.after.contents[folder.id]
                                }
                                fun units(n: Int, label: String) = "$n $label" + if (n == 1) "" else "s"
                                val stats = listOf(
                                    units(approved.choices.size, "app change"),
                                    units(count, "folder"),
                                    units(approved.draft.ruleEdits.size, "rule edit"),
                                )
                                stats.joinToString(" · ") + ". Home stays unchanged."
                            }

                            Surface.Home -> "${placement?.moves?.size} icon moves. Dock, widgets and shortcuts stay put."

                            Surface.Style -> "Update the reviewed colors and label scale. Icons stay put."
                        }
                        "$summary You can undo this here after restarting."
                    } else {
                        "$action the last saved edit on this tab. A conflict will stop the edit."
                    },
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmation = null
                    m.commit(if (action == "Apply") null else action == "Undo")
                }) { Text(action) }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Go back") } },
        )
    }
    if (consent) {
        AlertDialog(
            onDismissRequest = { consent = false },
            title = { Text("Use Gemini Nano once?") },
            text = { Text("Give the on-device model the labels and category hints for ${m.selected.size} selected apps. No screenshot, package list or chat history. ML Kit may collect SDK diagnostics. Results still need review.") },
            confirmButton = {
                Button(onClick = {
                    consent = false
                    m.nano()
                }) { Text("Use once") }
            },
            dismissButton = { TextButton(onClick = { consent = false }) { Text("Stay offline") } },
        )
    }
    if (!m.busy) {
        m.fileText?.let { text ->
            AlertDialog(
                onDismissRequest = m::revoke,
                title = { Text("Review file contents") },
                text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = {
                    Button(onClick = { save.launch(if (m.page == Surface.Style) "style.json" else "drawer.json") }) { Text("Choose destination") }
                },
                dismissButton = { TextButton(onClick = m::revoke) { Text("Cancel") } },
            )
        }
    }
}

private fun LazyListScope.home(m: LayoutModel, image: () -> Unit) {
    item {
        Panel {
            Text("Same pages, fixed grid", style = MaterialTheme.typography.titleMedium)
            Text("Compact fills upper gaps. Lower favors reach. Only eligible app icons can move.")
            Actions {
                ActionButton("Compact") { m.preview(HomeStyle.COMPACT) }
                ActionButton("Lower") { m.preview(HomeStyle.LOWER) }
            }
            ActionButton("Choose screenshot") { image() }
            m.reference?.let { reference ->
                Text(reference.summary)
                Text("Only spacing and color are estimated. Identities are not inferred.")
                Actions {
                    ActionButton("− column", reference.columns > 1) {
                        m.reference = reference.copy(columns = reference.columns - 1)
                        m.placement = null
                    }
                    ActionButton("+ column", reference.columns < 32) {
                        m.reference = reference.copy(columns = reference.columns + 1)
                        m.placement = null
                    }
                    ActionButton("− row", reference.rows > 1) {
                        m.reference = reference.copy(rows = reference.rows - 1)
                        m.placement = null
                    }
                    ActionButton("+ row", reference.rows < 32) {
                        m.reference = reference.copy(rows = reference.rows + 1)
                        m.placement = null
                    }
                }
                ActionButton("Fit reference") { m.preview(HomeStyle.REFERENCE) }
            }
        }
    }
    m.placement?.let { plan ->
        item {
            Text("${plan.moves.size} moves · ${plan.columns} × ${plan.rows} · cells start at 1")
            Text(plan.summary)
            plan.conflicts.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            if (plan.locked.isNotEmpty()) ActionButton("Clear individual locks") { m.preview(plan.style, emptySet()) }
        }
        items(plan.moves, key = { it.id }) { move ->
            Panel {
                Text("${safeLabel(move.label)} · #${move.id}", style = MaterialTheme.typography.titleMedium)
                Text("Page ID ${move.screen}   (${move.fromX + 1}, ${move.fromY + 1}) → (${move.toX + 1}, ${move.toY + 1})")
                ActionButton("Keep here") { m.preview(plan.style, plan.locked + move.id) }
            }
        }
    }
}

private fun LazyListScope.appearance(m: LayoutModel, import: () -> Unit) {
    item {
        Panel {
            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            Text("Black changes the drawer background. Wallpaper, opacity, system theme and icon pack stay as they are.")
            ActionButton("Black drawer · red accent") { m.style = Recipe("d63847", true, 100) }
            ActionButton("Spacious · blue, larger labels") { m.style = Recipe("3367d6", false, 115) }
            if (m.reference != null) ActionButton("Use reference color") { m.style = (m.style ?: Recipe("3367d6", false, 100)).copy(accent = m.referenceColor()) }
            m.look?.let { current ->
                Text("Before", style = MaterialTheme.typography.titleMedium)
                Text(current.describe())
                m.style?.let { recipe ->
                    Text("After", style = MaterialTheme.typography.titleMedium)
                    Text(current.styled(recipe).describe())
                    ColorSample(recipe)
                    ActionButton("Export recipe") { m.prepareExport() }
                }
            }
            ActionButton("Import recipe") { import() }
        }
    }
}

@Composable
internal fun ColorSample(recipe: Recipe) {
    val accent = android.graphics.Color.parseColor("#${recipe.accent}")
    val background = if (recipe.black) Color.Black else MaterialTheme.colorScheme.surface.copy(alpha = 1f)
    val contrast = ColorUtils.calculateContrast(accent, background.toArgb())
    // An untrusted reference may choose a color indistinguishable from the preview surface.
    // Use readable text even when the chosen accent itself isn't legible as text.
    val label = if (ColorUtils.calculateContrast(android.graphics.Color.WHITE, accent) >= 4.5) Color.White else Color.Black
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.Surface(color = background, modifier = Modifier.fillMaxWidth()) {
            androidx.compose.material3.Surface(color = Color(accent), modifier = Modifier.padding(12.dp)) {
                Text(
                    "Sample · #${recipe.accent}",
                    color = label,
                    fontSize = (16f * recipe.labelPercent / 100f).sp,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        val base = if (recipe.black) "black" else "the editor surface"
        Text("Accent contrast against $base · %.2f∶1".format(contrast))
        if (contrast < 4.5) Text("Low contrast for normal text. Check labels and controls on the real background.")
        Text("Wallpaper and drawer opacity can change the result on Home.")
    }
}
