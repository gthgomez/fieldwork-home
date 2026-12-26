package app.lawnchair.layout

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.os.UserHandle
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.widget.WidgetDropResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ImportTest {
    @Test
    fun stagingRejectsOtherProfilesAndRollsBackFailedSanitization() {
        val app = RuntimeEnvironment.getApplication()
        val controller = object : ModelDbController(app, null, null, null, null) {
            override fun getSerialNumberForUser(user: UserHandle) = 0L
            override fun getDb(): SQLiteDatabase = throw AssertionError("Opened live database while staging")
        }
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { stage ->
            stage.execSQL(
                "CREATE TABLE favorites (_id INTEGER PRIMARY KEY, profileId INTEGER DEFAULT 0, " +
                    "itemType INTEGER, restored INTEGER DEFAULT 0, screen INTEGER)",
            )
            stage.execSQL("INSERT INTO favorites VALUES (11,0,0,0,8),(12,9,0,0,9)")
            fun rows() = stage.rawQuery("SELECT _id,profileId,restored,screen FROM favorites ORDER BY _id", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(List(4) { cursor.getInt(it) })
                }
            }
            val previous = rows()
            assertFalse(RestoreDbTask.performRestore(app, controller, stage))
            assertEquals(previous, rows())
            stage.execSQL("DELETE FROM favorites WHERE profileId=9")
            stage.execSQL("CREATE TRIGGER fail_update AFTER UPDATE ON favorites BEGIN SELECT RAISE(ABORT,'fault'); END")
            assertFalse(RestoreDbTask.performRestore(app, controller, stage))
            assertEquals(previous.take(1), rows())
            stage.execSQL("DROP TRIGGER fail_update")
            assertTrue(RestoreDbTask.performRestore(app, controller, stage))
            val item = rows().single()
            assertEquals(11, item[0])
            assertEquals(0, item[1])
            assertTrue(item[2] > 0)
            assertEquals(8, item[3])
        }
    }

    @Test
    fun widgetCancellationCannotAcceptAnotherProviderId() {
        assertEquals(WidgetDropResult.CANCEL, WidgetDropResult.resolve(701, 701, false))
        assertEquals(WidgetDropResult.CANCEL, WidgetDropResult.resolve(701, 809, true))
        assertEquals(WidgetDropResult.IGNORE, WidgetDropResult.resolve(-1, 809, true))
        assertEquals(WidgetDropResult.ACCEPT, WidgetDropResult.resolve(701, -1, true))
    }
}
