package app.lawnchair.layout

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.os.Process
import android.os.UserManager
import android.widget.TextView
import androidx.room.Room
import app.lawnchair.data.AppDatabase
import app.lawnchair.data.folder.FolderInfoEntity
import app.lawnchair.data.folder.FolderItemEntity
import app.lawnchair.layout.core.Draft
import app.lawnchair.layout.core.Entry
import app.lawnchair.layout.core.Catalog
import app.lawnchair.layout.core.Organizer
import app.lawnchair.util.applyBlackDrawerLabel
import com.android.launcher3.BubbleTextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class RecoveryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test
    fun blackDrawerLabelsLeaveFolderAndSearchSurfacesAlone() {
        val label = TextView(app)
        label.setTextColor(Color.BLACK)
        assertFalse(label.applyBlackDrawerLabel(BubbleTextView.DISPLAY_FOLDER, Color.BLACK, 0.5f))
        assertFalse(label.applyBlackDrawerLabel(10, Color.BLACK, 0.5f)) // DISPLAY_DRAWER_FOLDER
        assertFalse(label.applyBlackDrawerLabel(BubbleTextView.DISPLAY_SEARCH_RESULT, Color.BLACK, 0.5f))
        assertFalse(label.applyBlackDrawerLabel(BubbleTextView.DISPLAY_ALL_APPS, Color.WHITE, 0.5f))
        assertFalse(label.applyBlackDrawerLabel(BubbleTextView.DISPLAY_ALL_APPS, Color.BLACK, 0.25f))
        assertEquals(Color.BLACK, label.currentTextColor)
        assertTrue(label.applyBlackDrawerLabel(BubbleTextView.DISPLAY_ALL_APPS, Color.BLACK, 0.5f))
        assertEquals(Color.WHITE, label.currentTextColor)
        assertTrue(label.applyBlackDrawerLabel(BubbleTextView.DISPLAY_PREDICTION_ROW, Color.BLACK, 1f))
    }

    @Test
    fun personalSerialRequiresUnlockedPrimaryAndKnownIdentity() {
        val users = checkNotNull(app.getSystemService(UserManager::class.java))
        val state = shadowOf(users)
        state.setIsSystemUser(true)
        state.setManagedProfile(false)
        state.setUserUnlocked(true)
        state.setSerialNumberForUser(Process.myUserHandle(), 23L)
        assertEquals(23L, users.unlockedPersonalSerial())
        state.setUserUnlocked(false)
        assertNull(users.unlockedPersonalSerial())
        state.setUserUnlocked(true)
        state.setIsSystemUser(false)
        assertNull(users.unlockedPersonalSerial())
        state.setIsSystemUser(true)
        state.setManagedProfile(true)
        assertNull(users.unlockedPersonalSerial())
        state.setManagedProfile(false)
        assertEquals(23L, users.unlockedPersonalSerial())
        state.setSerialNumberForUser(Process.myUserHandle(), -1L)
        assertNull(users.unlockedPersonalSerial())
    }

    private fun AppDatabase.withDatabase(block: (AppDatabase) -> Unit) {
        try {
            block(this)
        } finally {
            close()
        }
    }

    @Test
    fun migratePreviousDatabaseAndPreserveUnrelatedEditsAcrossUndo() {
        val parent = FolderInfoEntity(52, "Pinned", false, 4, 17)
        val item = FolderItemEntity(65, parent.id, 0, "test/.Teams#0", 18)
        // The only table added by v4 is the journal. Reconstruct the v3 on-disk schema,
        // then use the shipping migration and Room's own schema validation on reopen.
        Room.databaseBuilder(app, AppDatabase::class.java, "upgrade.db").allowMainThreadQueries().build().withDatabase { old ->
            old.revisionDao().add(parent)
            old.revisionDao().add(item)
            old.openHelper.writableDatabase.apply {
                execSQL("DROP TABLE LayoutJournal")
                execSQL("DROP TABLE room_master_table")
                version = 3
            }
        }
        Room.databaseBuilder(app, AppDatabase::class.java, "upgrade.db")
            .addMigrations(AppDatabase.MIGRATION_3_4).allowMainThreadQueries().build().withDatabase { db ->
                val dao = db.revisionDao()
                assertEquals(listOf(parent), dao.groups())
                assertEquals(listOf(item), dao.members())
                assertNull(dao.history())
                val catalog = Catalog(listOf(Entry("test/.Teams#0", "Teams"), Entry("test/.Study#0", "Study")))
                val store = DrawerStore(app, { db }, { catalog }, Dispatchers.IO)
                runBlocking {
                    val base = store.snapshot()
                    val plan = Organizer.plan(base, Draft(purposes = setOf("School")), 19L)
                    val after = store.apply(plan)
                    assertEquals(53, after.drawer.groups.last().id)
                    assertEquals(66, after.drawer.members.last().id)
                    val manual = FolderInfoEntity(75, "Manual", false, 10, 20)
                    dao.add(manual)
                    val undone = store.history(store.snapshot(), true)
                    assertEquals(listOf(parent, manual), dao.groups())
                    assertEquals(listOf(item), dao.members())
                    store.history(undone, false)
                    val renamed = dao.groups().single { it.id == 53 }.copy(title = "Later")
                    dao.change(renamed)
                    val latest = store.snapshot()
                    assertTrue(runCatching { store.history(latest, true) }.isFailure)
                    assertEquals(latest, store.snapshot())
                }
            }
    }

    @Test
    fun circuitBreakerCountsOnlyEditorFailuresAndDelegatesEachTime() {
        val prefs = app.getSharedPreferences("recovery", Context.MODE_PRIVATE)
        val thread = Thread.currentThread()
        val original = thread.uncaughtExceptionHandler
        var delegated = 0
        try {
            thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> delegated++ }
            val recovery = EditorRecovery(prefs, "enabled")
            recovery.install()
            val failure = IllegalStateException().apply {
                stackTrace = arrayOf(StackTraceElement("elsewhere.Home", "start", null, 0))
            }
            recovery.uncaughtException(thread, failure)
            assertTrue(prefs.all.isEmpty())
            failure.stackTrace = arrayOf(StackTraceElement("app.lawnchair.layout.LayoutActivity", "onCreate", null, 1))
            recovery.uncaughtException(thread, failure)
            assertTrue(prefs.getBoolean("enabled", true))
            recovery.uncaughtException(thread, failure)
            assertFalse(prefs.getBoolean("enabled", true))
            assertEquals(3, delegated)
            recovery.detach()
            assertTrue(thread.uncaughtExceptionHandler !== recovery)
        } finally {
            thread.uncaughtExceptionHandler = original
        }
    }
}
