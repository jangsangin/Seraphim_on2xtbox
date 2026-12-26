package com.mi.onextbox.lsp

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.util.Collections
import java.util.WeakHashMap

/**
 * 가로 홈 화면의 폴더.
 * - 폴더 상자, 이름, 속 아이콘의 크기와 순서는 세로와 똑같음(리노 요청). 순정은 가로에서 화면 높이로 칸 높이를 줄여
 *   속 아이콘이 작아지고 이름이 사라지므로, 프로필과 크기 계산에 세로 칸 크기를 넣어 줌.
 * - 연 폴더는 3열 4줄 대신 4열 3줄 (한 쪽에 들어가는 개수와 읽는 순서는 같음). 3줄이 모두 화면에 들어가게 칸 높이를 조금 줄임.
 */
internal object LauncherLandscapeFolders {
    private const val TAG = "ONextBox-Launcher"
    private const val STACKED = "com.android.launcher3.folder.big.stacked.StackedDrawable"
    private const val PAGED_VIEW = "com.android.launcher3.folder.OplusFolderPagedView"
    private const val FOLDER = "com.android.launcher3.folder.OplusFolder"
    private const val SIZE_CONFIG = "com.android.launcher3.folder.big.SizeSpacingConfig"
    private const val LIBRARY_FOLDER = "com.android.launcher3.allapps.categoryfolder.CategoryFolder"
    private const val LIBRARY_ANIMATION = "com.android.launcher3.allapps.categoryfolder.CategoryFolderManager"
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
        hook(PAGED_VIEW, "setupContentDimensions", before = { call -> syncOrganizer(call.thisObject) })
        ModernReflect.findClassIfExists(DEVICE_PROFILE, loader)?.let { type ->
            count += ModernHookBridge.hookAllConstructors(type, HookInterceptor(
                before = { call -> beforeProfile(call) },
                after = { call ->
                    if (call.attachment == true) call.thisObject?.let {
                        tightenFolder(it)
                        portraitCell(ModernReflect.getObjectField(it, "mCellLayoutParam"))
                    }
                },
            )).size
            // 칸 높이를 화면 높이로 자르는 순정 계산 (이름이 바뀌는 클래스라 인자 모양으로 찾음).
            type.getDeclaredField("mCellLayoutParam").type.declaredMethods.filter {
                it.returnType == Void.TYPE && it.parameterCount == 2 && it.parameterTypes.none { p -> p.isPrimitive || p.name.startsWith("android.") }
            }.forEach { method ->
                ModernHookBridge.hookMethodFast(method, HookInterceptor(after = { call -> portraitCell(call.thisObject) }))
                count++
            }
            hook(DEVICE_PROFILE, "updateAreaWidgetConfigIfNeed", before = { call ->
                // (칸 너비, 칸 높이, 줄, 열, 강제)
                val home = if (call.argCount == 5) portraitHome() else null
                // 하단 바나 연 폴더의 칸으로 바뀌지 않게 줄과 열도 홈 화면 값으로 고정.
                if (home != null) {
                    call[0] = home.cellWidth
                    call[1] = home.cellHeight
                    call[2] = home.rows
                    call[3] = home.columns
                }
            })
        }
        ModernReflect.findClassIfExists(SIZE_CONFIG, loader)?.let { type ->
            count += ModernHookBridge.hookAllConstructors(type, HookInterceptor(before = { call ->
                // (…, 칸 너비, 칸 높이, 아이콘, 설정, 줄, 열, …)
                val home = if (call.argCount == 9) portraitHome() else null
                if (home != null && call[2] is Float && call[3] is Float && call[6] == home.rows && call[7] == home.columns) {
                    call[2] = home.cellWidth.toFloat()
                    call[3] = home.cellHeight.toFloat()
                }
            })).size
        }
        ModernReflect.findClassIfExists(FOLDER, loader)?.let { type ->
            // r8 이 이름 뒤에 $1 을 붙이므로 앞부분으로 찾음.
            type.declaredMethods.filter { it.name.startsWith("centerAboutIcon") && it.parameterCount == 0 }.forEach { method ->
                ModernHookBridge.hookMethodFast(method, HookInterceptor(after = { call -> centerFolder(call.thisObject as? ViewGroup) }))
                count++
            }
            hook(FOLDER, "getContentAreaHeight", after = { call -> fitFolder(call) })
        }
        hook(LIBRARY_ANIMATION, "showCategoryAnimation", before = { call -> arrangeBeforeOpening(call.thisObject) })
        HookLog.i(TAG, "Landscape folders: hooks ok ($count)")
        runCatching { LauncherLandscapeCategories.install(loader) }
            .onFailure { HookLog.w(TAG, "Landscape categories: unavailable", it) }
        runCatching { LauncherLandscapeLetters.install(loader) }
            .onFailure { HookLog.w(TAG, "Landscape letters: unavailable", it) }
    }

    // ── 폴더 상자와 속 아이콘을 세로 크기로 ──

    /** 지금 가로 화면 프로필을 만드는 중인지. 처음 만들 때는 아직 화면 방향을 물어볼 수 없음. */
    private val building = ThreadLocal<Boolean>()

    private fun portraitHome(): LauncherRotationRules.Home? {
        if (!(building.get() ?: landscape())) return null
        return LauncherLandscapeLayout.portraitHome()
    }

    /** CellLayoutParam: e = 칸 너비, f = 칸 높이, g = 화면 높이로 정한 칸 높이 한도. 값이 맞을 때만 바꿈. */
    private fun portraitCell(cell: Any?) {
        if (cell == null) return
        val home = portraitHome() ?: return
        runCatching {
            val width = ModernReflect.getIntField(cell, "e")
            val height = ModernReflect.getIntField(cell, "f")
            val cap = ModernReflect.getIntField(cell, "g")
            if (kotlin.math.abs(width - home.cellWidth) > home.cellWidth / 10 || height > cap || height !in 1..home.cellHeight) {
                LauncherLandscapeLayout.logOnce("cell:$width:$height:$cap",
                    "Landscape folders: cell $width x $height (cap $cap) left as is, portrait ${home.cellWidth}x${home.cellHeight}")
                return
            }
            if (cap == home.cellHeight && height == home.cellHeight) return
            ModernReflect.setIntField(cell, "g", home.cellHeight)
            ModernReflect.setIntField(cell, "f", home.cellHeight)
            LauncherLandscapeLayout.logOnce("cell:$width:$height:$cap",
                "Landscape folders: home cell ${width}x$height -> ${width}x${home.cellHeight} (as in portrait)")
        }.onFailure { HookLog.w(TAG, "Landscape folders: cell size unavailable", it) }
    }

    /** 회전한 뒤 폴더 미리보기를 새 프로필로 한 번 다시 계산. */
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

    // ── 앱 보관함의 연 폴더: 홈 폴더처럼 가운데에 4열로 모음 ──

    private val watched = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    /** 연 폴더 → 되돌릴 값. 애니메이션 시작과 그리기 직전이 같은 값을 써야 함. */
    private val originals = Collections.synchronizedMap(WeakHashMap<View, Original>())

    private fun originalOf(folder: View) = originals.getOrPut(folder) { Original() }

    /**
     * 순정은 목록 배치가 끝나자마자(그리기 전) 아이콘마다 카드까지의 거리를 재서 여는 애니메이션을 시작함.
     * 그때 아이콘이 아직 화면 폭 전체의 4열에 있으면, 그린 뒤 가운데로 모을 때 출발점이 어긋나 좌우가 뒤바뀌어 날아감.
     * 닫히는 중에 다시 열면 이미 모아져 있어 멀쩡하므로 열 때마다 달라 보였음 → 재기 전에 먼저 모음.
     */
    private fun arrangeBeforeOpening(animation: Any?) {
        if (animation == null || !landscape()) return
        runCatching {
            if (ModernReflect.getObjectField(animation, "mIsOpening") != true) return
            val folder = ModernReflect.getObjectField(animation, "mFolder") as? ViewGroup ?: return
            val moved = arrange(folder, originalOf(folder))
            HookLog.i(TAG, "Landscape folders: library folder arranged before opening, moved=$moved")
        }.onFailure { HookLog.w(TAG, "Landscape folders: library folder opens from the stock places", it) }
    }

    fun arrangeLibraryFolders(dragLayer: ViewGroup) {
        LauncherLandscapeCategories.watch(dragLayer)
        watchCategories(dragLayer)
        for (index in 0 until dragLayer.childCount) {
            val folder = dragLayer.getChildAt(index) as? ViewGroup ?: continue
            if (folder.javaClass.name != LIBRARY_FOLDER) continue
            if (watched.put(folder, true) != null) continue
            val original = originalOf(folder)
            folder.viewTreeObserver.addOnPreDrawListener {
                if (folder.isAttachedToWindow) runCatching {
                    if (landscape()) arrange(folder, original) else restore(folder, original)
                }.onFailure { HookLog.w(TAG, "Landscape folders: library folder left as is", it) }
                else {
                    original.top = null
                    original.key = null
                }
                true
            }
        }
    }

    // ── 런처 앱 보관함의 카테고리: 구조 기록 (4열 배치를 만들기 위한 확인용) ──

    private fun watchCategories(dragLayer: ViewGroup) {
        if (watched.put(dragLayer, true) != null) return
        var done = false
        dragLayer.viewTreeObserver.addOnPreDrawListener {
            if (!done && landscape()) runCatching { done = logCategories() }.onFailure {
                done = true
                HookLog.w(TAG, "Landscape categories: structure unavailable", it)
            }
            true
        }
    }

    /** 카테고리 목록이 화면에 보이면 한 번 기록하고 true. */
    private fun logCategories(): Boolean {
        val apps = ModernReflect.callMethod(LauncherLandscapeLayout.launcher(), "getAppsView") as? View ?: return false
        val list = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup ?: return false
        if (!list.isShown || list.childCount < 2 || list.width <= 0) return false
        val manager = ModernReflect.callMethod(list, "getLayoutManager")
        val span = runCatching { ModernReflect.callMethod(manager, "getSpanCount") }.getOrNull()
        val lookup = runCatching { ModernReflect.callMethod(manager, "getSpanSizeLookup") }.getOrNull()
        val items = runCatching {
            ModernReflect.callMethod(ModernReflect.callMethod(apps, "getAppsForCategory"), "getCategoryAdapterItems") as List<*>
        }.getOrDefault(emptyList<Any>())
        fun tree(view: View, depth: Int): String {
            val own = "${view.javaClass.name.substringAfterLast('.')}[${view.left},${view.top},${view.width}x${view.height}]" +
                "v${view.visibility}"
            if (view !is ViewGroup || depth > 5 || isIcon(view)) return own
            return own + (0 until minOf(view.childCount, 10)).joinToString(",", "(", ")") { tree(view.getChildAt(it), depth + 1) }
        }
        val text = "list=${list.javaClass.name} ${list.width}x${list.height} padding=${list.paddingLeft},${list.paddingRight} " +
            "manager=${manager?.javaClass?.name} span=$span lookup=${lookup?.javaClass?.name} " +
            "items=${items.size} ${items.take(4).joinToString(" | ", transform = ::fields)} " +
            "views=${(0 until minOf(list.childCount, 4)).joinToString(" | ") { tree(list.getChildAt(it), 0) }}"
        text.chunked(3000).forEachIndexed { part, piece ->
            LauncherLandscapeLayout.logOnce("categories:$part", "Landscape categories: $part $piece")
        }
        return true
    }

    /** 객체의 필드 이름과 값. 목록은 개수만 남기고, 앱 이름 같은 내용은 남기지 않음. */
    private fun fields(item: Any?): String {
        if (item == null) return "null"
        return generateSequence<Class<*>>(item.javaClass) { it.superclass }.takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .joinToString(",", "${item.javaClass.simpleName}{", "}") { field ->
                val value = runCatching { field.isAccessible = true; field.get(item) }.getOrNull()
                val shown = when (value) {
                    null -> "null"
                    is Int, is Boolean -> value.toString()
                    is Collection<*> -> "list(${value.size})"
                    is Array<*> -> "array(${value.size})"
                    else -> value.javaClass.simpleName
                }
                "${field.name}=$shown"
            }
    }

    /** 세로로 돌아갔을 때 되돌릴 값. */
    private class Original {
        val titles = WeakHashMap<View, Float>()
        /** 내용 전체를 위아래로 옮길 자리. 열 때 한 번 정하고, 목록을 내린 뒤에도 같은 자리를 씀. */
        var top: Int? = null
        /** 자리를 정할 때의 폴더 (이름과 앱 수). 다른 폴더를 열면 다시 정함. */
        var key: String? = null
    }

    private fun restore(folder: View, original: Original) {
        if (original.titles.isEmpty() && original.top == null) return
        original.titles.forEach { (view, x) -> view.translationX = x }
        original.titles.clear()
        original.top = null
        original.key = null
        forceLayout(folder)
        folder.requestLayout()
    }

    private fun forceLayout(view: View) {
        view.forceLayout()
        if (view is ViewGroup) for (index in 0 until view.childCount) forceLayout(view.getChildAt(index))
    }

    private fun isIcon(view: View) = view.javaClass.simpleName.contains("BubbleTextView")

    private fun iconGrid(view: ViewGroup): ViewGroup? {
        val children = (0 until view.childCount).map(view::getChildAt)
        if (children.any(::isIcon)) return view
        return children.filterIsInstance<ViewGroup>().firstNotNullOfOrNull(::iconGrid)
    }

    private fun title(view: View, grid: View): TextView? {
        if (view === grid || view.visibility != View.VISIBLE) return null
        if (view is TextView) return view.takeIf { !isIcon(it) && !it.text.isNullOrBlank() && it.width > 0 }
        val group = view as? ViewGroup ?: return null
        return (0 until group.childCount).firstNotNullOfOrNull { title(group.getChildAt(it), grid) }
    }

    /** 목록에 든 전체 항목 수. 알 수 없으면 화면에 있는 수. */
    private fun ViewGroup.adapterCount(): Int = runCatching {
        ModernReflect.callMethod(ModernReflect.callMethod(this, "getAdapter"), "getItemCount") as Int
    }.getOrDefault(childCount)

    /** [ancestor] 안에서의 위치. 열기 애니메이션의 확대와 이동은 빼고 배치 값만 더함. */
    private fun offsetIn(view: View, ancestor: View): Pair<Int, Int> {
        var x = 0
        var y = 0
        var current = view
        while (current !== ancestor) {
            val parent = current.parent as? View ?: break
            x += current.left - parent.scrollX
            y += current.top - parent.scrollY
            current = parent
        }
        return x to y
    }

    /** 열 간격은 홈 폴더와 같은 379 (1272px 폭 기준), 줄 간격은 보관함 그대로. 옮긴 아이콘 수를 돌려줌. */
    private fun arrange(folder: ViewGroup, original: Original): Int {
        val grid = iconGrid(folder) ?: return 0
        val unit = minOf(folder.rootView.width, folder.rootView.height) / 1272f
        if (unit <= 0f || grid.width <= 0 || folder.width <= 0) return 0

        title(folder, grid)?.let { title ->
            val text = title.layout ?: return@let
            val center = offsetIn(title, folder).first + title.compoundPaddingLeft +
                text.getLineLeft(0) + text.getLineWidth(0) / 2f - title.scrollX
            val shift = folder.width / 2f - center
            if (kotlin.math.abs(title.translationX - shift) > 1f) {
                original.titles.getOrPut(title) { title.translationX }
                var parent = title.parent as? ViewGroup
                while (parent != null && parent !== folder) { parent.clipChildren = false; parent = parent.parent as? ViewGroup }
                title.translationX = shift
            }
        }

        // 여백과 높이 설정은 런처의 다시 배치에 되돌려지므로, 배치가 끝난 자리를 그리기 직전에 직접 옮김.
        val icons = (0 until grid.childCount).map(grid::getChildAt).filter(::isIcon)
        val pitch = (379 * unit).toInt()
        val start = (grid.width - 4 * pitch) / 2
        if (start < 0) return 0
        var moved = 0
        for (icon in icons) {
            // 이미 옮긴 아이콘은 너비가 칸 간격과 같고 칸 자리에 있음.
            if (icon.width == pitch && (icon.left - start) % pitch == 0) continue
            val column = ((icon.left + icon.width / 2) * 4 / grid.width).coerceIn(0, 3)
            val left = start + column * pitch
            // 누르는 칸이 겹치지 않게 너비도 칸 간격으로 줄임.
            icon.measure(View.MeasureSpec.makeMeasureSpec(pitch, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(icon.height, View.MeasureSpec.EXACTLY))
            icon.layout(left, icon.top, left + pitch, icon.bottom)
            moved++
        }

        var branch: View = grid
        while (branch.parent !== folder) branch = branch.parent as? View ?: return moved
        // 줄 수와 상관없이 두 줄 폴더를 화면 위아래 가운데에 둔 자리를 씀: 이름 위치가 항상 같음.
        val name = title(folder, grid) ?: return moved
        val key = "${name.text}:${grid.adapterCount()}"
        if (original.key != key) {
            val first = icons.minByOrNull { it.top } ?: return moved
            val line = name.layout?.height ?: name.height
            val blockTop = offsetIn(name, folder).second + (name.height - line) / 2
            val blockBottom = offsetIn(first, folder).second + first.height + first.paddingTop + (260 * unit).toInt()
            val wanted = (folder.height - (blockBottom - blockTop)) / 2
            original.top = branch.top + wanted - (folder.top + blockTop)
            original.key = key
        }
        val top = original.top ?: return moved
        if (kotlin.math.abs(top - branch.top) < 4) return moved
        branch.offsetTopAndBottom(top - branch.top)
        LauncherLandscapeLayout.logOnce("library:${grid.javaClass.name}:$top",
            "Landscape folders: library folder ${grid.javaClass.name} pitch=$pitch top=$top")
        return moved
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
        // 화면 전체를 쓰는 가로일 때만 세로 칸 크기를 씀 (분할 화면 제외).
        val previous = building.get()
        building.set(wide && LauncherLandscapeLayout.isWholeScreen(bounds.width(), bounds.height()))
        call.onExit { if (previous == null) building.remove() else building.set(previous) }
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
        // 순정 높이로는 3줄이 화면보다 커서 마지막 줄이 잘림.
        val row = height * 87 / 100
        ModernReflect.setIntField(folder, "l", wanted)
        ModernReflect.setIntField(folder, "m", row)
        LauncherLandscapeLayout.logOnce("folderCell:$width:$height", "Landscape folders: open folder cell ${width}x$height -> ${wanted}x$row")
    }

    /** 순정은 상태 표시줄과 이름 높이를 빼고 남은 만큼만 써서 마지막 줄을 자름 → 줄 수만큼 높이를 줌. */
    private fun fitFolder(call: HookCall) {
        val folder = call.thisObject as? ViewGroup ?: return
        val stock = call.result as? Int ?: return
        if (!LauncherLandscapeLayout.landscape(folder)) return
        val pages = ModernReflect.getObjectField(folder, "mContent") as? ViewGroup ?: return
        val page = pages.getChildAt(0) ?: return
        val rows = ModernReflect.getIntField(pages, "mGridCountY")
        val cell = ModernReflect.callMethod(page, "getCellHeight") as? Int ?: return
        if (rows <= 0 || cell <= 0) return
        val unit = folder.resources.displayMetrics.density
        val header = (ModernReflect.getObjectField(folder, "mFolderHeader") as? View)?.measuredHeight ?: 0
        val below = minOf(page.paddingBottom + pages.paddingBottom, (18 * unit).toInt())
        val next = LauncherRotationRules.folderContent(rows, cell, pages.paddingTop + page.paddingTop, below,
            screenHeight(folder) - header - folder.paddingTop - folder.paddingBottom)
        LauncherLandscapeLayout.logOnce("folderFit:$stock:$next:$rows:$header", "Landscape folders: open folder content $stock -> $next, " +
            "$rows rows of $cell, header=$header, padding=${pages.paddingTop}+${page.paddingTop}/${page.paddingBottom}, pages=${pages.childCount}")
        call.result = next.coerceAtLeast(5)
    }

    private fun screenHeight(folder: View): Int {
        val root = folder.rootView
        if (root !== folder && root.height > 0) return root.height
        return LauncherLandscapeLayout.portraitHome()?.shortSide ?: folder.resources.displayMetrics.heightPixels
    }

    private fun centerFolder(folder: ViewGroup?) {
        if (folder == null || !LauncherLandscapeLayout.landscape(folder)) return
        val lp = folder.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.height <= 0) return
        val height = screenHeight(folder)
        val top = LauncherRotationRules.folderTop(lp.height, height, LauncherLandscapeLayout.safeTop(folder))
        ModernReflect.setIntField(lp, "y", top)
        // 쪽 표시는 마지막 줄 아래 남은 자리에 둠.
        (ModernReflect.getObjectField(folder, "mIndicator") as? View)?.let { indicator ->
            val params = indicator.layoutParams as? ViewGroup.MarginLayoutParams ?: return@let
            if (params.bottomMargin != 0) { params.bottomMargin = 0; indicator.layoutParams = params }
        }
        LauncherLandscapeLayout.logOnce("folderOpen:${lp.width}x${lp.height}",
            "Landscape folders: open folder ${lp.width}x${lp.height} at top=$top of $height")
    }
}
