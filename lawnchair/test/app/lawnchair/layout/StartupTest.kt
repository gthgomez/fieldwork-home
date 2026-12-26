package app.lawnchair.layout

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import app.lawnchair.data.AppDatabase
import app.lawnchair.data.folder.FolderInfoEntity
import app.lawnchair.data.folder.service.JournalRow
import app.lawnchair.flowerpot.Flowerpot
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class StartupTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test
    fun firstCategoryRequestDoesNotWaitForMainLooper() {
        val context = app
        val worker = Executors.newSingleThreadExecutor()
        try {
            val manager = worker.submit<Flowerpot.Manager> {
                Flowerpot.Manager.getInstance(context)
            }.get(10, TimeUnit.SECONDS)
            assertTrue(manager.getAllPots().isNotEmpty())
            assertSame(manager, Flowerpot.Manager.getInstance(context))
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun backupCheckpointIncludesCommittedFoldersAndHistoryInMainFile() {
        fun database(name: String) = Room.databaseBuilder(app, AppDatabase::class.java, name)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()

        val group = FolderInfoEntity(42, "School", false, 0, 1)
        val source = database("live.db")
        try {
            source.revisionDao().add(group)
            source.revisionDao().save(JournalRow(payload = "receipt"))
            assertTrue(source.openHelper.writableDatabase.isWriteAheadLoggingEnabled)
            runBlocking { source.checkpoint() }
            // Copy just the main file while the original writer remains open, as backup does.
            app.getDatabasePath("live.db").copyTo(app.getDatabasePath("snapshot.db"))
            val restored = database("snapshot.db")
            try {
                assertEquals(listOf(group), restored.revisionDao().groups())
                assertEquals("receipt", restored.revisionDao().history())
            } finally {
                restored.close()
            }
        } finally {
            source.close()
        }
    }
}
