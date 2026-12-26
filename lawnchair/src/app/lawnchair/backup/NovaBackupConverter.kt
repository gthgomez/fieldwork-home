package app.lawnchair.backup

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Process
import android.os.UserManager
import android.util.Xml
import app.lawnchair.layout.unlockedPersonalSerial
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.shortcuts.ShortcutKey
import com.android.launcher3.shortcuts.ShortcutRequest
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

/**
 * Nova is an append-only import. System restore replaces whole files and remaps widget IDs,
 * which is unsafe for an untrusted third-party layout on a running launcher.
 */
internal class NovaBackupConverter(
    private val context: Context,
    private val uri: Uri,
) {
    class HomeUnavailable : IllegalStateException()

    data class NovaBackupInfo(
        val columns: Int?,
        val rows: Int?,
        val hotseatCount: Int?,
        val plan: NovaImportPlan,
        val locked: Boolean,
        val modelGeneration: Int,
    )

    private val modelDispatcher = MODEL_EXECUTOR.asCoroutineDispatcher()
    private val gridPattern = Regex("(\\d{1,2})x(\\d{1,2})")
    private val smartPattern = Regex("FOLDER%3A(-\\d{3,9})(?:;|$)")

    suspend fun parseInfo(): NovaBackupInfo = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "nova_${UUID.randomUUID()}")
        check(dir.mkdir())
        try {
            check(uri.scheme == "content")
            checkNotNull(context.contentResolver.openInputStream(uri)).use { NovaArchive.extract(it, dir) }
            val (columns, rows, dock) = parseConfig(File(dir, "nova.xml"))
            val (grid, generation) = withContext(modelDispatcher) {
                currentGrid() to LauncherAppState.getInstance(context).model.lastLoadId
            }
            val catalog = catalog()
            val items = readItems(File(dir, "nova.db"), grid, catalog)
            val plan = planNovaImport(items, grid)
            val locked = PreferenceManager2.getInstance(context).lockHomeScreen.get().first()
            NovaBackupInfo(columns, rows, dock, plan, locked, generation)
        } finally {
            dir.deleteRecursively()
        }
    }

    suspend fun convertAndRestore(info: NovaBackupInfo) = withContext(modelDispatcher) {
        val plan = info.plan
        check(!info.locked && plan.placements.isNotEmpty())
        val model = LauncherAppState.getInstance(context).model
        check(model.isModelLoaded() && model.lastLoadId == info.modelGeneration)
        val controller = model.modelDbController

        // Reserve fresh IDs through the owning controller. A rollback can leave gaps but cannot
        // reuse an existing placement ID, even if Nova and Lawnchair used the same source IDs.
        val ids = plan.placements.associate { it.source to controller.generateNewItemId() }
        val expected = plan.placements.associate { it.source to it.values(ids, plan.grid.profile) }
        val verified = SQLiteDatabase.create(null).use { staged ->
            Favorites.addTableToDb(staged, plan.grid.profile, false)
            expected.values.forEach { staged.insertOrThrow(Favorites.TABLE_NAME, null, it) }
            RestoreDbTask.performRestore(context, controller, staged) && staged.matches(expected.values)
        }
        val prefs = PreferenceManager2.getInstance(context)
        val catalog = withContext(Dispatchers.IO) { catalog() }
        val validTargets = (catalog.apps.values + catalog.shortcuts.values).toSet()
        check(plan.placements.all { it.kind == NovaKind.FOLDER || it.target in validTargets })
        check(!prefs.lockHomeScreen.get().first())

        // Never suspend inside the SQLite transaction. Reject changes to either visibility or
        // layout policy observed while waiting for the model thread or writing the rows.
        fun policyUnchanged() = model.isModelLoaded() && model.lastLoadId == info.modelGeneration &&
            !prefs.lockHomeScreen.firstCached(prefs) && prefs.hiddenApps.firstCached(prefs) == catalog.hidden

        ensureActive()
        controller.newTransaction().use { transaction ->
            commitNovaImport(
                plan,
                verifyStaging = { verified },
                currentGrid = {
                    check(policyUnchanged())
                    currentGrid()
                },
                insert = { placement ->
                    ensureActive()
                    transaction.db.insertOrThrow(Favorites.TABLE_NAME, null, expected.getValue(placement.source))
                },
                readBack = { transaction.db.matches(expected.values) && policyUnchanged() },
            )
            ensureActive()
            transaction.commit()
        }
        // A canceled or detached UI may never observe the success event.
        MAIN_EXECUTOR.post { model.forceReload() }
    }

    private fun currentGrid(): NovaGrid {
        val state = LauncherAppState.getInstance(context)
        if (!state.model.isModelLoaded() || RestoreDbTask.isPending(context)) throw HomeUnavailable()
        val controller = state.model.modelDbController
        val idp = state.invariantDeviceProfile
        val user = Process.myUserHandle()
        val users = checkNotNull(context.getSystemService(UserManager::class.java))
        val serial = users.unlockedPersonalSerial() ?: throw HomeUnavailable()
        if (!UserCache.INSTANCE.get(context).getUserInfo(user).isMain ||
            serial != controller.getSerialNumberForUser(user) || File(controller.db.path).name != idp.dbFile
        ) {
            throw HomeUnavailable()
        }
        return NovaGrid(idp.numColumns, idp.numRows, serial, controller.newScreenId, idp.dbFile)
    }

    private fun NovaPlacement.values(ids: Map<Int, Int>, profile: Long) = ContentValues().apply {
        put("_id", ids.getValue(source))
        put(Favorites.TITLE, target.title)
        put(Favorites.INTENT, target.intent)
        put(Favorites.CONTAINER, folder?.let { ids.getValue(it) } ?: Favorites.CONTAINER_DESKTOP)
        put(Favorites.SCREEN, page)
        put(Favorites.CELLX, x)
        put(Favorites.CELLY, y)
        put(Favorites.SPANX, 1)
        put(Favorites.SPANY, 1)
        put(
            Favorites.ITEM_TYPE,
            when (kind) {
                NovaKind.APP -> Favorites.ITEM_TYPE_APPLICATION
                NovaKind.FOLDER -> Favorites.ITEM_TYPE_FOLDER
                NovaKind.SHORTCUT -> Favorites.ITEM_TYPE_DEEP_SHORTCUT
                else -> error("Unsupported target")
            },
        )
        put(Favorites.PROFILE_ID, profile)
        put(Favorites.RANK, rank)
        put(Favorites.MODIFIED, System.currentTimeMillis())
    }

    private fun SQLiteDatabase.matches(expected: Collection<ContentValues>): Boolean {
        val ids = expected.map { it.getAsInteger("_id") }
        val columns = expected.first().keySet().toTypedArray()
        return query(
            Favorites.TABLE_NAME,
            columns,
            "_id BETWEEN ? AND ?",
            arrayOf(ids.first().toString(), ids.last().toString()),
            null,
            null,
            "_id",
        ).use { rows ->
            rows.count == expected.size && expected.all { values ->
                rows.moveToNext() && columns.indices.all { i -> rows.getString(i) == values.getAsString(columns[i]) }
            }
        }
    }

    private data class Catalog(
        val apps: Map<ComponentName, NovaTarget>,
        val shortcuts: Map<Pair<String, String>, NovaTarget>,
        val widgets: Set<ComponentName>,
        val hidden: Set<String>,
    )

    private suspend fun catalog(): Catalog {
        val user = Process.myUserHandle()
        val hidden = PreferenceManager2.getInstance(context).hiddenApps.get().first()
        val launcher = checkNotNull(context.getSystemService(LauncherApps::class.java))
        val apps = launcher.getActivityList(null, user)
            .filter { it.user == user && ComponentKey(it.componentName, user).toString() !in hidden }
            .associate { it.componentName to NovaTarget(clean(it.label), AppInfo.makeLaunchIntent(it).toUri(0)) }
        val shortcuts = ShortcutRequest(context, user).query(ShortcutRequest.PINNED)
            .filter { it.userHandle == user && it.isEnabled && it.activity in apps }
            .associate { (it.`package` to it.id) to NovaTarget(clean(it.shortLabel), ShortcutKey.makeIntent(it).toUri(0)) }
        val widgets = AppWidgetManager.getInstance(context).getInstalledProvidersForProfile(user).map { it.provider }.toSet()
        return Catalog(apps, shortcuts, widgets, hidden)
    }

    private fun clean(value: CharSequence?): String = value?.take(80)
        ?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
        ?.toString()?.trim().orEmpty()

    // Read metadata only. Never import an icon pack or change grid settings implicitly.
    private fun parseConfig(file: File): Triple<Int?, Int?, Int?> = file.inputStream().use { input ->
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(input, null)
        var columns: Int? = null
        var rows: Int? = null
        var dock: Int? = null
        var elements = 0
        while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
            require(parser.eventType != XmlPullParser.DOCDECL && parser.depth <= 12)
            if (parser.eventType != XmlPullParser.START_TAG) continue
            require(++elements <= 8192)
            val name = parser.getAttributeValue(null, "name")
            if (parser.name == "string" && name == "desktop_grid") {
                val match = gridPattern.find(parser.nextText()) ?: continue
                rows = match.groupValues[1].toInt()
                columns = match.groupValues[2].toInt()
            } else if (parser.name == "int" && name == "dock_grid_cols") {
                dock = parser.getAttributeValue(null, "value")?.toIntOrNull()
            }
        }
        require(elements > 0)
        Triple(columns, rows, dock)
    }

    private fun readItems(file: File, grid: NovaGrid, catalog: Catalog): List<NovaItem> = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { source ->
        source.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='favorites'", null).use {
            require(it.moveToFirst() && it.getString(0).startsWith("CREATE TABLE ", ignoreCase = true))
        }
        // A missing or non-integer profile is never inferred to mean this user.
        val names = source.rawQuery("SELECT * FROM favorites LIMIT 0", null).use { it.columnNames.toSet() }
        source.rawQuery(novaQuery(names), null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    require(size < NOVA_MAX_ITEMS)
                    add(cursor.readItem(grid, catalog))
                }
            }
        }
    }

    private fun Cursor.readItem(grid: NovaGrid, catalog: Catalog): NovaItem {
        val id = requireNotNull(intAt(0))
        val kind = when (intAt(1)) {
            Favorites.ITEM_TYPE_APPLICATION -> NovaKind.APP
            Favorites.ITEM_TYPE_FOLDER -> NovaKind.FOLDER
            Favorites.ITEM_TYPE_DEEP_SHORTCUT -> NovaKind.SHORTCUT
            Favorites.ITEM_TYPE_APPWIDGET, Favorites.ITEM_TYPE_CUSTOM_APPWIDGET -> NovaKind.WIDGET
            else -> NovaKind.OTHER
        }
        val profile = if (getType(8) == Cursor.FIELD_TYPE_INTEGER) getLong(8) else null
        val allowed = profile == grid.profile
        val raw = if (allowed) getString(10)?.takeIf { it.length <= 8192 } else null
        val intent = raw?.let { runCatching { Intent.parseUri(it, 0) }.getOrNull() }
        val component = intent?.component
        val target = when (kind) {
            NovaKind.APP -> component?.let { catalog.apps[it] }

            NovaKind.FOLDER -> if (allowed) NovaTarget(clean(getString(9)), null) else null

            NovaKind.SHORTCUT -> {
                val pkg = intent?.`package` ?: component?.packageName
                val key = intent?.getStringExtra(ShortcutKey.EXTRA_SHORTCUT_ID)
                if (pkg != null && key != null) catalog.shortcuts[pkg to key] else null
            }

            else -> null
        }
        val provider = if (allowed) getString(11)?.let(ComponentName::unflattenFromString) else null
        return NovaItem(
            id,
            profile,
            kind,
            intAt(2) ?: Int.MIN_VALUE,
            intAt(3) ?: -1,
            numberAt(4),
            numberAt(5),
            numberAt(6),
            numberAt(7),
            target,
            smartContainer = raw?.let { smartPattern.find(it)?.groupValues?.get(1)?.toIntOrNull() },
            installedWidget = provider != null && provider in catalog.widgets,
        )
    }

    private fun Cursor.intAt(index: Int): Int? = if (getType(index) == Cursor.FIELD_TYPE_INTEGER) {
        getLong(index).takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
    } else {
        null
    }

    private fun Cursor.numberAt(index: Int): Double = when (getType(index)) {
        Cursor.FIELD_TYPE_FLOAT, Cursor.FIELD_TYPE_INTEGER -> getDouble(index)
        else -> Double.NaN
    }
}
