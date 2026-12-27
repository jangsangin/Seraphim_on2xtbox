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
            source("LauncherLandscapeCategories").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherLandscapeLetters").substringAfter("fun install(loader").substringBefore("\n    }\n"),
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

    /**
     * 12-27: an APK installed while the launcher ran was rejected ("Missing 1: c38.onControllerInterceptTouchEvent"),
     * all launcher features went off and the landscape home fell back to the stock layout. Hooks added after the
     * installation must be taken over from the previous module while installing.
     */
    @Test fun hooksAddedLaterSurviveAModuleUpdate() {
        val layout = source("LauncherLandscapeLayout")
        val install = layout.substringAfter("fun install(loader").substringBefore("\n    }\n")
        assertTrue(install.contains("restorePinch()"))
        val restore = layout.substringAfter("private fun restorePinch").substringBefore("\n    }\n")
        assertTrue(restore.contains("matchingPreviousTargets { it.name == PINCH_METHOD }"))
        assertTrue(restore.contains("filter(::isPinchController).forEach(::hookPinch)"))
        assertTrue(source("LauncherHooker").substringAfter("fun hook(classLoader").substringBefore("\n    }\n")
            .contains("LauncherSearchEntryGuard.restore(classLoader)"))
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

    /** 리노, 12-26: eight suggestions a row and folders sized for four icons in the native drawer; the file was once left uninstalled. */
    @Test fun nativeCategoriesAreInstalledAndLeaveTheLibraryPageAlone() {
        val folders = source("LauncherLandscapeFolders")
        assertTrue(folders.contains("LauncherLandscapeCategories.install(loader)"))
        assertTrue(folders.contains("LauncherLandscapeCategories.watch(dragLayer)"))
        val categories = source("LauncherLandscapeCategories")
        assertTrue(categories.contains("!LauncherCategoryPageHooker.isLibraryStore("))
        for (part in listOf("private fun widen", "private fun fullWidthSuggestion", "private fun fitBound", "private fun sync")) {
            assertTrue(part, categories.substringAfter(part).substringBefore("\n    }\n").contains("ownsAdapter(adapter)"))
        }
    }

    /** Numbers from the phone's log and screenshot of 12-26: list 2772 with 56 at both ends, folder 580 as in portrait. */
    @Test fun foldersKeepTheirPortraitWidth() {
        val columns = LauncherLandscapeCategories.columns(1272, 2772, 112)
        assertEquals(4, columns)
        val margin = LauncherLandscapeCategories.cardMargin(2772, 112, 580, columns)
        assertEquals(42, margin)
        assertEquals(581, (2772 - 112) / columns - 2 * margin)
        // Eight 235 px icon cells still fit in the suggestion card (inner padding 26, inset 56).
        assertTrue(2772 - 112 - 2 * margin - 56 - 2 * 26 > 235 * LauncherLandscapeCategories.SUGGESTIONS)
        // The size decides the number: a shorter screen gets fewer folders, never narrower ones.
        assertEquals(3, LauncherLandscapeCategories.columns(1080, 1920, 96))
        assertEquals(0, LauncherLandscapeCategories.cardMargin(0, 112, 580, 4))
    }

    /**
     * 리노, 12-26: an opening library folder looked different from time to time. The native animation measures the icons
     * before the first frame, so they must be in their landscape places by then, not only before drawing.
     */
    @Test fun libraryFolderIsArrangedBeforeItsOpeningIsMeasured() {
        val folders = source("LauncherLandscapeFolders")
        assertTrue(folders.contains(
            "hook(LIBRARY_ANIMATION, \"showCategoryAnimation\", before = { call -> arrangeBeforeOpening(call.thisObject) })"))
        val opening = folders.substringAfter("private fun arrangeBeforeOpening").substringBefore("\n    }\n")
        assertTrue(opening.contains("!landscape()"))
        assertTrue(opening.contains("\"mIsOpening\""))
        // Both passes share one record, or the second one would move the folder again while it opens.
        assertTrue(opening.contains("arrange(folder, originalOf(folder))"))
        assertTrue(folders.substringAfter("fun arrangeLibraryFolders").substringBefore("\n    }\n").contains("originalOf(folder)"))
    }

    /** 리노, 12-26: the space above the tabs equals the space below the search bar (84 px), so everything moves up 91 px. */
    @Test fun drawerContentMovesUpToMatchTheSearchBar() {
        val tabTop = 140 + (182 - 112) / 2
        assertEquals(63 + 21, tabTop - LauncherLandscapeCategories.raiseBy(140, 182, 112, 63, 21))
        assertEquals(0, LauncherLandscapeCategories.raiseBy(20, 112, 112, 63, 21))
        // Only once the drawer in front is known to be the native one.
        val sync = source("LauncherLandscapeCategories").substringAfter("private fun sync")
        assertTrue(sync.indexOf("ownsAdapter(adapter)") < sync.indexOf("raise(apps, now)"))
    }

    /** 리노, 12-26: scrubbing the letters in landscape showed no icons; the native sizes follow the long side there. */
    @Test fun lettersKeepTheirIconsOnTheLandscapeScreen() {
        assertTrue(source("LauncherLandscapeFolders").contains("LauncherLandscapeLetters.install(loader)"))
        val scale = 1272 / 360f
        val row = 84 * scale
        for (letter in 100..1150 step 10) for (rows in 1..3) {
            val top = LauncherLandscapeLetters.firstRow(letter.toFloat(), rows, row, 1272f, scale)
            assertTrue("title of $letter/$rows", top - 56 * scale >= 40)
            assertTrue("last row of $letter/$rows", top + rows * row <= 1272 - 40 * scale + 0.5f)
        }
        // In the middle of the screen the row stays beside the letter, exactly as in portrait.
        assertEquals(700 - 69 * scale, LauncherLandscapeLetters.firstRow(700f, 1, row, 1272f, scale), 0.5f)
        // More rows than fit start at the top and scroll.
        assertEquals(68 * scale, LauncherLandscapeLetters.firstRow(700f, 6, row, 1272f, scale), 0.5f)
        // Same distance to the right edge as in portrait.
        assertEquals(1272 - 295 * scale, 2772 - LauncherLandscapeLetters.titleLeft(2772, scale), 0.5f)
    }
}
