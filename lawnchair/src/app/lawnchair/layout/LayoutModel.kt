package app.lawnchair.layout

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.lawnchair.layout.core.Draft
import app.lawnchair.layout.core.Exchange
import app.lawnchair.layout.core.MAX_BYTES
import app.lawnchair.layout.core.Organizer
import app.lawnchair.layout.core.Plan
import app.lawnchair.layout.core.Recipe
import app.lawnchair.layout.core.Snapshot
import app.lawnchair.layout.home.HomeEditor
import app.lawnchair.layout.home.HomePlan
import app.lawnchair.layout.home.HomeStyle
import app.lawnchair.layout.home.Reference
import app.lawnchair.preferences.PreferenceManager
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Surface { Drawer, Home, Style }

class LayoutModel internal constructor(
    private val app: Application,
    private val store: DrawerStore,
    private val enabled: () -> Boolean,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, DrawerStore(app), { PreferenceManager.getInstance(app).layoutEditor.get() })

    private val home = HomeEditor(app)
    private val appearance = Appearance(app)
    private var pending: Job? = null
    var busy by mutableStateOf(false)
    var writing by mutableStateOf(false)
    var status by mutableStateOf("Reading personal apps…")
    var page by mutableStateOf(Surface.Drawer)
    var plan by mutableStateOf<Plan?>(null)
    var placement by mutableStateOf<HomePlan?>(null)
    var reference by mutableStateOf<Reference?>(null)
    var look by mutableStateOf<Look?>(null)
    var style by mutableStateOf<Recipe?>(null)
    var request by mutableStateOf("")
    var turns by mutableStateOf(listOf<String>())
    var selected by mutableStateOf(setOf<String>())
    var ticket by mutableStateOf<Exchange?>(null)
    var fileText by mutableStateOf<String?>(null)
    var pickingStyle by mutableStateOf(false)
    var filter by mutableStateOf("")
    var allApps by mutableStateOf(false)
    var showFolders by mutableStateOf(false)
    private var expires = 0L
    private var homeLocks = emptySet<Long>()
    private var homeLabels = emptySet<String>()

    init {
        refresh()
    }

    private fun task(write: Boolean = false, message: String = "Reading layout…", block: suspend () -> Unit) {
        if (busy) return
        busy = true
        writing = write
        status = message
        pending = viewModelScope.launch {
            try {
                check(enabled()) { "Editor is off in settings." }
                block()
            } catch (_: TimeoutCancellationException) {
                status = "Model timed out. Offline review is unchanged."
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                status = when (error) {
                    is IllegalArgumentException, is IllegalStateException -> error.message?.take(160) ?: "Refresh and review again."
                    else -> "Couldn’t verify the result. Refresh and inspect it before trying again."
                }
            } finally {
                busy = false
                writing = false
            }
        }
    }

    fun cancelPending() {
        if (writing) return
        pending?.cancel()
        revoke()
        status = "Canceled"
    }

    fun revoke() {
        ticket?.revoke()
        ticket = null
        fileText = null
    }

    private fun reset(base: Snapshot) {
        clearDrawer()
        plan = Organizer.plan(base, Draft(), System.currentTimeMillis())
        expires = SystemClock.elapsedRealtime() + 600000
    }

    private fun clearDrawer() {
        revoke()
        plan = null
        turns = emptyList()
        request = ""
        selected = emptySet()
        filter = ""
        allApps = false
        showFolders = false
        expires = 0L
    }

    fun refresh() {
        if (busy) return
        // A failed read (including a locked profile) must never leave an older
        // proposal, token or list of labels visible and actionable.
        clearDrawer()
        placement = null
        look = null
        style = null
        homeLocks = emptySet()
        homeLabels = emptySet()
        task {
            when (page) {
                Surface.Drawer, Surface.Home -> reset(store.snapshot())
                Surface.Style -> look = appearance.current()
            }
            status = ""
        }
    }

    private suspend fun checkDisclosure(current: Plan) {
        try {
            check(SystemClock.elapsedRealtime() < expires && current.base == store.snapshot()) {
                "The app list or review changed. Refresh before sharing."
            }
        } catch (failure: Exception) {
            clearDrawer()
            throw failure
        }
    }

    fun edit(draft: Draft) {
        if (busy) return
        revoke()
        val base = plan?.base ?: return
        val updated = Organizer.plan(base, draft, System.currentTimeMillis())
        plan = updated
        selected = selected.intersect(updated.questions.keys)
        status = ""
    }

    fun describe() {
        val prompt = request.trim()
        if (prompt.isEmpty() || busy) return
        if (page != Surface.Style && plan == null) {
            status = "No personal app list. Unlock your profile and refresh."
            return
        }
        try {
            if (prompt.lowercase() in listOf("cancel", "stop", "discard", "never mind")) {
                plan?.let { reset(it.base) }
                placement = null
                homeLocks = emptySet()
                homeLabels = emptySet()
                style = null
                status = "Draft discarded"
                return
            }
            when (page) {
                Surface.Drawer -> {
                    val current = checkNotNull(plan)
                    edit(Organizer.refine(current.draft, prompt, current.base.catalog.apps))
                    if (prompt.contains("why", true) || prompt.contains("explain", true)) status = "Each proposed entry shows its source below."
                }

                Surface.Home -> {
                    val lower = prompt.lowercase()
                    require(listOf("lower", "reach", "compact", "spacious", "reference").any { it in lower }) {
                        "Try “move lower”, “compact” or “fit reference”."
                    }
                    val type = when {
                        "reference" in lower -> HomeStyle.REFERENCE
                        "lower" in lower || "reach" in lower -> HomeStyle.LOWER
                        else -> HomeStyle.COMPACT
                    }
                    val catalog = checkNotNull(plan).base.catalog
                    val constraints = Organizer.refine(plan!!.draft, "sort, $prompt", catalog.apps)
                    val names = constraints.locks.mapNotNull { catalog.byKey[it]?.label }.toSet()
                    preview(type, labels = names)
                }

                Surface.Style -> {
                    val lower = prompt.lowercase()
                    val previous = style ?: Recipe("d63847", false, 100)
                    require(listOf("red", "blue", "dark", "oled", "larger", "bigger", "smaller", "reference").any { it in lower }) {
                        "Try red, blue, OLED dark, larger labels or reference."
                    }
                    style = previous.copy(
                        accent = when {
                            "reference" in lower -> referenceColor()
                            "blue" in lower -> "3367d6"
                            "red" in lower -> "d63847"
                            else -> previous.accent
                        },
                        black = previous.black || "dark" in lower || "oled" in lower,
                        labelPercent = when {
                            "larger" in lower || "bigger" in lower -> 115
                            "smaller" in lower -> 90
                            else -> previous.labelPercent
                        },
                    )
                }
            }
            turns = (turns + prompt).takeLast(6)
            request = ""
        } catch (e: IllegalArgumentException) {
            status = e.message.orEmpty()
        }
    }

    fun referenceColor() = "%06x".format(requireNotNull(reference) { "Select a reference on Home first." }.accent and 0xffffff)

    fun manual() = task(true, "Switching drawer mode…") {
        val prefs = PreferenceManager.getInstance(app)
        check(!prefs.drawerList.get())
        prefs.drawerList.set(true)
        reset(store.snapshot())
        status = "Manual folders enabled. No membership changed."
    }

    fun preview(
        type: HomeStyle,
        locked: Set<Long> = homeLocks,
        labels: Set<String> = homeLabels,
    ) = task {
        placement = null
        homeLocks = locked
        homeLabels = homeLabels + labels
        placement = home.preview(type, homeLocks, reference, homeLabels)
        expires = SystemClock.elapsedRealtime() + 600000
        status = ""
    }

    fun image(uri: Uri) = task {
        val result = home.analyze(uri)
        reference = result
        placement = null
        status = "Check the grid estimate before fitting."
    }

    fun commit(back: Boolean? = null) = task(true, "Checking saved state…") {
        if (back == null && page != Surface.Style) {
            check(SystemClock.elapsedRealtime() < expires) { "Review expired. Refresh to continue." }
        }
        when (page) {
            Surface.Drawer -> {
                val approved = checkNotNull(plan)
                val result = if (back == null) store.apply(approved) else store.history(approved.base, back)
                reset(result)
            }

            Surface.Home -> {
                when (back) {
                    null -> home.apply(checkNotNull(placement))
                    true -> home.undo()
                    false -> home.redo()
                }
                placement = null
            }

            Surface.Style -> {
                appearance.change(checkNotNull(look), if (back == null) checkNotNull(style) else null, back == true)
                look = appearance.current()
                style = null
            }
        }
        status = when (back) {
            null -> "Saved and verified"
            true -> "Undone and verified"
            false -> "Restored and verified"
        }
    }

    fun nano() = task(message = "Checking Gemini Nano on this device…") {
        val current = checkNotNull(plan)
        checkDisclosure(current)
        val exchange = Exchange.open(current, selected, SystemClock.elapsedRealtime())
        try {
            val revised = Nano.suggest(app, exchange, current) {
                withContext(Dispatchers.Main.immediate) { checkDisclosure(current) }
            }
            if (current == plan) {
                plan = Organizer.plan(current.base, revised, System.currentTimeMillis())
                selected = emptySet()
                revoke()
                status = "Gemini Nano returned a proposal. Check the entries below."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = if (plan == null) "App list changed. Refresh to continue." else "Nano unavailable or response rejected. Offline review is unchanged."
        } catch (_: LinkageError) {
            status = "Nano is unsupported here. Continue offline."
        }
    }

    fun prepareExport() {
        revoke()
        if (page == Surface.Style) {
            fileText = style?.encode()
        } else {
            ticket = Exchange.open(checkNotNull(plan), selected, SystemClock.elapsedRealtime())
            fileText = ticket?.export()
        }
    }

    fun write(uri: Uri) = task {
        val data = checkNotNull(fileText)
        if (ticket != null) checkDisclosure(checkNotNull(plan))
        withContext(Dispatchers.IO) {
            require(uri.scheme == "content")
            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(data.toByteArray()) }
        }
        fileText = null
        status = "Export saved"
    }

    fun read(uri: Uri) = task {
        val data = withContext(Dispatchers.IO) {
            require(uri.scheme == "content")
            val output = ByteArrayOutputStream()
            checkNotNull(app.contentResolver.openInputStream(uri)).use { stream ->
                val bytes = ByteArray(2048)
                while (true) {
                    val count = stream.read(bytes)
                    if (count < 0) break
                    require(count > 0 && output.size() + count <= MAX_BYTES) { "oversize" }
                    output.write(bytes, 0, count)
                }
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
        if (pickingStyle) {
            style = Recipe.decode(data)
        } else {
            val current = checkNotNull(plan)
            val draft = checkNotNull(ticket).accept(data, true, current, SystemClock.elapsedRealtime(), "Imported proposal")
            plan = Organizer.plan(current.base, draft, System.currentTimeMillis())
            selected = emptySet()
            revoke()
        }
        status = "Imported for review"
    }
}
