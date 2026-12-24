package com.mi.onextbox.lsp

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import com.mi.onextbox.lsp.compat.ModernReflect

/**
 * 가로에서 하단 바에 넣기, 빼기, 순서 바꾸기.
 *
 * 하단 바에 무엇이 있는지는 세로와 함께 쓰는 값이라, 순정 옮기기처럼 런처의 저장 함수로 저장함.
 * 홈 페이지 안에서만 옮길 때는 쓰지 않음 (그때 세로 배치는 그대로).
 */
internal object LauncherLandscapeDock {
    private const val DESKTOP = -100
    private const val HOTSEAT = -101

    /** 순정이 폰에서 허용하는 하단 바 아이콘 수. */
    fun capacity(hotseat: View): Int =
        runCatching { ModernReflect.callMethod(hotseat, "getCountX") as Int }.getOrDefault(4).coerceIn(1, 5)

    private fun parentLayout(view: View): ViewGroup? = view.parent?.parent as? ViewGroup

    private fun add(launcher: Activity, view: View, container: Int, screen: Int, x: Int, y: Int) {
        val workspace = requireNotNull(ModernReflect.callMethod(launcher, "getWorkspace"))
        // 인터페이스에 들어 있는 기본 함수라 상속까지 찾음.
        val method = workspace.javaClass.methods.first { it.name == "addInScreen" && it.parameterCount == 7 }
        method.isAccessible = true
        check(method.invoke(workspace, view, container, screen, x, y, 1, 1) == true) { "addInScreen refused $container/$screen $x,$y" }
    }

    private fun write(launcher: Activity, view: View, container: Int, screen: Int, x: Int, y: Int) {
        val writer = ModernReflect.callMethod(launcher, "getModelWriter")
        ModernReflect.callMethod(writer, "modifyItemInDatabase", view.tag, container, screen, x, y, 1, 1)
    }

    /** [order] 순서대로 하단 바 칸 번호를 다시 매김. 바뀐 항목만 저장. */
    private fun number(launcher: Activity, hotseat: View, order: List<View?>) {
        val changed = order.withIndex().mapNotNull { (index, view) ->
            val tag = view?.tag ?: return@mapNotNull null
            if (ModernReflect.callMethod(tag, "getCellX") == index && LauncherLandscapeLayout.dockIndex(view) == index) null else view to index
        }
        for ((view, _) in changed) ModernReflect.callMethod(hotseat, "markCellsAsUnoccupiedForView", view)
        for ((view, index) in changed) {
            val lp = view.layoutParams
            ModernReflect.callMethod(lp, "setAllCellAndSpan", index, 0, 1, 1)
            ModernReflect.callMethod(lp, "setTmpCellXY", index, 0)
            write(launcher, view, HOTSEAT, index, index, 0)
        }
        for ((view, _) in changed) ModernReflect.callMethod(hotseat, "markCellsAsOccupiedForView", view)
    }

    /** 순정 하단 바가 따로 들고 있는 목록을 저장된 값에서 다시 만들게 함. */
    private fun sync(hotseat: View) {
        hotseat.requestLayout()
        hotseat.postDelayed({
            runCatching { ModernReflect.callMethod(ModernReflect.getObjectField(hotseat, "mViewModel"), "onDokcerItemChang") }
                .onFailure { HookLog.w("ONextBox-Launcher", "Landscape dock: stock list was not refreshed", it) }
        }, 200)
    }

    fun reorder(launcher: Activity, hotseat: View, order: List<View>) {
        number(launcher, hotseat, order)
        sync(hotseat)
    }

    /** 홈 항목 [view] 를 하단 바의 [index] 번째로. [others] 는 지금 하단 바에 있는 항목. */
    fun insert(launcher: Activity, hotseat: View, view: View, others: List<View>, index: Int) {
        val page = requireNotNull(parentLayout(view))
        number(launcher, hotseat, others.toMutableList<View?>().apply { add(index, null) })
        ModernReflect.callMethod(page, "removeView", view)
        add(launcher, view, HOTSEAT, index, index, 0)
        write(launcher, view, HOTSEAT, index, index, 0)
        sync(hotseat)
    }

    /** 하단 바 항목 [view] 를 홈 페이지 [screen] 의 세로 칸 ([x], [y]) 로. [others] 는 남는 항목. */
    fun takeOut(launcher: Activity, hotseat: View, view: View, others: List<View>, screen: Int, x: Int, y: Int) {
        ModernReflect.callMethod(hotseat, "removeView", view)
        add(launcher, view, DESKTOP, screen, x, y)
        write(launcher, view, DESKTOP, screen, x, y)
        number(launcher, hotseat, others)
        sync(hotseat)
    }
}
