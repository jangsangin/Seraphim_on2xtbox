package com.mi.onextbox.lsp

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LauncherLandscapeHookContractTest {
    private fun source(name: String): String = listOf(File("src/main/java/com/mi/onextbox/lsp/$name.kt"),
        File("app/src/main/java/com/mi/onextbox/lsp/$name.kt")).first { it.isFile }.readText()

    /**
     * Hooks are installed before the launcher sets itself up. Reading a static field there initializes launcher
     * classes too early; on 12-23 LauncherState.TOGGLE_BAR crashed the launcher on every start.
     */
    @Test fun installingNeverInitializesLauncherClasses() {
        val installers = listOf(
            source("LauncherLandscapeLayout").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherLandscapeFolders").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherLandscapeDrag").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherLandscapeSwipe").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherLandscapeClock").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherLandscapeStatusBar").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherHomeRotation").substringAfter("fun install(loader").substringBefore("\n    }\n"),
        )
        for (text in installers) {
            assertTrue(text.contains("hook"))
            for (read in listOf(".get(null)", ".invoke(null", "getStatic", "callStatic", "Class.forName", "newInstance")) {
                assertFalse(read, text.contains(read))
            }
        }
        assertTrue(source("LauncherLandscapeLayout").contains("launcherLandscape() && call.argOrNull(0)?.let(::isEditState)"))
    }

    /** 리노, 12-23: icons inside folders are laid out exactly like in portrait, on the home screen and in the library. */
    @Test fun folderContentsAreNeverRearranged() {
        for (name in listOf("LauncherLandscapeFolders", "LauncherCategoryPanel", "LauncherCategoryPageHooker", "LauncherRotationRules")) {
            for (word in listOf("turnSlot", "turnCard", "turnPreview", "transX")) assertFalse("$name $word", source(name).contains(word))
        }
    }

    /** Library cards get their side gap from the measured page, also those bound before it was measured. */
    @Test fun libraryCardsAreSizedAgainOnceThePageIsMeasured() {
        val measured = source("LauncherCategoryPanel").substringAfter("cards = next").substringBefore("requestLayout")
        assertTrue(measured.contains("bindLandscapeCard(recycler.getChildAt(index))"))
    }

    /** Moving icons in landscape must never reach the launcher's own (portrait) positions. */
    @Test fun landscapeDragKeepsThePortraitArrangement() {
        val drag = source("LauncherLandscapeDrag")
        for (word in listOf("cellX", "cellY", "ModelWriter", "setIntField", "setObjectField")) assertFalse(word, drag.contains(word))
        assertTrue(source("LauncherLandscapeLayout").contains("\"canStartDrag\""))
    }
}
