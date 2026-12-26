package com.mi.onextbox.lsp

import android.graphics.Rect
import android.view.View
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * 가로모드 순정 앱 보관함에서 오른쪽 글자 목록(A~Z, 가나다)을 훑을 때 나오는 글자와 아이콘 (런처 17.6.5 기준).
 * 순정은 모든 크기를 "화면 너비 / 360" 으로 정하므로 가로에서는 2배 넘게 커져 아이콘이 화면 밖으로 나감.
 * 크기는 세로와 같게(짧은 변 기준) 하고, 자리는 가로 화면의 오른쪽 끝과 낮은 높이에 맞춤.
 */
internal object LauncherLandscapeLetters {
    private const val TAG = "ONextBox-Launcher"
    private const val CLUSTER = "com.android.launcher3.allapps.cluster."

    // 순정 값 (너비 360 기준 단위).
    private const val DESIGN_WIDTH = 360f
    private const val TITLE_LEFT = 295f
    private const val TITLE_WIDTH = 37f
    private const val TITLE_HEIGHT = 42f
    /** 아이콘 첫 줄에서 글자 윗부분까지. */
    private const val TITLE_ABOVE = 56f
    private const val ROW_ABOVE_LETTER = 15f
    /** 세로에서 글자가 올라갈 수 있는 가장 위. */
    private const val PORTRAIT_TOP = 120f
    /** 가로는 높이가 낮으므로 위아래를 더 씀. 리노 폰에서 아이콘 3줄이 스크롤 없이 들어감. */
    private const val LANDSCAPE_TOP = 12f
    private const val LANDSCAPE_BOTTOM = 40f

    private class Fields(private val type: Class<*>) {
        private fun field(name: String): Field = type.getDeclaredField(name).apply { isAccessible = true }
        val width = field("mLayoutWidthPx")
        val offset = field("mOffsetY")
        val section = field("mSectionRect")
        val rows = field("mRawCount")
        val rowHeight = field("mItemHeight")
        val rtl = field("mIsRtl")
    }

    private var dataClass: Class<*>? = null
    private val fields by lazy { Fields(requireNotNull(dataClass)) }

    private fun landscape() = LauncherLandscapeLayout.launcherLandscape()

    fun install(loader: ClassLoader) {
        val data = ModernReflect.findClass(CLUSTER + "ClusterLayoutData", loader)
        val layout = ModernReflect.findClass(CLUSTER + "OplusClusterLayout", loader)
        val icons = ModernReflect.findClass(CLUSTER + "OplusClusterIconLayout", loader)
        dataClass = data
        var count = 0
        fun hook(type: Class<*>, method: String, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null) {
            val handles = ModernHookBridge.hookAllMethods(type, method, HookInterceptor(before, after))
            if (handles.isEmpty()) HookLog.w(TAG, "Landscape letters: ${type.simpleName}.$method not found")
            count += handles.size
        }
        // 이 너비는 크기 계산에만 쓰이므로, 짧은 변을 넘기면 모든 크기가 세로와 같아짐.
        hook(data, "setLayoutParam", before = { call -> usePortraitSizes(call) })
        hook(layout, "onLayout", before = { call -> place(call) })
        // 위쪽 흐림과 자동 스크롤 구역은 세로의 글자 자리에 맞춰져 있으므로 같은 만큼 올림.
        hook(data, "getTopMaskHeight", after = { call -> raiseTop(call) })
        hook(data, "getTopAutoScrollArea", after = { call -> raiseTop(call) })
        // 위 함수들은 짧아서, 부르는 쪽에 합쳐져 있으면 훅이 불리지 않음.
        val callers = layout.declaredMethods.filter { it.name == "onMeasure" } +
            icons.declaredMethods.filter { it.name == "dispatchDraw" || it.name == "requestChildFocus" || isLetterTouch(it, icons) }
        callers.forEach { method ->
            runCatching { ModernHookRuntime.requireModule().deoptimize(method) }
                .onFailure { HookLog.w(TAG, "Landscape letters: ${method.name} not deoptimized", it) }
        }
        HookLog.i(TAG, "Landscape letters: hooks ok ($count, ${callers.size} callers)")
    }

    /** 글자 목록에서 손가락이 움직일 때 불리는 함수. 이름이 난독화되어 모양으로 찾음. */
    private fun isLetterTouch(method: Method, icons: Class<*>): Boolean = method.parameterTypes.contentEquals(
        arrayOf(icons, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType))

    /** 아이콘 첫 줄의 위치: 고른 글자 옆에 두되, 큰 글자부터 마지막 줄까지 화면 안에 들어오게 함. 넘치면 위에서부터 보여 줌. */
    fun firstRow(letterMiddle: Float, rows: Int, rowHeight: Float, height: Float, scale: Float): Float =
        (letterMiddle - (rowHeight - ROW_ABOVE_LETTER * scale))
            .coerceAtMost(height - LANDSCAPE_BOTTOM * scale - rows * rowHeight)
            .coerceAtLeast((LANDSCAPE_TOP + TITLE_ABOVE) * scale)

    /** 큰 글자의 왼쪽: 오른쪽 끝에서의 거리를 세로와 같게 함. 아이콘은 이 글자의 오른쪽에 맞춰짐. */
    fun titleLeft(width: Int, scale: Float): Float = width - (DESIGN_WIDTH - TITLE_LEFT) * scale

    private fun usePortraitSizes(call: HookCall) {
        val width = call[0] as? Float ?: return
        val height = call[1] as? Float ?: return
        if (width <= height || !landscape()) return
        call[0] = height
        LauncherLandscapeLayout.logOnce("letterSizes:$width:$height", "Landscape letters: sizes from $height instead of $width")
    }

    private fun place(call: HookCall) {
        if (!landscape()) return
        runCatching {
            val layout = call.thisObject as? View ?: return
            val section = fields.section.get(null) as? Rect ?: return
            // 이 화면의 크기를 아직 세로 기준으로 정하지 않았으면 순정 그대로 둠.
            val base = fields.width.getFloat(null)
            if (base <= 0f || base >= layout.width) return
            val scale = base / DESIGN_WIDTH
            val rows = fields.rows.getInt(null)
            val middle = ModernReflect.callMethod(layout, "getSectionMid") as Float
            val top = firstRow(middle, rows, fields.rowHeight.getFloat(null), layout.height.toFloat(), scale)
            fields.offset.setFloat(null, top)
            section.top = (top - TITLE_ABOVE * scale).toInt()
            section.bottom = (top - (TITLE_ABOVE - TITLE_HEIGHT) * scale).toInt()
            if (!fields.rtl.getBoolean(null)) {
                val left = titleLeft(layout.width, scale)
                section.left = left.toInt()
                section.right = (left + TITLE_WIDTH * scale).toInt()
            }
            LauncherLandscapeLayout.logOnce("letterPlace:$rows:${middle.toInt()}",
                "Landscape letters: screen ${layout.width}x${layout.height}, letter at $middle, rows $rows, first row $top, title $section")
        }.onFailure { HookLog.w(TAG, "Landscape letters: left as is", it) }
    }

    private fun raiseTop(call: HookCall) {
        val value = call.result as? Float ?: return
        if (!landscape()) return
        runCatching {
            call.result = value - (PORTRAIT_TOP - LANDSCAPE_TOP) * fields.width.getFloat(null) / DESIGN_WIDTH
        }.onFailure { HookLog.w(TAG, "Landscape letters: top edge left as is", it) }
    }
}
