package app.lawnchair.layout

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserManager
import app.lawnchair.data.AppDatabase
import app.lawnchair.data.folder.FolderInfoEntity
import app.lawnchair.data.folder.FolderItemEntity
import app.lawnchair.data.folder.service.JournalRow
import app.lawnchair.flowerpot.Flowerpot
import app.lawnchair.flowerpot.parser.FlowerpotReader
import app.lawnchair.flowerpot.rules.Rules
import app.lawnchair.layout.core.Catalog
import app.lawnchair.layout.core.Drawer
import app.lawnchair.layout.core.Entry
import app.lawnchair.layout.core.Group
import app.lawnchair.layout.core.Journal
import app.lawnchair.layout.core.Member
import app.lawnchair.layout.core.Plan
import app.lawnchair.layout.core.Rows
import app.lawnchair.layout.core.Snapshot
import app.lawnchair.layout.core.safeLabel
import app.lawnchair.layout.core.writeChanges
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.AppFilter
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.patrykmichalik.opto.core.firstBlocking
import java.util.UUID
import java.util.concurrent.Callable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Never collect FolderService here. Its read path can migrate ranks and repair stale keys. */
class DrawerStore internal constructor(
    context: Context,
    database: () -> AppDatabase = { AppDatabase.INSTANCE.get(context.applicationContext) },
    private val entries: (() -> Catalog)? = null,
    private val dispatcher: CoroutineDispatcher = MODEL_EXECUTOR.asCoroutineDispatcher(),
) {
    private val app = context.applicationContext
    private val db by lazy(database)
    private val dao by lazy { db.revisionDao() }
    private val prefs by lazy { PreferenceManager.getInstance(app) }
    private val prefs2 by lazy { PreferenceManager2.getInstance(app) }
    private val filter by lazy { AppFilter(app) }

    // Use an independent, read-only projection of the shipped rules. Caddy mutates
    // categorization caches and collapses activities sharing a package.
    private val pots by lazy {
        app.assets.list(Flowerpot.ASSETS_PATH).orEmpty().sorted().associate { file ->
            val title = file.lowercase().split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
            title to FlowerpotReader(app.assets.open("${Flowerpot.ASSETS_PATH}/$file")).use { it.readRules() }
        }
    }

    private fun catalog(): Catalog {
        val users = checkNotNull(app.getSystemService(UserManager::class.java))
        val personal = Process.myUserHandle()
        val serial = checkNotNull(users.unlockedPersonalSerial()) { "Unlock your personal profile first." }
        val hidden = prefs2.hiddenApps.firstBlocking()
        val apps = checkNotNull(app.getSystemService(LauncherApps::class.java))
        val hints = mutableMapOf<String, MutableSet<String>>()
        for ((title, rules) in pots) {
            for (rule in rules) {
                val intent = when (rule) {
                    is Rules.Package -> {
                        hints.getOrPut(rule.filter) { linkedSetOf() }.add(title)
                        continue
                    }

                    is Rules.IntentAction -> Intent(rule.action)

                    is Rules.IntentCategory -> Intent(Intent.ACTION_MAIN).addCategory(rule.category)

                    else -> continue
                }
                for (match in app.packageManager.queryIntentActivities(intent, 0)) {
                    val name = match.activityInfo?.packageName ?: continue
                    hints.getOrPut(name) { linkedSetOf() }.add(title)
                }
            }
        }
        val entries = apps.getActivityList(null, personal).mapNotNull { info ->
            val component = info.componentName
            val key = ComponentKey(component, info.user).toString()
            if (info.user != personal || key in hidden || !filter.shouldShowApp(component)) return@mapNotNull null
            val meta = info.applicationInfo
            if (!meta.enabled || meta.flags and ApplicationInfo.FLAG_SUSPENDED != 0 ||
                (Build.VERSION.SDK_INT >= 35 && info.activityInfo.isArchived)
            ) {
                return@mapNotNull null
            }
            val categories = hints[component.packageName].orEmpty().toMutableSet()
            listOf("Game", "Music", "Video", "Photography", "Social", "News", "Maps", "Productivity")
                .getOrNull(meta.category)?.let { categories.add(it) }
            if (component.packageName.startsWith("com.google.")) categories.add("Google")
            Entry(key, safeLabel(info.label.toString()).ifBlank { component.shortClassName }, categories.toList())
        }.sortedBy { it.key }
        check(prefs.sp.getString("pref_drawerListOrder", "").isNullOrBlank()) { "Open the drawer to finish its earlier upgrade." }
        return Catalog(
            entries,
            prefs.sp.getBoolean(prefs.drawerList.key, true),
            prefs.sp.getBoolean(prefs.hideSingleAppFolders.key, true),
            prefs.sp.getBoolean(prefs.folderApps.key, true),
            "$serial|${hidden.sorted()}",
        )
    }

    private fun journal(): Journal {
        val encoded = dao.history() ?: return Journal()
        check(encoded.length <= 600000)
        return Json.decodeFromString<Journal>(encoded).also { check(it.undo.size + it.redo.size <= 8) }
    }

    private fun read(history: Journal): Snapshot {
        val drawer = Drawer(
            dao.groups().map { Group(it.id, it.title, it.rank, it.timestamp, it.hide) },
            dao.members().map { Member(it.id, it.folderId, it.componentKey, it.rank, it.timestamp) },
            history.rules,
        )

        // Honor AUTOINCREMENT even after deletion and process death.
        fun next(table: String): Int = db.openHelper.readableDatabase
            .query("SELECT IFNULL(MAX(seq),0)+1 FROM sqlite_sequence WHERE name='$table'").use {
                check(it.moveToFirst() && it.getLong(0) in 1..Int.MAX_VALUE.toLong() - 1000)
                it.getInt(0)
            }
        return Snapshot(entries?.invoke() ?: catalog(), drawer, history.generation, next("Folders"), next("FolderItems"))
    }

    suspend fun snapshot() = withContext(dispatcher) {
        db.runInTransaction(Callable { read(journal()) })
    }

    suspend fun apply(plan: Plan) = change(plan.base) { state, journal ->
        plan.after to journal.commit(plan, state, UUID.randomUUID().toString())
    }

    suspend fun history(base: Snapshot, undo: Boolean) = change(base) { state, journal -> journal.step(state, undo) }

    private suspend fun change(
        base: Snapshot,
        transition: (Snapshot, Journal) -> Pair<Drawer, Journal>,
    ) = withContext(dispatcher) {
        val expected = db.runInTransaction(
            Callable {
                val history = journal()
                val current = read(history)
                check(current == base) { "The drawer changed. Refresh and review again." }
                val (target, next) = transition(current, history)
                val encoded = Json.encodeToString(next)
                check(encoded.length <= 600000) { "History is full. Choose a smaller group." }
                ensureActive()
                rows.writeChanges(current.drawer, target)
                dao.save(JournalRow(payload = encoded))
                val saved = journal()
                check(saved == next)
                val state = read(saved)
                check(state.catalog == current.catalog && state.drawer == target) { "Readback mismatch. Rolled back." }
                ensureActive()
                state
            },
        )
        check(db.runInTransaction(Callable { read(journal()) }) == expected) {
            "The drawer changed after commit. Inspect the latest state before continuing."
        }
        expected
    }

    private val rows = object : Rows {
        override fun deleteMember(id: Int) = check(dao.removeMember(id) == 1)
        override fun deleteEmpty(id: Int) = check(dao.removeEmpty(id) == 1)

        override fun put(group: Group, existing: Boolean) {
            val row = FolderInfoEntity(group.id, group.title, group.hidden, group.rank, group.stamp)
            if (existing) check(dao.change(row) == 1) else dao.add(row)
        }

        override fun insert(member: Member) {
            dao.add(FolderItemEntity(member.id, member.parent, member.rank, member.key, member.stamp))
        }
    }
}
