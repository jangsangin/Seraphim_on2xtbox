package com.mi.onextbox.lsp

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.util.Collections
import java.util.WeakHashMap

/**
 * 가로 홈 화면의 폴더.
 * - 폴더 속 작은 아이콘도 홈 화면과 같은 방향으로 돌림: 세로 화면의 물리적 자리에 남고 그림만 바로 섬.
 *   터치 범위는 순정이 그린 자리에서 다시 계산하므로 따로 맞출 필요 없음.
 * - 연 폴더는 3열 4줄 대신 4열 3줄 (한 쪽에 들어가는 개수는 같음).
 */
internal object LauncherLandscapeFolders {
    private const val TAG = "ONextBox-Launcher"
    private const val LAYOUT_RULE = "com.android.launcher3.folder.OplusClippedFolderIconLayoutRule"
    private const val BIG_FOLDER = "com.android.launcher3.folder.big.BigFolderPreviewItemManager"
    private const val STACKED = "com.android.launcher3.folder.big.stacked.StackedDrawable"
    private const val PAGED_VIEW = "com.android.launcher3.folder.OplusFolderPagedView"
    private const val FOLDER = "com.android.launcher3.folder.OplusFolder"
    private const val DEVICE_PROFILE = "com.android.launcher3.DeviceProfile"

