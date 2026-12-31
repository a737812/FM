/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Intent
import androidx.core.view.WindowInsetsCompat
import me.zhanghai.android.files.settings.SettingsUiLogic
import me.zhanghai.android.files.ui.WindowTopInset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Freeform window insets (#41), own task for external files (#36) and row swipe actions (#40). */
class FileSwipeAndInsetsTest {

    private val main = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")

    private fun elements(path: String, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(main, path)).getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun value(name: String, tag: String = "string"): String =
        elements(STRINGS, tag).single { it.getAttribute("name") == name }.textContent

    private fun array(name: String): List<String> {
        val items = elements(STRINGS, "string-array").single { it.getAttribute("name") == name }
            .getElementsByTagName("item")
        return (0 until items.length).map { items.item(it).textContent }
    }

    // Issue #41: the caption bar of freeform windows

    @Test
    fun captionBarTallerThanTheStatusBarSetsTheTopInset() {
        assertEquals(84, WindowTopInset.compute(statusBar = 48, captionBar = 84, displayCutout = 0))
        assertEquals(84, WindowTopInset.compute(statusBar = 0, captionBar = 84, displayCutout = 0, minimum = 48))
    }

    @Test
    fun withoutCaptionBarTheTopInsetIsTheSameAsBefore() {
        for (statusBar in listOf(0, 24, 63, 110)) {
            for (cutout in listOf(0, 63, 136)) {
                for (minimum in listOf(0, 63)) {
                    assertEquals(
                        maxOf(statusBar, cutout, minimum),
                        WindowTopInset.compute(statusBar, captionBar = 0, displayCutout = cutout, minimum = minimum)
                    )
                }
            }
        }
    }

    @Test
    fun overlappingBarsAreNotAddedUp() {
        assertEquals(100, WindowTopInset.compute(statusBar = 100, captionBar = 84, displayCutout = 90, minimum = 80))
    }

    @Test
    fun edgeToEdgePaddingCoversTheCaptionBar() {
        val types = WindowTopInset.edgeToEdgeTypes()
        for (type in listOf(
            WindowInsetsCompat.Type.statusBars(),
            WindowInsetsCompat.Type.navigationBars(),
            WindowInsetsCompat.Type.captionBar(),
            WindowInsetsCompat.Type.displayCutout()
        )) {
            assertEquals(type, types and type)
        }
        assertEquals(0, types and WindowInsetsCompat.Type.ime())
        assertEquals(types or WindowInsetsCompat.Type.ime(), WindowTopInset.edgeToEdgeTypes(includeIme = true))
    }

    // Issue #40: what is stored

    @Test
    fun defaultsKeepTheSwipeAsItWas() {
        assertEquals(FileSwipeAction.SELECT, FileSwipeActions.DEFAULT.leftToRight)
        assertEquals(FileSwipeAction.NONE, FileSwipeActions.DEFAULT.rightToLeft)
        assertEquals(FileSwipeActions.DEFAULT.leftToRight.key, value("pref_default_value_file_swipe_left_to_right"))
        assertEquals(FileSwipeActions.DEFAULT.rightToLeft.key, value("pref_default_value_file_swipe_right_to_left"))
    }

    @Test
    fun missingOrUnknownValuesFallBackToTheDefaultOfTheirDirection() {
        assertEquals(FileSwipeActions.DEFAULT, FileSwipeActions.fromKeys(null, null))
        assertEquals(FileSwipeActions.DEFAULT, FileSwipeActions.fromKeys("from_a_newer_version", ""))
    }

    @Test
    fun everyActionIsRestoredFromItsKeyInBothDirections() {
        for (action in FileSwipeAction.entries) {
            assertEquals(
                FileSwipeActions(action, FileSwipeAction.NONE), FileSwipeActions.fromKeys(action.key, "none")
            )
            assertEquals(
                FileSwipeActions(FileSwipeAction.NONE, action), FileSwipeActions.fromKeys("none", action.key)
            )
        }
    }

    @Test
    fun settingsListTheActionsInTheOrderOfTheEnum() {
        assertEquals(FileSwipeAction.entries.map { it.key }, array("om_swipe_action_values"))
        assertEquals(
            listOf("none", "select", "delete", "copy", "move", "share", "bookmark", "menu", "properties")
                .map { "@string/om_swipe_action_$it" },
            array("om_swipe_action_entries")
        )
    }

    @Test
    fun theThreeSettingsAreShownAndCanBeSearched() {
        val shown = File(main, "res/xml/settings.xml").readText()
        for (name in listOf("external_intent_new_task", "file_swipe_left_to_right", "file_swipe_right_to_left")) {
            assertTrue(name, shown.contains("android:key=\"@string/pref_key_$name\""))
            assertTrue(name, shown.contains("/pref_default_value_$name\""))
            assertTrue(name, SettingsUiLogic.keywordsForKey(value("pref_key_$name")).isNotEmpty())
        }
    }

    // Issue #40: which swipes a row takes

    @Test
    fun eachDirectionRunsItsOwnAction() {
        val actions = FileSwipeActions(FileSwipeAction.SHARE, FileSwipeAction.DELETE)
        assertEquals(FileSwipeAction.SHARE, actions.forDx(80f))
        assertEquals(FileSwipeAction.DELETE, actions.forDx(-80f))
        assertEquals(FileSwipeAction.NONE, actions.forDx(0f))
    }

    @Test
    fun aDirectionWithoutActionIsLeftToThePanels() {
        val actions = FileSwipeActions(FileSwipeAction.NONE, FileSwipeAction.DELETE)
        assertFalse(actions.takes(80f))
        assertTrue(actions.takes(-80f))
        assertTrue(FileSwipeActions.DEFAULT.takes(80f))
        assertFalse(FileSwipeActions.DEFAULT.takes(-80f))
    }

    @Test
    fun withOnePanelSelectingLeavesTheRowToThePanelsButOtherActionsDoNot() {
        val byDefault = FileSwipeActions.DEFAULT.effective(singlePanel = true, picking = false)
        assertFalse(byDefault.takes(80f))
        assertFalse(byDefault.takes(-80f))
        val chosen = FileSwipeActions(FileSwipeAction.SELECT, FileSwipeAction.COPY_TO_OTHER_PANEL)
            .effective(singlePanel = true, picking = false)
        assertFalse(chosen.takes(80f))
        assertEquals(FileSwipeAction.COPY_TO_OTHER_PANEL, chosen.forDx(-80f))
    }

    @Test
    fun withTwoPanelsEveryActionApplies() {
        for (action in FileSwipeAction.entries) {
            val actions = FileSwipeActions(action, action)
            assertEquals(actions, actions.effective(singlePanel = false, picking = false))
        }
    }

    /** Issue #46: with its setting on, the swipe that opens the side menu is not for the rows. */
    @Test
    fun theSwipeOfTheSideMenuIsLeftFreeByTheRows() {
        val actions = FileSwipeActions(FileSwipeAction.SELECT, FileSwipeAction.DELETE)
        val opening = actions.effective(singlePanel = false, picking = false, drawerDx = 1f)
        assertFalse(opening.takes(80f))
        assertEquals(FileSwipeAction.DELETE, opening.forDx(-80f))
        // A swipe that starts on the icon still selects.
        assertTrue(opening.iconSelects(80f))
        val rtl = actions.effective(singlePanel = false, picking = false, drawerDx = -1f)
        assertEquals(FileSwipeAction.SELECT, rtl.forDx(80f))
        assertFalse(rtl.takes(-80f))
        assertTrue(PanelSwipe.opensSideMenu(80f, isRtl = false))
        assertTrue(PanelSwipe.opensSideMenu(-80f, isRtl = true))
        // With one panel at a time, going back to the first panel comes before the side menu.
        assertEquals(0, PanelSwipe.target(active = 1, dx = 80f, isRtl = false))
        assertEquals(null, PanelSwipe.target(active = 0, dx = 80f, isRtl = false))
        val shown = File(main, "res/xml/settings.xml").readText()
        assertTrue(shown.contains("android:key=\"@string/pref_key_drawer_swipe_anywhere\""))
        val default = elements("res/values/donottranslate_prefs.xml", "bool")
            .single { it.getAttribute("name") == "pref_default_value_drawer_swipe_anywhere" }
        assertEquals("false", default.textContent)
    }

    @Test
    fun pickingFilesForAnotherAppOnlySelects() {
        for (action in FileSwipeAction.entries) {
            val expected = if (action == FileSwipeAction.SELECT) action else FileSwipeAction.NONE
            assertEquals(
                FileSwipeActions(expected, expected),
                FileSwipeActions(action, action).effective(singlePanel = false, picking = true)
            )
        }
    }

    @Test
    fun theIconSelectsUnlessTheDirectionHasAnotherAction() {
        val actions = FileSwipeActions(FileSwipeAction.SELECT, FileSwipeAction.DELETE)
        assertTrue(actions.iconSelects(80f))
        assertFalse(actions.iconSelects(-80f))
        assertTrue(FileSwipeActions.DEFAULT.iconSelects(80f))
        assertTrue(FileSwipeActions.DEFAULT.iconSelects(-80f))
    }

    // Issue #40: the gesture

    @Test
    fun selectingHappensOnceWhileSwipingAndNothingRunsAtTheEnd() {
        val tracker = FileSwipeTracker(FileSwipeActions.DEFAULT)
        assertEquals(FileSwipeTracker.Event.NONE, tracker.onDrag(21f, 22f))
        assertEquals(FileSwipeTracker.Event.SELECT, tracker.onDrag(22f, 22f))
        assertEquals(FileSwipeTracker.Event.NONE, tracker.onDrag(60f, 22f))
        assertEquals(FileSwipeTracker.Event.NONE, tracker.onDrag(5f, 22f))
        assertEquals(FileSwipeTracker.Event.NONE, tracker.onDrag(60f, 22f))
        assertEquals(FileSwipeAction.NONE, tracker.onEnd(lifted = true))
    }

    @Test
    fun otherActionsRunWhenTheFingerIsLiftedPastTheTrigger() {
        for (action in FileSwipeAction.entries - FileSwipeAction.NONE - FileSwipeAction.SELECT) {
            val tracker = FileSwipeTracker(FileSwipeActions(FileSwipeAction.NONE, action))
            assertEquals(FileSwipeTracker.Event.NONE, tracker.onDrag(-63f, 64f))
            assertEquals(FileSwipeTracker.Event.ARMED, tracker.onDrag(-64f, 64f))
            assertEquals(FileSwipeTracker.Event.NONE, tracker.onDrag(-90f, 64f))
            assertEquals(action, tracker.onEnd(lifted = true))
            // Only once.
            assertEquals(FileSwipeAction.NONE, tracker.onEnd(lifted = true))
        }
    }

    @Test
    fun draggingTheRowBackCancels() {
        val tracker = FileSwipeTracker(FileSwipeActions(FileSwipeAction.SELECT, FileSwipeAction.DELETE))
        tracker.onDrag(-80f, 64f)
        assertEquals(FileSwipeAction.DELETE, tracker.armed)
        assertEquals(FileSwipeTracker.Event.DISARMED, tracker.onDrag(-30f, 64f))
        assertEquals(FileSwipeAction.NONE, tracker.onEnd(lifted = true))
    }

    @Test
    fun aTouchTakenAwayByAndroidRunsNothing() {
        val tracker = FileSwipeTracker(FileSwipeActions(FileSwipeAction.NONE, FileSwipeAction.DELETE))
        tracker.onDrag(-80f, 64f)
        assertEquals(FileSwipeAction.NONE, tracker.onEnd(lifted = false))
    }

    @Test
    fun aDirectionWithoutActionNeverArms() {
        val tracker = FileSwipeTracker(FileSwipeActions(FileSwipeAction.NONE, FileSwipeAction.DELETE))
        assertEquals(FileSwipeTracker.Event.NONE, tracker.onDrag(500f, 64f))
        assertEquals(FileSwipeAction.NONE, tracker.onEnd(lifted = true))
    }

    @Test
    fun selectingKeepsItsDistances() {
        assertEquals(
            FileSwipeTravel(trigger = 44f, max = 64f),
            FileSwipeTravel.of(FileSwipeAction.SELECT, rowWidth = 500, density = 2f, isGalleryTile = false)
        )
        assertEquals(
            FileSwipeTravel(trigger = 112f, max = 64f),
            FileSwipeTravel.of(FileSwipeAction.SELECT, rowWidth = 500, density = 2f, isGalleryTile = true)
        )
    }

    @Test
    fun otherActionsNeedALongerSwipeThatFitsInANarrowPanel() {
        val wide = FileSwipeTravel.of(FileSwipeAction.DELETE, rowWidth = 1000, density = 2f, isGalleryTile = false)
        assertEquals(FileSwipeTravel(trigger = 128f, max = 160f), wide)
        val narrow = FileSwipeTravel.of(FileSwipeAction.DELETE, rowWidth = 200, density = 2f, isGalleryTile = false)
        assertEquals(80f, narrow.trigger, 0.01f)
        assertEquals(160f, wide.offset(900f), 0f)
        assertEquals(-160f, wide.offset(-900f), 0f)
        assertEquals(-50f, wide.offset(-50f), 0f)
    }

    // Issue #36: own task

    @Test
    fun aViewerForAnotherAppGetsItsOwnDocumentTask() {
        val flags = ExternalOpenTask.viewerFlags(enabled = true, fromOtherApp = true, keepsEdits = false)
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_CLEAR_TASK,
            flags
        )
    }

    @Test
    fun theTextEditorIsNotRestartedSoItsUnsavedTextStays() {
        val flags = ExternalOpenTask.viewerFlags(enabled = true, fromOtherApp = true, keepsEdits = true)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT, flags)
    }

    @Test
    fun internalLaunchesAndTheSettingOffAddNoFlags() {
        for (keepsEdits in listOf(false, true)) {
            assertEquals(0, ExternalOpenTask.viewerFlags(enabled = true, fromOtherApp = false, keepsEdits = keepsEdits))
            assertEquals(0, ExternalOpenTask.viewerFlags(enabled = false, fromOtherApp = true, keepsEdits = keepsEdits))
        }
        val before = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(before, ExternalOpenTask.explorerFlags(enabled = true, fromOtherApp = false))
        assertEquals(before, ExternalOpenTask.explorerFlags(enabled = false, fromOtherApp = true))
    }

    @Test
    fun theExplorerForAnotherAppDoesNotCloseWhatIsOpenInOpenManager() {
        val flags = ExternalOpenTask.explorerFlags(enabled = true, fromOtherApp = true)
        assertNotEquals(0, flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(0, flags and (Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    @Test
    fun taskFlagsNeverTouchThePermissionsOfTheUri() {
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        for (keepsEdits in listOf(false, true)) {
            val flags = ExternalOpenTask.viewerFlags(enabled = true, fromOtherApp = true, keepsEdits = keepsEdits)
            assertEquals(0, flags and grants)
        }
        val smartOpen = File(main, "java/me/zhanghai/android/files/filelist/SmartOpenActivity.kt").readText()
        assertTrue(smartOpen.contains("addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)"))
        assertTrue(smartOpen.contains("addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)"))
    }

    private fun mustLeave(
        action: String?,
        enabled: Boolean = true,
        flags: Int = 0,
        fromOtherApp: Boolean = true,
        isTaskRoot: Boolean = false
    ) = ExternalOpenTask.mustLeaveCallerTask(enabled, action, flags, fromOtherApp, isTaskRoot)

    @Test
    fun aFolderOpenedInsideAnotherAppMovesToItsOwnTask() {
        assertTrue(mustLeave(Intent.ACTION_VIEW))
        assertFalse(mustLeave(Intent.ACTION_VIEW, enabled = false))
        assertFalse(mustLeave(Intent.ACTION_VIEW, fromOtherApp = false))
        assertFalse(mustLeave(Intent.ACTION_VIEW, isTaskRoot = true))
        assertFalse(mustLeave(Intent.ACTION_VIEW, flags = Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test
    fun pickersStayInTheTaskOfTheAppThatWaitsForTheirResult() {
        for (action in listOf(
            Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_CREATE_DOCUMENT,
            Intent.ACTION_OPEN_DOCUMENT_TREE, Intent.ACTION_PICK, Intent.ACTION_MAIN, null
        )) {
            assertFalse(action, mustLeave(action))
        }
    }

    @Test
    fun theManifestDoesNotMoveThePickersToAnotherTask() {
        // Either attribute would make Android cancel the result that the other app waits for.
        val activities = elements("AndroidManifest.xml", "activity")
            .associateBy { it.getAttribute("android:name").substringAfterLast('.') }
        for (name in listOf("FileListActivity", "FilePickerActivity", "SmartOpenActivity")) {
            val activity = activities.getValue(name)
            assertEquals(name, "", activity.getAttribute("android:documentLaunchMode"))
            assertFalse(name, activity.getAttribute("android:launchMode") in listOf("singleTask", "singleInstance"))
        }
    }

    @Test
    fun ownTaskIsOnByDefault() {
        assertEquals("true", value("pref_default_value_external_intent_new_task", tag = "bool"))
    }

    private companion object {
        const val STRINGS = "res/values/strings_swipe_task.xml"
    }
}
