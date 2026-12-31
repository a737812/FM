/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** User report #1292: the home set in the ⋮ menu or in Settings was not opened after a restart. */
class HomeDirectoryPolicyTest {

    private val internal = "/storage/emulated/0"

    /** What Android keeps of a panel: whether it starts at home, and the folder it was asked for. */
    private class PanelArguments(val requested: String?) {
        val startsAtHome = HomeDirectoryPolicy.startsAtHome(requested)
    }

    private fun open(panel: PanelArguments, home: String) =
        HomeDirectoryPolicy.startDirectory(panel.startsAtHome, panel.requested, home)

    @Test
    fun aFreshLaunchOpensTheConfiguredHome() {
        assertEquals(internal, open(PanelArguments(null), home = internal))
        // Exit and open again: new panels, and the home set meanwhile.
        assertEquals("$internal/Download", open(PanelArguments(null), home = "$internal/Download"))
    }

    @Test
    fun aPanelRestoredByAndroidOpensTheHomeSetSinceNotTheOldOne() {
        val panel = PanelArguments(null)
        assertEquals(internal, open(panel, home = internal))
        // The home changes, Android ends the process and gives the same panel back.
        assertEquals("$internal/Music", open(panel, home = "$internal/Music"))
    }

    @Test
    fun aFolderAskedForWinsOverHome() {
        val panel = PanelArguments("$internal/DCIM")
        assertFalse(panel.startsAtHome)
        assertEquals("$internal/DCIM", open(panel, home = "$internal/Download"))
        // Told to start at home (the right panel of a file picker), the asked folder is not used.
        assertEquals(
            "$internal/Download",
            HomeDirectoryPolicy.startDirectory(true, "$internal/DCIM", "$internal/Download")
        )
    }

    @Test
    fun setAsHomeChangesThePanelTheAppOpensOn() {
        assertEquals(listOf(0), HomeDirectoryPolicy.panelsToSet(activePanel = 0, isSinglePanel = false))
        assertEquals(listOf(1), HomeDirectoryPolicy.panelsToSet(activePanel = 1, isSinglePanel = false))
        // One panel at a time the app opens on the left one, whichever was on screen.
        for (active in 0..1) {
            assertTrue(0 in HomeDirectoryPolicy.panelsToSet(active, isSinglePanel = true))
            assertTrue(active in HomeDirectoryPolicy.panelsToSet(active, isSinglePanel = true))
        }
    }

    @Test
    fun homeLeadsToTheInternalStorageOnlyWhenHomeItselfFailed() {
        val home = "$internal/Download"
        assertEquals(home, HomeDirectoryPolicy.homeTarget(home, "$internal/DCIM", internal))
        assertEquals(home, HomeDirectoryPolicy.homeTarget(home, null, internal))
        assertEquals(internal, HomeDirectoryPolicy.homeTarget(home, home, internal))
    }

    /** The menu entry only showed "Path set as home", and the panels got a copy of the home. */
    @Test
    fun theMenuSavesTheHomeAndNoPanelKeepsACopyOfIt() {
        val main = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")
        val activity = File(main, "java/me/zhanghai/android/files/filelist/FileListActivity.kt").readText()
        val menuEntry = activity.substringAfter("R.id.mt_menu_set_as_home -> {").substringBefore("}")
        assertTrue(menuEntry.contains("setActiveFolderAsHome()"))
        val setHome = activity.substringAfter("private fun setActiveFolderAsHome() {").substringBefore("\n    }")
        assertTrue(setHome.contains(".putValue(path)"))
        assertFalse(Regex("""extraPath = Settings\.""").containsMatchIn(activity))
    }
}
