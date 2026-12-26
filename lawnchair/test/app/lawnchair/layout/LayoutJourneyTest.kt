package app.lawnchair.layout

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import app.lawnchair.data.AppDatabase
import app.lawnchair.data.folder.FolderInfoEntity
import app.lawnchair.layout.core.Catalog
import app.lawnchair.layout.core.Draft
import app.lawnchair.layout.core.Entry
import app.lawnchair.layout.core.Organizer
import app.lawnchair.layout.core.Recipe
import app.lawnchair.layout.home.decodeReference
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.management.ManagementFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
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

/** Instrument the shipping composables and on-disk Room DAO. Only package discovery and the enablement switch are injected. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h900dp")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayoutJourneyTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val catalog = Catalog(
        listOf("Teams", "Classroom", "Moodle", "Slack", "Outlook", "Quizlet").map {
            Entry("fixture.app/.$it#0", it)
        },
    )
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var store: DrawerStore
    private val dao get() = db.revisionDao()

    @Before
    fun open() {
        db = Room.databaseBuilder(app, AppDatabase::class.java, "review.db").allowMainThreadQueries().build()
        store = DrawerStore(app, { db }, { catalog }, Dispatchers.IO)
    }

    @After
    fun close() = db.close()

    private fun capture(name: String) {
        // Synthetic labels only. Save actual native-rendered Compose output for inspection.
        val image = ui.onRoot().captureToImage().asAndroidBitmap()
        val colors = mutableSetOf<Int>()
        for (y in 0 until image.height step 8) {
            for (x in 0 until image.width step 8) colors.add(image.getPixel(x, y))
        }
        assertTrue("Blank capture at $name", colors.size > 15)
        val file = File("build/reports/layout/$name.png")
        checkNotNull(file.parentFile).mkdirs()
        file.outputStream().use { out -> assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out)) }
    }

    private fun click(text: String) {
        ui.onNodeWithText(text).assertIsEnabled().performClick()
    }

    private fun scroll(text: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
    }

    private fun waitForRead(model: LayoutModel) {
        ui.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.busy
        }
        ui.waitForIdle()
    }

    private fun settle(model: LayoutModel) {
        waitForRead(model)
        assertTrue(model.status, model.plan != null)
    }

    // Use JVM uptime rather than Robolectric's synthetic frame clock. Diagnostic only.
    private fun now() = ManagementFactory.getRuntimeMXBean().uptime

    private fun observed(event: String, start: Long) {
        val runtime = Runtime.getRuntime()
        println("host-only $event elapsedMs=${now() - start} usedHeapBytes=${runtime.totalMemory() - runtime.freeMemory()}")
    }

    @Test
    fun cancelThenExcludeApplyReopenAndUndo() {
        fun session(block: (LayoutModel) -> Unit) {
            val start = now()
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val model = LayoutModel(app, store) { true }
            controller.get().setContent { MaterialTheme { Editor(model, controller.get()::finish, {}) } }
            settle(model)
            observed("open-editor", start)
            block(model)
            controller.pause().stop().destroy()
        }
        session { model ->
            click("Use example")
            click("Preview")
            assertTrue(model.plan!!.ready)
            click("Cancel")
            assertTrue(dao.groups().isEmpty())
            assertTrue(dao.members().isEmpty())
            assertNull(dao.history())
        }
        session { model ->
            click("Use example")
            val previewStart = now()
            click("Preview")
            observed("preview", previewStart)
            assertEquals(setOf("fixture.app/.Teams#0"), model.plan!!.draft.locks)
            assertEquals(5, model.plan!!.choices.size)
            capture("preview")
            val scrollStart = now()
            scroll("Exclude")
            observed("scroll-to-first-change", scrollStart)
            ui.onAllNodes(hasText("Exclude"))[0].performClick()
            assertEquals(4, model.plan!!.choices.size)
            assertFalse("fixture.app/.Classroom#0" in model.plan!!.choices)
            capture("correction")
            ui.runOnIdle { model.filter = "Quizlet" }
            ui.onNodeWithText("Apply Drawer").assertDoesNotExist()
            click("Clear filter to review")
            assertTrue(model.filter.isEmpty())
            click("Apply Drawer")
            ui.onNodeWithText("4 app changes · 2 folders", substring = true).assertExists()
            assertNull(dao.history())
            val saveStart = now()
            click("Apply")
            settle(model)
            observed("apply-and-verify", saveStart)
            assertEquals("Saved and verified", model.status)
            capture("applied")
            assertEquals(setOf("School", "Work"), dao.groups().map { it.title }.toSet())
            val byFolder = dao.members().groupBy { it.folderId }
            assertEquals(
                mapOf("School" to setOf("Moodle", "Quizlet"), "Work" to setOf("Slack", "Outlook")),
                dao.groups().associate { folder ->
                    folder.title to byFolder.getValue(folder.id).map { it.componentKey!!.substringAfter("/.").substringBefore("#") }.toSet()
                },
            )
            assertEquals(
                setOf("Moodle", "Quizlet", "Slack", "Outlook"),
                dao.members().map { it.componentKey!!.substringAfter("/.").substringBefore("#") }.toSet(),
            )
        }
        close()
        open()
        session { model ->
            assertEquals(4, dao.members().size)
            assertEquals(1L, model.plan!!.base.generation)
            val folders = runBlocking { db.folderDao().getAllFoldersWithItems().first() }
            assertEquals(
                listOf("School" to listOf("Moodle", "Quizlet"), "Work" to listOf("Slack", "Outlook")),
                folders.map { folder ->
                    folder.folder.title to folder.items.sortedBy { it.rank }.map { it.componentKey!!.substringAfter("/.").substringBefore("#") }
                },
            )
            scroll("Undo")
            click("Undo")
            val undoStart = now()
            ui.onNode(hasText("Undo") and hasAnyAncestor(isDialog())).performClick()
            settle(model)
            observed("undo-and-verify", undoStart)
            assertEquals("Undone and verified", model.status)
            capture("undo")
            assertTrue(dao.groups().isEmpty())
            assertTrue(dao.members().isEmpty())
            assertEquals(2L, model.plan!!.base.generation)
            assertTrue(runBlocking { db.folderDao().getAllFoldersWithItems().first() }.isEmpty())
        }
    }

    @Test
    fun changedEligibilityAndFailedRefreshRevokeReviewBeforeDisclosure() {
        var locked = false
        var visible = catalog
        val source = DrawerStore(app, { db }, {
            check(!locked) { "Unlock your personal profile first." }
            visible
        }, Dispatchers.IO)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val model = LayoutModel(app, source) { true }
        controller.get().setContent { MaterialTheme { Editor(model, controller.get()::finish, {}) } }
        settle(model)
        ui.runOnIdle {
            model.request = "group by category"
            model.describe()
            model.selected = setOf(catalog.apps.first().key)
            model.prepareExport()
            assertTrue(model.ticket != null && model.fileText != null)
            visible = catalog.copy(apps = catalog.apps.drop(1))
            model.nano()
        }
        waitForRead(model)
        assertTrue(model.status, "changed" in model.status)
        assertNull(model.plan)
        assertNull(model.ticket)
        assertNull(model.fileText)
        assertTrue(model.selected.isEmpty())
        ui.runOnIdle { model.refresh() }
        settle(model)
        assertEquals(5, model.plan!!.base.catalog.apps.size)
        ui.runOnIdle {
            model.request = "Separate school and work"
            model.describe()
            assertTrue(model.plan!!.ready)
            locked = true
            model.refresh()
        }
        waitForRead(model)
        assertNull(model.plan)
        assertTrue(model.turns.isEmpty())
        click("Use example")
        click("Preview")
        ui.onNodeWithText("No personal app list", substring = true).assertExists()
        assertNull(dao.history())
        assertTrue(dao.groups().isEmpty())
        controller.pause().stop().destroy()
    }

    @Test
    fun darkAccentOnBlackShowsLowContrastWarningWithoutApplyingAnything() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val base = Look(null, null, null)
        val recipe = Recipe.decode(Recipe("000000", true, 115).encode())
        assertEquals(Look("custom|#ff000000", "custom|#ff000000", 1.15f), base.styled(recipe))
        controller.get().setContent {
            MaterialTheme { androidx.compose.foundation.layout.Column { ColorSample(recipe) } }
        }
        ui.onNodeWithText("Low contrast", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Sample · #000000").assertIsDisplayed()
        capture("contrast")
        assertNull(dao.history())
        controller.pause().stop().destroy()
    }

    @Test
    fun largeTextRtlReviewKeepsConfirmationAndCancelReachable() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val model = LayoutModel(app, store) { true }
        controller.get().setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                MaterialTheme { Editor(model, controller.get()::finish, {}) }
            }
        }
        settle(model)
        scroll("Use example")
        click("Use example")
        scroll("Preview")
        click("Preview")
        scroll("Locked · Teams")
        ui.onNodeWithText("Cancel").assertIsDisplayed()
        ui.onNodeWithText("Apply Drawer").assertIsDisplayed().assertIsEnabled()
        capture("rtl-large")
        click("Cancel")
        assertNull(dao.history())
        controller.pause().stop().destroy()
    }

    @Test
    fun referenceStreamHonorsRotationAndRejectsUnsafeInputs() {
        val resolver = app.contentResolver
        val source = Uri.parse("content://fixture/images/reference")
        val pixels = IntArray(240 * 400) { 0xff101010.toInt() }
        fun box(x: Int, y: Int, width: Int, height: Int) {
            for (column in x until x + width) for (row in y until y + height) {
                pixels[row * 240 + column] = 0xffef2020.toInt()
            }
        }
        box(12, 25, 160, 45)
        for (y in listOf(92, 152, 212, 272, 356)) for (x in listOf(15, 75, 135, 195)) box(x, y, 30, 30)
        val image = Bitmap.createBitmap(pixels, 240, 400, Bitmap.Config.ARGB_8888)
        fun read(bytes: ByteArray) = runBlocking {
            shadowOf(resolver).registerInputStream(source, bytes.inputStream())
            decodeReference(resolver, source)
        }
        val buffer = ByteArrayOutputStream()
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, buffer))
        val shape = read(buffer.toByteArray())
        assertEquals(4, shape.columns)
        assertEquals(4, shape.rows)
        assertTrue(shape.dock && shape.widgets == 1)
        val file = File(app.cacheDir, "rotation.jpg")
        val rotated = Bitmap.createBitmap(image, 0, 0, 240, 400, Matrix().apply { postRotate(-90f) }, false)
        file.outputStream().use { assertTrue(rotated.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val adjusted = read(file.readBytes())
        assertEquals(shape.columns, adjusted.columns)
        assertEquals(shape.rows, adjusted.rows)
        assertTrue(adjusted.dock)
        assertTrue(runCatching { read(ByteArray(8 * 1024 * 1024 + 1)) }.isFailure)
        assertTrue(runCatching { read(byteArrayOf(1, 2, 3)) }.isFailure)
        assertTrue(runCatching { runBlocking { decodeReference(resolver, Uri.fromFile(file)) } }.isFailure)
        shadowOf(resolver).registerInputStreamSupplier(source) { throw SecurityException("revoked") }
        assertTrue(runCatching { runBlocking { decodeReference(resolver, source) } }.isFailure)
    }

    @Test
    fun childInsertFailureRollsBackParentAndReceiptAndStaleReplayIsRefused() = runBlocking {
        val base = store.snapshot()
        val plan = Organizer.plan(base, Draft(purposes = setOf("School")), 7L)
        assertTrue(plan.ready)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_child BEFORE INSERT ON FolderItems BEGIN SELECT RAISE(ABORT,'fault'); END")
        assertTrue(runCatching { store.apply(plan) }.isFailure)
        assertEquals(base, store.snapshot())
        assertNull(dao.history())
        sql.execSQL("DROP TRIGGER fail_child")
        dao.add(FolderInfoEntity(1, "Other", false, 0, 77))
        val modified = store.snapshot()
        assertTrue(runCatching { store.apply(plan) }.exceptionOrNull()?.message?.contains("changed") == true)
        assertEquals(modified, store.snapshot())
        assertNull(dao.history())
    }
}
