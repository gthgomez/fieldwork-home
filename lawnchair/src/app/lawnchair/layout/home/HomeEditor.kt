package app.lawnchair.layout.home

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserManager
import app.lawnchair.layout.unlockedPersonalSerial
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.AppFilter
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.GridOccupancy
import com.patrykmichalik.opto.core.firstBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A separate commit scope. Never writes drawer, widget host, preference, or external app state. */
class HomeEditor(context: Context) {
    private val app = context.applicationContext

    suspend fun preview(
        style: HomeStyle,
        locked: Set<Long> = emptySet(),
        reference: Reference? = null,
        lockedLabels: Set<String> = emptySet(),
    ): HomePlan = withContext(MODEL_EXECUTOR.asCoroutineDispatcher()) {
        val state = loaded()
        val store = LauncherHomeStore(state, state.model.modelDbController.db)
        val base = store.snapshot()
        check(modelMatches(state, base)) { "Home is still changing. Refresh the preview." }
        base.plan(style, locked, reference, lockedLabels)
    }

    suspend fun apply(plan: HomePlan) = commit(plan, false)

    suspend fun undo() = commit(null, false)

    suspend fun redo() = commit(null, true)

    suspend fun analyze(uri: Uri): Reference = try {
        decodeReference(app.contentResolver, uri)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        error("Use a clear PNG, JPEG or WebP screenshot up to 8 MiB and 32 MP. Check access and try again.")
    }

    private fun loaded(): LauncherAppState {
        val state = LauncherAppState.getInstance(app)
        check(state.model.isModelLoaded() && state.model.hasCallbacks() && !state.isSafeModeEnabled) { "Open Home and wait for it to load first." }
        return state
    }

    // Enqueued model work runs inline on MODEL_EXECUTOR in this Launcher3 revision.
    // A skipped callback, or an in-memory drag still waiting to reach SQLite, fails closed.
    private fun modelMatches(state: LauncherAppState, snapshot: WorkspaceSnapshot): Boolean {
        check(Thread.currentThread() == MODEL_EXECUTOR.thread)
        var verified = false
        state.model.enqueueModelUpdateTask { _, data, _ ->
            val expected = snapshot.items.associateBy { it.id }
            val actual = data.itemsIdMap.filter { it.container == Favorites.CONTAINER_DESKTOP }
            verified = actual.size == expected.size && actual.all { icon ->
                val item = expected[icon.id.toLong()] ?: return@all false
                icon.screenId == item.screen && icon.cellX == item.x && icon.cellY == item.y &&
                    icon.spanX == item.width && icon.spanY == item.height &&
                    (item.label == null || (icon.user == Process.myUserHandle() && icon.itemType == Favorites.ITEM_TYPE_APPLICATION))
            }
        }
        return verified && state.model.hasCallbacks()
    }

    private suspend fun commit(plan: HomePlan?, redo: Boolean) = withContext(MODEL_EXECUTOR.asCoroutineDispatcher()) {
        val state = loaded()
        val controller = state.model.modelDbController
        val previousLoad = state.model.lastLoadId
        val expected = controller.newTransaction().use { tx ->
            val staged = LauncherHomeStore(state, tx.db).stage(plan, redo) { current ->
                check(modelMatches(state, current)) { "Home is changing. Preview again." }
            }
            ensureActive()
            check(state.model.isModelLoaded()) { "Home is reloading. Preview again." }
            tx.commit()
            staged
        }
        // SQLite has committed. Even if readback fails, rebind from durable state, never stale memory.
        try {
            check(LauncherHomeStore(state, controller.db).snapshot() == expected) {
                "Home changed after saving. Check its current state before continuing."
            }
        } finally {
            state.model.forceReload()
        }
        // forceReload posts the loader onto this same serial executor. Check its *new*
        // workspace before acknowledging success. Never run a second mutation on failure.
        val reloaded = CompletableDeferred<Boolean>()
        MODEL_EXECUTOR.post {
            val verified = runCatching {
                // The load generation must advance. Mask only that one expected difference.
                state.model.lastLoadId != previousLoad && modelMatches(state, expected) &&
                    LauncherHomeStore(state, controller.db, previousLoad).snapshot() == expected
            }
            reloaded.complete(verified.getOrDefault(false))
        }
        check(reloaded.await()) { "Saved, but Home reload was not verified. Reopen Home and check before retrying." }
    }
}