    /** 폴더 아이콘 → 마지막으로 미리보기를 맞춘 프로필. 회전할 때 한 번씩만 다시 계산. */
    private val refreshed = Collections.synchronizedMap(WeakHashMap<View, Int>())
    /** 4열 3줄로 바꿔 둔 격자 설정. 세로로 돌아오면 되돌림. */
    private val swapped = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())

    private fun landscape() = LauncherLandscapeLayout.launcherLandscape()

    fun install(loader: ClassLoader) {
        var count = 0
        fun hook(name: String, method: String, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null) {
            val type = ModernReflect.findClassIfExists(name, loader)
            val handles = type?.let { ModernHookBridge.hookAllMethods(it, method, HookInterceptor(before, after)) }.orEmpty()
            if (handles.isEmpty()) HookLog.w(TAG, "Landscape folders: ${name.substringAfterLast('.')}.$method not found")
            count += handles.size
        }
        hook(LAYOUT_RULE, "computePreviewItemDrawingParams", before = { call ->
            val params = call.argOrNull(2)
            if (params != null && landscape()) call.attachment = position(params)
        }, after = { call -> (call.attachment as? FloatArray)?.let { turnPreview(call, it) } })
        hook(BIG_FOLDER, "computeStackedPreviewItemDrawingParams", after = { call ->
            if (call.result == true && landscape()) turnStacked(call)
        })
        hook(PAGED_VIEW, "setupContentDimensions", before = { call -> syncOrganizer(call.thisObject) })
        ModernReflect.findClassIfExists(DEVICE_PROFILE, loader)?.let { type ->
            count += ModernHookBridge.hookAllConstructors(type, HookInterceptor(
                before = { call -> beforeProfile(call) },
                after = { call -> if (call.attachment == true) call.thisObject?.let(::tightenFolder) },
            )).size
        }
        ModernReflect.findClassIfExists(FOLDER, loader)?.let { type ->
            // r8 이 이름 뒤에 $1 을 붙이므로 앞부분으로 찾음.
            type.declaredMethods.filter { it.name.startsWith("centerAboutIcon") && it.parameterCount == 0 }.forEach { method ->
                ModernHookBridge.hookMethodFast(method, HookInterceptor(after = { call -> centerFolder(call.thisObject as? ViewGroup) }))
                count++
            }
        }
        HookLog.i(TAG, "Landscape folders: hooks ok ($count)")
    }

    // ── 폴더 속 작은 아이콘 ──

    private fun position(params: Any) = floatArrayOf(
        ModernReflect.getObjectField(params, "transX") as Float, ModernReflect.getObjectField(params, "transY") as Float,
    )

    private fun move(params: Any, dx: Float, dy: Float): FloatArray {
        val current = position(params)
        val next = floatArrayOf(current[0] + dx, current[1] + dy)
        ModernReflect.setObjectField(params, "transX", next[0])
        ModernReflect.setObjectField(params, "transY", next[1])
        return next
    }

    private fun float(target: Any, name: String) = ModernReflect.getObjectField(target, name) as Float

    private fun turnPreview(call: HookCall, old: FloatArray) {
        val rule = call.thisObject ?: return
        val params = call.argOrNull(2) ?: return
        val index = call.argOrNull(0) as? Int ?: return
        val total = call.argOrNull(1) as? Int ?: return
        if (index < 0 || ModernReflect.getObjectField(rule, "mIsRtl") == true) return
        val info = ModernReflect.getObjectField(rule, "mInfo") ?: return
        val columns = ModernReflect.callMethod(info, "getPreviewColumn") as Int
        val size = float(rule, "mBaselineIconSize")
        if (ModernReflect.callMethod(info, "hasExtendedGrids") != true) {
            val target = LauncherRotationRules.turnSlot(index, columns, columns) ?: return
            val step = size + 2 * float(rule, "mPreviewSubIconGap")
            move(params, (target.second - index % columns) * step, (target.first - index / columns) * step)
            return
        }
        val rows = ModernReflect.callMethod(info, "getPreviewRow") as Int
        val stepX = size + 2 * float(rule, "mPreviewSubIconGapX")
        val stepY = size + 2 * float(rule, "mPreviewSubIconGapY")
        val highlight = ModernReflect.callMethod(info, "isCurrentDisplayHighLightGrid") == true &&
            ModernReflect.getObjectField(rule, "mForbiddenHighLightGridRule") != true &&
            total <= (ModernReflect.callMethod(info, "getMaxPreviewIconWithStacked") as Int) - 3
        val slot = if (highlight) LauncherRotationRules.highlightSlot(index) else index
        // 2×2 로 크게 그린 첫 아이콘은 왼쪽 위에서 왼쪽 아래로 한 줄만 내려감.
        val target = if (highlight && index == 0) 1 to 0 else LauncherRotationRules.turnSlot(slot, columns, rows) ?: return
        val next = move(params, (target.second - slot % columns) * stepX, (target.first - slot / columns) * stepY)
        // 순정은 돌리기 전 자리와 비교해 다시 그릴지 정하므로, 돌린 자리로 다시 비교함.
        ModernReflect.setObjectField(params, "skipGetDrawable", next[0] != old[0] || next[1] != old[1])
    }

    /** 남은 앱을 모아 보여 주는 마지막 칸의 2×2 묶음. */
    private fun turnStacked(call: HookCall) {
        val index = call.argOrNull(0) as? Int ?: return
        val params = call.argOrNull(1) ?: return
        val icon = ModernReflect.getObjectField(call.thisObject ?: return, "mIcon") ?: return
        val rule = ModernReflect.getObjectField(icon, "mPreviewLayoutRule") ?: return
        if (ModernReflect.getObjectField(rule, "mIsRtl") == true) return
        val target = LauncherRotationRules.turnSlot(index, 2, 2) ?: return
        val step = float(rule, "mStackedBaselineSubIconRealSize") + 2 * float(rule, "mStackedPreviewSubIconGap")
        move(params, (target.second - index % 2) * step, (target.first - index / 2) * step)
    }

    /** 회전한 뒤 폴더 미리보기를 새 방향으로 한 번 다시 계산. */
    fun refresh(content: ViewGroup, folderIcon: Class<*>?) {
        if (folderIcon == null) return
        val turned = LauncherLandscapeLayout.landscape(content)
        for (index in 0 until content.childCount) {
            val folder = content.getChildAt(index)
            if (!folderIcon.isInstance(folder) || folder.width <= 0 && !turned) continue
            if (!turned && !refreshed.containsKey(folder)) continue
            val profile = runCatching {
                ModernReflect.callMethod(ModernReflect.getObjectField(folder, "mActivity"), "getDeviceProfile")
            }.getOrNull()
            val stamp = System.identityHashCode(profile) * 2 + if (turned) 1 else 0
            if (refreshed[folder] == stamp) continue
            refreshed[folder] = stamp
            folder.post {
                runCatching { recompute(folder) }.onFailure { HookLog.w(TAG, "Landscape folders: preview refresh failed", it) }
            }
        }
    }

    private fun recompute(folder: View) {
        val manager = ModernReflect.getObjectField(folder, "mPreviewItemManager") ?: return
        // 묶음 칸은 그림 안에 자리를 품고 있으므로 비워야 새로 만들어짐.
        (ModernReflect.getObjectField(manager, "mCurrentPageParams") as? List<*>)?.filterNotNull()?.forEach { params ->
            if (ModernReflect.getObjectField(params, "drawable")?.javaClass?.name == STACKED) {
                ModernReflect.setObjectField(params, "drawable", null)
            }
        }
        ModernReflect.callMethod(manager, "forceRecomputePreviewDrawingParams")
        folder.invalidate()
        LauncherLandscapeLayout.logOnce("folder:${folder.width}x${folder.height}:${landscape()}",
            "Landscape folders: preview recomputed ${folder.width}x${folder.height}, landscape=${landscape()}")
    }

    // ── 연 폴더 ──

    /** [wide] 에 맞춰 폴더 격자를 4×3 / 3×4 로 맞춤. 세로보다 가로가 이미 넓은 격자는 그대로 둠. */
    fun applyGrid(grid: Any, wide: Boolean) {
        val columns = ModernReflect.getIntField(grid, "numFolderColumns")
        val rows = ModernReflect.getIntField(grid, "numFolderRows")
        val change = if (wide) columns < rows else swapped.containsKey(grid) && columns > rows
        if (change) {
            ModernReflect.setIntField(grid, "numFolderColumns", rows)
            ModernReflect.setIntField(grid, "numFolderRows", columns)
        }
        if (!wide) swapped.remove(grid) else if (change) swapped[grid] = true
    }

    private fun syncOrganizer(pagedView: Any?) {
        val view = pagedView as? View ?: return
        val organizer = ModernReflect.getObjectField(view, "mOrganizer") ?: return
        val columns = ModernReflect.getIntField(organizer, "mMaxCountX")
        val rows = ModernReflect.getIntField(organizer, "mMaxCountY")
        val turned = LauncherLandscapeLayout.landscape(view)
        val change = if (turned) columns < rows else swapped.containsKey(organizer) && columns > rows
        if (change) {
            ModernReflect.setIntField(organizer, "mMaxCountX", rows)
            ModernReflect.setIntField(organizer, "mMaxCountY", columns)
        }
        if (!turned) swapped.remove(organizer) else if (change) swapped[organizer] = true
    }

    /** 프로필 계산은 폴더 줄 수로 폴더 칸 크기를 정하므로, 만드는 동안만 그 방향의 격자를 넣어 줌. */
    private fun beforeProfile(call: HookCall) {
        if (!LauncherLandscapeLayout.enabled()) return
        val grid = call.args.firstOrNull { it != null && hasField(it, "numFolderColumns") } ?: return
        val bounds = call.args.firstNotNullOfOrNull(::largestRect) ?: return
        val wide = bounds.width() > bounds.height()
        val columns = ModernReflect.getIntField(grid, "numFolderColumns")
        val rows = ModernReflect.getIntField(grid, "numFolderRows")
        val change = if (wide) columns < rows else swapped.containsKey(grid) && columns > rows
        call.attachment = wide
        if (!change) return
        ModernReflect.setIntField(grid, "numFolderColumns", rows)
        ModernReflect.setIntField(grid, "numFolderRows", columns)
        call.onExit {
            ModernReflect.setIntField(grid, "numFolderColumns", columns)
            ModernReflect.setIntField(grid, "numFolderRows", rows)
        }
    }

    private fun hasField(target: Any, name: String) = generateSequence<Class<*>>(target.javaClass) { it.superclass }
        .any { type -> type.declaredFields.any { it.name == name } }

    /** 창 크기 정보(이름이 바뀌는 클래스)에서 창 전체 사각형. */
    private fun largestRect(target: Any?): Rect? {
        if (target == null || target is Context || target.javaClass.name.startsWith("java.")) return null
        val fields = target.javaClass.declaredFields.filter { it.type == Rect::class.java }
        if (fields.size != 2) return null
        return fields.mapNotNull { it.isAccessible = true; it.get(target) as? Rect }.maxByOrNull { it.width().toLong() * it.height() }
    }

    /** 가로 폴더의 칸 너비는 화면 폭을 다 써서 아이콘 사이가 너무 벌어짐 → 칸 높이에 맞춰 모음. */
    private fun tightenFolder(profile: Any) {
        val folder = ModernReflect.getObjectField(profile, "mFolderParam") ?: return
        val width = runCatching { ModernReflect.getIntField(folder, "l") }.getOrNull() ?: return
        val height = runCatching { ModernReflect.getIntField(folder, "m") }.getOrNull() ?: return
        val wanted = height * 11 / 10
        // 이름이 바뀐 필드라 값으로 한 번 더 확인: 넓은 화면의 칸 너비는 높이보다 확실히 큼.
        if (height !in 100..600 || width !in wanted..1200) return
        ModernReflect.setIntField(folder, "l", wanted)
        LauncherLandscapeLayout.logOnce("folderCell:$width:$height", "Landscape folders: open folder cell ${width}x$height -> ${wanted}x$height")
    }

    private fun centerFolder(folder: ViewGroup?) {
        if (folder == null || !LauncherLandscapeLayout.landscape(folder)) return
        if (folder.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        val lp = folder.layoutParams as? FrameLayout.LayoutParams ?: return
        val root = folder.rootView
        val height = root.height.takeIf { it > 0 && root !== folder } ?: folder.resources.displayMetrics.heightPixels
        if (lp.height <= 0) return
        val top = ((height - lp.height) / 2).coerceAtLeast(0)
        ModernReflect.setIntField(lp, "y", top)
        LauncherLandscapeLayout.logOnce("folderOpen:${lp.width}x${lp.height}",
            "Landscape folders: open folder ${lp.width}x${lp.height} at top=$top of $height")
    }
}
