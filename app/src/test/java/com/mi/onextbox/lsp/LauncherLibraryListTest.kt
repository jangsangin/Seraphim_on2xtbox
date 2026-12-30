package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 앱 보관함 목록이 스크롤 중 한 줄 순간이동하던 문제 (3835.mp4). */
class LauncherLibraryListTest {
    private fun source(name: String): String = sequenceOf("app/src/main/java", "src/main/java")
        .map { File(it, "com/mi/onextbox/lsp/$name") }.first(File::isFile).readText()

    @Test
    fun onlyARowEndingExactlyOnThePaddingIsPulledDown() {
        val row = 661
        val padding = 330
        val pulled = (0..row).filter { LauncherCategoryPageRules.anchorSnaps(padding - it, padding - it + row, padding) }
        assertEquals(listOf(row), pulled)
    }

    @Test
    fun theRowBelowStartsAtItsFirstItem() {
        // 3,4 는 바로 아래 줄, 5,6 은 그다음 줄. 2 는 고른 항목(1)과 같은 줄.
        val positions = listOf(2, 4, 3, 5, 6)
        val tops = listOf(-331, 330, 330, 991, 991)
        assertEquals(2, LauncherCategoryPageRules.rowBelow(1, 330, positions, tops))
        assertEquals(-1, LauncherCategoryPageRules.rowBelow(6, 1652, positions, tops))
    }

    @Test
    fun paddingAndUpdatesWaitForTheScroll() {
        val panel = source("LauncherCategoryPanel.kt").substringAfter("private fun applyFullLayout(")
        assertTrue(panel.indexOf("owner?.defer(\"padding\")") in 0 until panel.indexOf("view.setPadding(view.paddingLeft, topPadding"))
        val hook = source("LauncherCategoryPageHooker.kt")
        assertTrue(hook.contains("defer(\"native padding\")"))
        assertTrue(hook.contains("defer(\"app update\")"))
        val list = source("LauncherLibraryList.kt")
        assertTrue(list.substringAfter("private fun flush(").substringBefore("fun onFrame").contains("scrollState != 0) return"))
    }

    @Test
    fun logsStayInTheModuleLog() {
        val list = source("LauncherLibraryList.kt")
        for (text in listOf("top padding", "layout moved=", "jump prevented", "request=")) assertTrue(text, list.contains(text))
        assertFalse(list.contains("android.util.Log"))
    }
}