private class LauncherHomeStore(
    private val state: LauncherAppState,
    private val db: SQLiteDatabase,
    private val verifiedLoad: Int? = null,
) : HomeStore {
    override fun run(sql: String, vararg parameters: Any) {
        if (parameters.isEmpty()) db.execSQL(sql) else db.execSQL(sql, parameters)
    }

    override fun scalar(sql: String): String? = db.rawQuery(sql, null).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    override fun readWorkspace(): WorkspaceSnapshot {
        val context = state.context
        val idp = state.invariantDeviceProfile
        val preferences = PreferenceManager2.getInstance(context)
        check(PreferenceManager.getInstance(context).layoutEditor.get()) { "Layout editor is off." }
        check(state.model.isModelLoaded()) { "Wait for Home to load." }
        check(!preferences.lockHomeScreen.firstBlocking()) { "Home is locked. Unlock it in settings first." }
        val users = checkNotNull(context.getSystemService(UserManager::class.java))
        val personal = Process.myUserHandle()
        val serial = checkNotNull(users.unlockedPersonalSerial()) { "Unlock the primary profile first." }
        val hidden = preferences.hiddenApps.firstBlocking()
        val filter = AppFilter(context)
        val apps = checkNotNull(context.getSystemService(LauncherApps::class.java))
            .getActivityList(null, personal).asSequence()
            .filter { info ->
                info.user == personal && filter.shouldShowApp(info.componentName) &&
                    ComponentKey(info.componentName, personal).toString() !in hidden &&
                    info.applicationInfo.enabled && info.applicationInfo.flags and ApplicationInfo.FLAG_SUSPENDED == 0 &&
                    (Build.VERSION.SDK_INT < 35 || !info.activityInfo.isArchived)
            }.associateBy { it.componentName }
        val reserved = if (preferences.enableSmartspace.firstBlocking()) idp.numSearchContainerColumns else 0
        val policy = mutableListOf(
            db.path.orEmpty(),
            idp.dbFile.orEmpty(),
            (verifiedLoad ?: state.model.lastLoadId).toString(),
            context.resources.configuration.orientation.toString(),
            LauncherPrefs.get(context).get(LauncherPrefs.WORKSPACE_SCREEN_ORDER),
            serial.toString(),
            fingerprint(hidden.sorted()),
            fingerprint(apps.keys.map { it.flattenToString() }.sorted()),
        )
        val desktop = mutableListOf<Placement>()
        // No icon blobs. Keep non-desktop rows as opaque readback checks. Never parse a foreign intent.
        db.rawQuery(
            "SELECT _id,container,screen,cellX,cellY,spanX,spanY,itemType,profileId,restored,intent,title," +
                "rank,appWidgetId,appWidgetProvider,options,appWidgetSource,modified FROM favorites ORDER BY _id LIMIT 4097",
            null,
        ).use { cursor ->
            check(cursor.count <= 4096) { "Too many placements to verify." }
            while (cursor.moveToNext()) {
                val desktopRow = cursor.getInt(1) == Favorites.CONTAINER_DESKTOP
                val stamp = fingerprint(
                    (0 until cursor.columnCount).filterNot { desktopRow && it in 3..4 }.map { cursor.getString(it) },
                )
                if (!desktopRow) {
                    policy.add(stamp)
                    continue
                }
                fun integer(index: Int): Int {
                    val value = cursor.getLong(index)
                    check(!cursor.isNull(index) && value in 0..Int.MAX_VALUE.toLong()) { "Home has invalid coordinates." }
                    return value.toInt()
                }
                val width = integer(5)
                val height = integer(6)
                val candidate = width == 1 && height == 1 && !cursor.isNull(7) &&
                    cursor.getInt(7) == Favorites.ITEM_TYPE_APPLICATION && !cursor.isNull(8) &&
                    cursor.getLong(8) == serial && cursor.getInt(9) == 0 && !cursor.isNull(10)
                val label = if (candidate) {
                    val component = runCatching { Intent.parseUri(cursor.getString(10), 0).component }.getOrNull()
                    apps[component]?.label?.toString()?.take(80)?.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
                        ?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                desktop += Placement(cursor.getLong(0), integer(2), integer(3), integer(4), width, height, stamp, label)
            }
        }
        val snapshot = WorkspaceSnapshot(idp.numColumns, idp.numRows, reserved, fingerprint(policy), items = desktop)
        // Reject invalid dimensions before consulting Launcher3's own occupancy implementation.
        snapshot.cells()
        for ((page, items) in desktop.groupBy { it.screen }) {
            val grid = GridOccupancy(snapshot.columns, snapshot.rows)
            if (page == 0 && reserved > 0) grid.markCells(0, 0, reserved, 1, true)
            for (item in items) {
                check(grid.isRegionVacant(item.x, item.y, item.width, item.height)) { "Home placement conflict." }
                grid.markCells(item.x, item.y, item.width, item.height, true)
            }
        }
        return snapshot
    }
}
