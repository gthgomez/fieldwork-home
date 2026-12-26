package app.lawnchair.layout

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import app.lawnchair.data.AppDatabase
import app.lawnchair.data.folder.FolderInfoEntity
import app.lawnchair.data.folder.FolderItemEntity
import app.lawnchair.layout.core.Catalog
import app.lawnchair.layout.core.Entry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h900dp")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeCatalogTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test
    fun correctAndExcludeInTwoHundredEntriesThenUndoAfterIndependentEdit() {
        val app: Application = RuntimeEnvironment.getApplication()
        val catalog = Catalog(
            listOf("Teams", "Classroom", "Slack", "Moodle", "Outlook", "Quizlet", "GitHub", "Coding").map {
                Entry("fixture.app/.sample.$it#0", it)
            } + List(192) { Entry("fixture.item$it/.Main#0", "Unknown $it") },
        )
        val work = FolderInfoEntity(7, "Work", false, 0, 17)
        val pinned = FolderInfoEntity(11, "Pinned", false, 1, 18)
        val previousMember = FolderItemEntity(20, 7, 0, catalog.apps.last().key, 1)
        val protected = listOf(
            FolderItemEntity(21, 11, 0, catalog.apps.first().key, 1),
            FolderItemEntity(22, 11, 1, "fixture.app/.sample.Slack#10", 2),
            FolderItemEntity(23, 11, 2, "fixture.hidden/.Classroom#0", 3),
        )
        val later = FolderInfoEntity(91, "Independent", false, 5, 31)
        fun click(label: String) = ui.onNodeWithText(label).assertIsEnabled().performClick()
        fun scroll(label: String) = ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        fun settle(model: LayoutModel) {
            ui.waitUntil(30000) {
                shadowOf(Looper.getMainLooper()).idle()
                !model.busy
            }
            ui.waitForIdle()
            assertTrue(model.status, model.plan != null)
        }
        fun capture(name: String) {
            val frame = ui.onRoot().captureToImage().asAndroidBitmap()
            val colors = mutableSetOf<Int>()
            for (y in 0 until frame.height step 8) {
                for (x in 0 until frame.width step 8) colors.add(frame.getPixel(x, y))
            }
            assertTrue("Blank capture at $name", colors.size > 15)
            val output = File("build/reports/layout/$name.png")
            output.parentFile?.mkdirs()
            output.outputStream().use { assertTrue(frame.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        }
        fun session(first: Boolean) {
            val db = Room.databaseBuilder(app, AppDatabase::class.java, "catalog.db").allowMainThreadQueries().build()
            val dao = db.revisionDao()
            if (first) {
                dao.add(work)
                dao.add(pinned)
                dao.add(previousMember)
                protected.forEach { dao.add(it) }
            }
            val model = LayoutModel(app, DrawerStore(app, { db }, { catalog }, Dispatchers.IO)) { true }
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                controller.get().setContent { MaterialTheme { Editor(model, controller.get()::finish, {}) } }
                settle(model)
                if (first) {
                    assertEquals(200, model.plan!!.base.catalog.apps.size)
                    click("Use example")
                    click("Preview")
                    ui.onNodeWithText("Refine your request").performTextReplacement("also development")
                    click("Preview")
                    assertEquals(setOf(catalog.apps[0].key), model.plan!!.draft.locks)
                    assertEquals(7, model.plan!!.choices.size)
                    fun filter(value: String) {
                        scroll("Find a personal app")
                        ui.onNodeWithText("Find a personal app").performTextReplacement(value)
                    }
                    filter("Classroom")
                    scroll("Edit")
                    val unedited = model.plan
                    click("Edit")
                    ui.onNodeWithText("Edit suggestion").assertExists()
                    click("Development")
                    click("Cancel")
                    assertEquals(unedited, model.plan)
                    assertNull(dao.history())
                    scroll("Edit")
                    click("Edit")
                    click("Development")
                    ui.onNodeWithContentDescription("Save as a personal rule").performClick()
                    capture("edit")
                    click("Add")
                    click("Clear filter to review")
                    filter("Slack")
                    scroll("Exclude")
                    click("Exclude")
                    click("Clear filter to review")
                    assertNull(dao.history())
                    assertEquals(listOf(previousMember) + protected, dao.members())
                    val plan = model.plan!!
                    assertEquals(6, plan.choices.size)
                    assertEquals("Development", plan.draft.ruleEdits.getValue(catalog.apps[1].key)?.destination)
                    assertEquals(setOf(catalog.apps[2].key), plan.draft.rejected)
                    scroll("Excluded from this review")
                    capture("catalog")
                    click("Apply Drawer")
                    ui.onNodeWithText("6 app changes · 3 folders · 1 rule edit", substring = true).assertExists()
                    click("Apply")
                    settle(model)
                    assertEquals("Saved and verified", model.status)
                    assertEquals(plan.after, model.plan!!.base.drawer)
                    assertEquals(work.id, dao.groups().single { it.title == "Work" }.id)
                    assertEquals(protected, dao.members().filter { it.folderId == 11 })
                    assertEquals(10, dao.members().size)
                    assertTrue(listOf(7, 12, 13).all { plan.after.shown(it, catalog) })
                    dao.add(later)
                } else {
                    val drawer = model.plan!!.base.drawer
                    assertEquals("Development", drawer.rules.getValue(catalog.apps[1].key).destination)
                    val rendered = runBlocking { db.folderDao().getAllFoldersWithItems().first() }
                    assertEquals(listOf(7, 11, 12, 13, 91), rendered.map { it.folder.id })
                    val titles = rendered.associate { row ->
                        row.folder.title to row.items.sortedBy { it.rank }.map { it.componentKey }
                    }
                    assertEquals(listOf(catalog.apps.last().key, catalog.apps[4].key), titles["Work"])
                    assertEquals(listOf(1, 6, 7).map { catalog.apps[it].key }, titles["Development"])
                    assertEquals(listOf(3, 5).map { catalog.apps[it].key }, titles["School"])
                    assertEquals(protected.map { it.componentKey }, titles["Pinned"])
                    scroll("Undo")
                    click("Undo")
                    ui.onNode(hasText("Undo") and hasAnyAncestor(isDialog())).performClick()
                    settle(model)
                    assertEquals("Undone and verified", model.status)
                    assertEquals(listOf(work, pinned, later), dao.groups())
                    assertEquals(listOf(previousMember) + protected, dao.members())
                    assertTrue(model.plan!!.base.drawer.rules.isEmpty())
                    println("PASS 200 personal activities, Teams lock, managed and hidden stand-ins, existing Work ID, 6 approved changes, personal rule, exact reopened sets, undo and independent folder")
                }
            } finally {
                controller.pause().stop().destroy()
                db.close()
            }
        }
        session(true)
        session(false)
    }
}
