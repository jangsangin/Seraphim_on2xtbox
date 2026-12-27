package com.mi.onextbox.lsp

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernHotReloadSession
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 홈 화면 가로 배치 (홈 화면 회전이 켜져 있고 가로일 때만).
 *
 * 저장된 칸 위치(cellX/cellY)와 데이터베이스는 건드리지 않고, 화면에 보이는 자리만 정함 → 세로로 돌아오면 순정 그대로.
 * - 칸 크기를 세로 때 값으로 바꿔 넣어 아이콘·폴더·위젯이 세로와 똑같은 크기로 측정되게 하고, 자리만 [LauncherRotationRules] 로 정함.
 * - 세로 화면의 물리적 자리를 그대로 쓰므로 세로에서 잰 값(칸 크기, 원점, 하단 바 자리)을 저장해 둠.
 * - 하단 바는 오른쪽 세로 한 줄, 아이콘 사이 간격은 끝 여백과 같음. 홈 검색창과 페이지 표시(알약)는 숨김.
 * - 가로에서는 편집 화면을 막고, 아이콘 옮기기는 순정 대신 [LauncherLandscapeDrag] 가 맡음 (세로 배치는 그대로).
 */
internal object LauncherLandscapeLayout {
    private const val TAG = "ONextBox-Launcher"
    private const val SEARCH_WIDTH = 167
    private const val SEARCH_GAP = 32
    private const val SEARCH_EDGE = 46
    private const val PREFS = "onextbox_home_rotation"
    private const val CONTAINER = "com.android.launcher3.ShortcutAndWidgetContainer"
    private const val LAYOUT_PARAMS = "com.android.launcher3.celllayout.CellLayoutLayoutParams"
    private const val WORKSPACE = "com.android.launcher3.Workspace"
    private const val HOTSEAT = "com.android.launcher3.OplusHotseat"
    private const val CELL_LAYOUT = "com.android.launcher3.CellLayout"
    private const val OPLUS_CELL_LAYOUT = "com.android.launcher3.OplusCellLayout"
    private const val DRAG_LAYER = "com.android.launcher3.views.BaseDragLayer"
    private const val FOLDER_ICON = "com.android.launcher3.folder.FlexibleFolderIcon"
    private const val LAUNCHER_STATE = "com.android.launcher3.LauncherState"
    private const val PINCH_METHOD = "onControllerInterceptTouchEvent"
    private val AREA_WIDGETS = listOf(
        "com.android.launcher3.widget.NavigableAppWidgetHostView",
        "com.android.launcher3.card.LauncherCardView",
        "com.android.launcher3.card.EngineCardView",
        "com.android.launcher3.stack.view.StackGroupView",
        "com.android.launcher3.inspirationclock.InspirationClock",
    )

    /** 세로에서 잰 값. 화면 좌표. dock 은 [왼쪽, 위, 너비, 높이]. */
    private data class Portrait(val home: LauncherRotationRules.Home, val longSide: Int, val dock: LauncherRotationRules.Box)

    private val loggedKeys = Collections.synchronizedSet(HashSet<String>())
    /** 비율을 줄여 그린 항목. 세로로 돌아오면 1 로 되돌림. */
    private val scales = Collections.synchronizedMap(WeakHashMap<View, Float>())
    private val savedPadding = Collections.synchronizedMap(WeakHashMap<View, IntArray>())
    /** 잘림을 막으려고 겹침 처리를 끈 뷰 → 원래 값. 세로로 돌아오면 되돌림. */
    private val unclipped = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    @Volatile private var installedFor: ClassLoader? = null
    @Volatile private var portrait: Portrait? = null
    @Volatile private var launcherRef: WeakReference<Activity>? = null

    private lateinit var cellX: Field
    private lateinit var cellY: Field
    private lateinit var spanX: Field
    private lateinit var spanY: Field
    private lateinit var lpX: Field
    private lateinit var lpY: Field
    private lateinit var countX: Field
    private lateinit var countY: Field
    private lateinit var cellWidth: Field
    private lateinit var cellHeight: Field
    private var workspaceClass: Class<*>? = null
    private var hotseatClass: Class<*>? = null
    private var folderIconClass: Class<*>? = null
    private var setCell: Method? = null
    private var setMeasured: Method? = null
    private var contentHeight: Method? = null
    private var updateDockerBounds: Method? = null
    private var insetsField: Field? = null
    private val pinchClasses = Collections.synchronizedSet(HashSet<String>())

    fun enabled() = LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation)

    fun landscape(context: Context): Boolean =
        enabled() && context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    fun landscape(view: View): Boolean =
        enabled() && view.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** 지금 런처가 가로인지 (뷰가 없는 계산에서 사용). */
    fun launcherLandscape(): Boolean = launcherRef?.get()?.let(::landscape) == true

    private fun isWorkspacePage(cellLayout: Any?): Boolean =
        cellLayout is View && workspaceClass?.isInstance(cellLayout.parent) == true

    @Synchronized
    fun install(loader: ClassLoader) {
        if (installedFor === loader) return
        runCatching {
            val lp = ModernReflect.findClass(LAYOUT_PARAMS, loader)
            cellX = lp.getField("cellX"); cellY = lp.getField("cellY")
            spanX = lp.getField("cellHSpan"); spanY = lp.getField("cellVSpan")
            lpX = lp.getField("x"); lpY = lp.getField("y")
            val workspace = ModernReflect.findClass(WORKSPACE, loader).also { workspaceClass = it }
            val hotseat = ModernReflect.findClass(HOTSEAT, loader).also { hotseatClass = it }
            val container = ModernReflect.findClass(CONTAINER, loader)
            val cellLayout = ModernReflect.findClass(CELL_LAYOUT, loader)
            val oplusCellLayout = ModernReflect.findClass(OPLUS_CELL_LAYOUT, loader)
            folderIconClass = ModernReflect.findClassIfExists(FOLDER_ICON, loader)
            fun Class<*>.member(name: String) = getDeclaredField(name).apply { isAccessible = true }
            countX = container.member("mCountX"); countY = container.member("mCountY")
            cellWidth = container.member("mCellWidth"); cellHeight = container.member("mCellHeight")
            contentHeight = container.getDeclaredMethod("getCellContentHeight").apply { isAccessible = true }
            val int = Int::class.javaPrimitiveType
            setCell = oplusCellLayout.getDeclaredMethod("setCellDimensionsInner", int, int).apply { isAccessible = true }
            setMeasured = View::class.java.getDeclaredMethod("setMeasuredDimension", int, int).apply { isAccessible = true }
            insetsField = generateSequence<Class<*>>(workspace) { it.superclass }
                .firstNotNullOfOrNull { type -> runCatching { type.member("mInsets") }.getOrNull() }
            updateDockerBounds = runCatching {
                hotseat.getDeclaredMethod("updateDockerBackgroundBounds").apply { isAccessible = true }
            }.getOrNull()
            var count = 0
            fun hook(type: Class<*>, name: String, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null) {
                val handles = ModernHookBridge.hookAllMethods(type, name, HookInterceptor(before, after))
                if (handles.isEmpty()) HookLog.w(TAG, "Landscape layout: ${type.simpleName}.$name not found")
                count += handles.size
            }

            // 홈 페이지
            hook(oplusCellLayout, "setCellDimensionsInner", before = { usePortraitCell(it) })
            hook(cellLayout, "onMeasure", before = { ensurePortraitCell(it.thisObject as? ViewGroup) })
            hook(cellLayout, "onLayout", after = { afterPageLayout(it.thisObject as? ViewGroup) })
            hook(container, "onLayout", before = { placeChildren(it.thisObject as? ViewGroup) })
            // 전환 중에 켜는 하드웨어 레이어는 페이지 크기의 그림판이라 위로 나간 부분이 잘림 → 가로에서는 켜지 않음.
            count += ModernHookBridge.hookAllMethods(cellLayout, "enableHardwareLayer", HookInterceptor(before = { call ->
                val page = call.thisObject as? View
                if (page != null && call.argCount == 1 && landscape(page) && isWorkspacePage(page)) call[0] = false
            })).size
            hook(workspace, "setInsets", after = { padWorkspace(it.thisObject as? View) })
            for (name in AREA_WIDGETS) {
                val type = ModernReflect.findClassIfExists(name, loader) ?: continue
                count += ModernHookBridge.hookAllMethods(type, "setScaleToFit", HookInterceptor(before = { call ->
                    val scale = (call.thisObject as? View)?.let { scales[it] }
                    if (scale != null && call.argCount == 1) call[0] = scale
                })).size
            }

            // 하단 바
            hook(hotseat, "onMeasure", before = { prepareHotseat(it.thisObject as? ViewGroup) },
                after = { measureHotseat(it.thisObject as? ViewGroup) })
            hook(hotseat, "onLayout", after = { layoutHotseat(it.thisObject as? ViewGroup) })
            hook(ModernReflect.findClass(DRAG_LAYER, loader), "onLayout", after = { layoutDragLayer(it.thisObject as? ViewGroup) })

            hook(ModernReflect.findClass(DRAG_LAYER, loader), "dispatchTouchEvent", before = { call ->
                (call.argOrNull(0) as? android.view.MotionEvent)?.let(LauncherLandscapeSearch::onLayerTouch)
            })

            // 가로에서는 순정 옮기기·편집 막기 (순정은 옮긴 칸을 세로 배치에 저장함)
            ModernReflect.findClassIfExists("com.android.launcher3.touch.ItemLongClickListener", loader)?.let { type ->
                hook(type, "canStartDrag", after = { call ->
                    if ((call.argOrNull(0) as? Activity)?.let(::landscape) == true) call.result = false
                })
            }
            ModernReflect.findClassIfExists("com.android.launcher3.statemanager.StateManager", loader)?.let { type ->
                hook(type, "goToState", before = { call ->
                    if (launcherLandscape() && call.argOrNull(0)?.let(::isEditState) == true) {
                        logOnce("edit", "Landscape layout: home editing is blocked in landscape")
                        call.result = null
                    }
                })
            }
            hook(ModernReflect.findClass("com.android.launcher3.OplusDragLayer", loader), "recreateControllers", after = { call ->
                call.thisObject?.let { layer -> runCatching { blockPinch(layer) }
                    .onFailure { HookLog.w(TAG, "Landscape layout: pinch could not be blocked", it) } }
            })
            runCatching { count += LauncherLandscapeDrag.install(loader) }
                .onFailure { HookLog.w(TAG, "Landscape drag: hooks failed; icons cannot be moved in landscape", it) }
            runCatching { count += LauncherLandscapeStatusBar.install(loader) }
                .onFailure { HookLog.w(TAG, "Landscape status bar: hooks failed", it) }
            runCatching { count += LauncherLandscapeClock.install(loader) }
                .onFailure { HookLog.w(TAG, "Rotation clock: hooks failed; the clock may flicker while turning", it) }
            runCatching { count += LauncherLandscapeSwipe.install(loader) }
                .onFailure { HookLog.w(TAG, "Landscape swipe: hooks failed; swipe up stays off in landscape", it) }
            runCatching { restorePinch() }
                .onFailure { HookLog.w(TAG, "Landscape layout: pinch block could not be carried over", it) }
            installedFor = loader
            HookLog.i(TAG, "Landscape layout: hooks ok ($count)")
            runCatching { LauncherLandscapeFolders.install(loader) }
                .onFailure { HookLog.w(TAG, "Landscape folders: hooks failed; stock folders kept", it) }
        }.onFailure { HookLog.w(TAG, "Landscape layout: hooks failed; stock layout kept", it) }
    }

    /**
     * 편집 화면 상태인지. LauncherState 는 런처가 켜진 뒤에만 읽어야 함: 후킹을 설치할 때 정적 필드를 읽으면
     * 런처 초기화보다 먼저 클래스가 초기화되어 런처가 시작하자마자 종료됨 (12-23 로그, ILauncherUtilProvider not set).
     */
    private fun isEditState(state: Any): Boolean {
        val type = generateSequence<Class<*>>(state.javaClass) { it.superclass }.firstOrNull { it.name == LAUNCHER_STATE } ?: return false
        return runCatching { type.getField("TOGGLE_BAR").get(null) }.getOrNull() === state
    }

    fun attach(launcher: Activity) {
        if (launcherRef?.get() !== launcher) launcherRef = WeakReference(launcher)
        LauncherLandscapeStatusBar.sync(launcher, force = true)
    }

    // ── 세로에서 잰 값 ──

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun remember(context: Context, value: Portrait) {
        if (portrait == value) return
        portrait = value
        val (home, long, dock) = value
        prefs(context).edit().putString("portrait", listOf(
            home.shortSide, home.originX, home.originY, home.cellWidth, home.cellHeight, home.columns, home.rows,
            long, dock.left, dock.top, dock.width, dock.height,
        ).joinToString(",")).apply()
        HookLog.i(TAG, "Landscape layout: portrait measured $value")
    }

    /** 저장된 값이 없거나 화면이 다르면 실제 화면 사진에서 잰 비율로 추정함. */
    private fun portraitFor(view: View, columns: Int = 4, rows: Int = 6) = portraitFor(view.context, columns, rows)

    private fun portraitFor(context: Context, columns: Int = 4, rows: Int = 6): Portrait {
        val (short, long) = screen(context)
        portrait?.takeIf { it.home.shortSide == short && it.longSide == long }?.let { return it }
        val saved = prefs(context).getString("portrait", null)?.split(',')?.mapNotNull { it.toIntOrNull() }
        if (saved?.size == 12 && saved[0] == short && saved[7] == long) {
            return Portrait(
                LauncherRotationRules.Home(saved[0], saved[1], saved[2], saved[3], saved[4], saved[5], saved[6]),
                saved[7], LauncherRotationRules.Box(saved[8], saved[9], saved[10], saved[11]),
            ).also { portrait = it }
        }
        val unit = short / 1272f
        val origin = (56 * unit).roundToInt()
        val width = (short - 2 * origin) / columns
        val home = LauncherRotationRules.Home(short, origin, (169 * unit).roundToInt(), width, width + (28 * unit).roundToInt(), columns, rows)
        val dock = LauncherRotationRules.Box((58 * unit).roundToInt(), long - (531 * unit).roundToInt(), (1156 * unit).roundToInt(), (270 * unit).roundToInt())
        logOnce("estimated", "Landscape layout: no portrait measurement yet; estimated $home dock=$dock")
        return Portrait(home, long, dock)
    }

    /** 화면 전체의 (짧은 변, 긴 변). */
    private fun screen(view: View) = screen(view.context)

    private fun screen(context: Context): Pair<Int, Int> {
        val (width, height) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = context.resources.displayMetrics
            metrics.widthPixels to metrics.heightPixels
        }
        return minOf(width, height) to maxOf(width, height)
    }

    /** 세로 홈 화면의 칸. 뷰가 없는 계산(프로필, 폴더)에서 사용. 분할 화면에서는 null. */
    fun portraitHome(): LauncherRotationRules.Home? {
        val launcher = launcherRef?.get() ?: return null
        return if (launcher.isInMultiWindowMode) null else portraitFor(launcher).home
    }

    /** 지금 화면 방향 (0–3). */
    fun rotation(): Int {
        val launcher = launcherRef?.get() ?: return 0
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) launcher.display?.rotation ?: 0
        else @Suppress("DEPRECATION") launcher.windowManager.defaultDisplay.rotation
    }

    /**
     * 가로 홈의 방향 (1 또는 3). 세로 전용 앱이 앞에 있으면 화면은 세로인데 런처만 가로라서 런처 창의 값을 먼저 봄.
     */
    fun homeRotation(): Int {
        val window = runCatching {
            val configuration = launcherRef?.get()?.resources?.configuration
            val field = Configuration::class.java.getDeclaredField("windowConfiguration").apply { isAccessible = true }
            field.get(configuration).let { it.javaClass.getMethod("getRotation").invoke(it) as Int }
        }.onFailure { HookLog.w(TAG, "Landscape layout: no window rotation", it) }.getOrNull()
        return listOfNotNull(window, rotation()).firstOrNull { it == 1 || it == 3 } ?: 1
    }

    fun launcherContext(): Context? = launcherRef?.get()

    /** 화면 전체의 (짧은 변, 긴 변). 런처가 없으면 (0, 0). */
    fun screenSides(): Pair<Int, Int> = launcherRef?.get()?.let(::screen) ?: (0 to 0)

    /** 가로 창이 화면 전체인지. */
    fun isWholeScreen(width: Int, height: Int): Boolean {
        val (short, long) = screen(launcherRef?.get() ?: return false)
        return width == long && height == short
    }

    /** 창의 왼쪽 위 (노치 옆으로 창이 밀린 경우 대비). */
    private fun windowOrigin(view: View): IntArray = IntArray(2).also { view.rootView.getLocationOnScreen(it) }

    /** 멈춰 있을 때 페이지(CellLayout)의 화면 자리. 스크롤·전환 효과와 무관하게 배치 값으로만 계산. */
    private fun pageOrigin(cellLayout: View): IntArray? {
        val workspace = cellLayout.parent as? View ?: return null
        val insets = runCatching { insetsField?.get(workspace) as? Rect }.getOrNull()
        val window = windowOrigin(cellLayout)
        return intArrayOf(
            window[0] + workspace.left + workspace.paddingLeft + (insets?.left ?: 0),
            window[1] + workspace.top + cellLayout.top,
        )
    }

    private fun container(parent: ViewGroup): ViewGroup? =
        (0 until parent.childCount).map(parent::getChildAt).firstOrNull { it.javaClass.name == CONTAINER } as? ViewGroup

    /** 분할 화면에서 잰 값은 실제 홈 화면과 다르므로 저장하지 않음. */
    private fun wholeScreen() = launcherRef?.get()?.isInMultiWindowMode == false

    private fun measurePortrait(cellLayout: ViewGroup) {
        if (!wholeScreen()) return
        val content = container(cellLayout) ?: return
        val origin = pageOrigin(cellLayout) ?: return
        val (short, long) = screen(cellLayout)
        val width = cellWidth.getInt(content)
        val height = cellHeight.getInt(content)
        val columns = countX.getInt(content)
        val rows = countY.getInt(content)
        if (width <= 0 || height <= 0 || columns <= 0 || rows <= 0 || width * columns > short || height * rows > long) return
        val home = LauncherRotationRules.Home(short, origin[0] + content.left, origin[1] + content.top, width, height, columns, rows)
        remember(cellLayout.context, Portrait(home, long, portraitFor(cellLayout, columns, rows).dock))
    }

    private fun measurePortraitDock(hotseat: ViewGroup) {
        if (!wholeScreen()) return
        val content = container(hotseat) ?: return
        if (content.width <= 0 || content.height <= 0) return
        val window = windowOrigin(hotseat)
        val current = portraitFor(hotseat)
        val dock = LauncherRotationRules.Box(window[0] + hotseat.left + content.left, window[1] + hotseat.top + content.top, content.width, content.height)
        // 전환 중 화면 밖에 있거나 뒤섞인 값은 버림.
        if (dock.left < 0 || dock.right > current.home.shortSide || dock.top < current.longSide / 2 || dock.bottom > current.longSide) return
        remember(hotseat.context, current.copy(dock = dock))
    }

    /** 가로에서 위쪽에 비워 둘 높이. 상태 표시줄을 숨기므로 작은 여백만 둠. */
    fun safeTop(view: View): Int {
        if (LauncherLandscapeStatusBar.hidden()) return (48 * screen(view).first / 1272f).roundToInt()
        val insets = view.rootWindowInsets
        val status = if (insets != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        } else 0
        return status.takeIf { it > 0 } ?: (100 * screen(view).first / 1272f).roundToInt()
    }

    private fun margin(view: View) = (8 * screen(view).first / 1272f).roundToInt()

    // ── 홈 페이지 ──

    private fun usePortraitCell(call: HookCall) {
        val cellLayout = call.thisObject as? View ?: return
        if (call.argCount != 2 || !landscape(cellLayout) || !isWorkspacePage(cellLayout)) return
        val home = portraitFor(cellLayout).home
        call[0] = home.cellWidth
        call[1] = home.cellHeight
    }

    /** 칸 크기가 다른 길로 바뀌었어도(페이지 새로 만들기, 격자 변경) 측정 전에 세로 칸으로 맞춤. */
    private fun ensurePortraitCell(cellLayout: ViewGroup?) {
        if (cellLayout == null || !landscape(cellLayout) || !isWorkspacePage(cellLayout)) return
        val content = container(cellLayout) ?: return
        val home = portraitFor(cellLayout).home
        if (cellWidth.getInt(content) != home.cellWidth || cellHeight.getInt(content) != home.cellHeight) {
            setCell?.invoke(cellLayout, home.cellWidth, home.cellHeight)
        }
        cellLayout.clipChildren = false
        cellLayout.clipToPadding = false
    }

    private fun afterPageLayout(cellLayout: ViewGroup?) {
        if (cellLayout == null || !enabled() || !isWorkspacePage(cellLayout)) return
        val content = container(cellLayout) ?: return
        if (!landscape(cellLayout)) {
            measurePortrait(cellLayout)
            return
        }
        val width = cellLayout.width
        val height = cellLayout.height
        if (width <= 0 || height <= 0) return
        // 순정은 세로 폭(칸 x 열 수)만큼만 가운데에 둠 → 페이지 전체로 넓혀야 터치와 그림이 잘리지 않음.
        if (content.left != 0 || content.top != 0 || content.right != width || content.bottom != height) {
            content.layout(0, 0, width, height)
        } else relayout(content)
    }

    /** 가로 한 페이지의 배치 계산에 쓰는 값. [slots] 는 가로 칸, 나머지는 세로에서 온 크기. */
    class Page(
        val home: LauncherRotationRules.Home, val views: List<View>, val items: List<LauncherRotationRules.Cell>,
        val slots: List<LauncherRotationRules.Cell>, val content: Int, val icon: Int, val top: Int, val margin: Int,
        /** 항목 묶음(ShortcutAndWidgetContainer)의 화면 왼쪽 위. */
        val originX: Int, val originY: Int, val fits: Boolean, val skipped: Int,
        /** 위젯·폴더·아이콘을 함께 옮기는 가로 거리 (서로의 간격은 그대로). */
        val dx: Int,
    ) {
        /** 가로 칸 수: 세로의 줄과 열이 서로 바뀜. */
        val columns get() = home.rows
        val rows get() = home.columns

        fun place(index: Int) = place(items[index], slots[index])

        fun place(item: LauncherRotationRules.Cell, slot: LauncherRotationRules.Cell) =
            LauncherRotationRules.place(home, item, slot, content, icon, top, margin).let { it.copy(left = it.left + dx) }
    }

    /** 이 항목 묶음이 가로로 놓인 홈 페이지면 그 배치, 아니면 null. */
    fun page(content: ViewGroup): Page? {
        val cellLayout = content.parent as? ViewGroup ?: return null
        if (!landscape(content) || !isWorkspacePage(cellLayout)) return null
        val origin = pageOrigin(cellLayout) ?: return null
        val columns = countX.getInt(content).coerceAtLeast(1)
        val rows = countY.getInt(content).coerceAtLeast(1)
        val saved = portraitFor(content, columns, rows).home
        val home = if (saved.columns == columns && saved.rows == rows) saved else saved.copy(columns = columns, rows = rows)
        val views = (0 until content.childCount).map(content::getChildAt)
            .filter { it.visibility != View.GONE && it.layoutParams?.javaClass?.name == LAYOUT_PARAMS }
        val cells = views.map {
            val lp = it.layoutParams
            LauncherRotationRules.Cell(cellX.getInt(lp), cellY.getInt(lp), spanX.getInt(lp).coerceAtLeast(1), spanY.getInt(lp).coerceAtLeast(1))
        }
        val inGrid = views.indices.filter {
            val cell = cells[it]
            cell.x >= 0 && cell.y >= 0 && cell.x + cell.spanX <= columns && cell.y + cell.spanY <= rows
        }
        val items = inGrid.map { cells[it] }
        val shown = inGrid.map { views[it] }
        val arranged = LauncherRotationRules.arrange(items, columns, rows)
        val slots = arranged ?: items.map { LauncherRotationRules.turn(it, columns) }
        val contentSize = (contentHeight?.invoke(content) as? Int)?.takeIf { it > 0 } ?: home.cellHeight
        val icon = iconSize(content) ?: (home.cellWidth * 2 / 3)
        // 화면 왼쪽 여백(첫 열 아이콘 앞)과 독까지의 간격(마지막 열 아이콘 뒤)이 같아지게 가운데에 둠.
        val gridLeft = home.originY + (home.cellHeight - contentSize).coerceAtLeast(0) / 2
        val gridRight = gridLeft + home.cellHeight * (home.rows - 1) + icon
        val dx = hotseat()?.let { (dockBox(it).left - gridRight - gridLeft) / 2 } ?: 0
        return Page(home, shown, items, LauncherLandscapeDrag.ownSlots(content, shown, items, slots, rows, columns),
            contentSize, icon, safeTop(content), margin(content), origin[0] + content.left, origin[1] + content.top,
            arranged != null, views.size - shown.size, dx)
    }

    /** 가로 자리를 각 항목의 x, y 에 써 넣음. 바로 뒤에 순정 배치가 그 값으로 놓음. */
    private fun placeChildren(content: ViewGroup?): Boolean {
        val cellLayout = content?.parent as? ViewGroup ?: return false
        if (!isWorkspacePage(cellLayout)) return false
        // 기능을 끈 뒤에도 줄여 둔 위젯과 가로 폴더는 원래대로 돌려놓음.
        if (!landscape(content)) {
            LauncherLandscapeDrag.cancel()
            restoreScales(content)
            restoreClipping(content, cellLayout)
            LauncherLandscapeFolders.refresh(content, folderIconClass)
            return false
        }
        val page = page(content) ?: return false
        keepOverhangVisible(content, cellLayout)
        page.views.forEachIndexed { index, view ->
            val lp = view.layoutParams
            val place = page.place(index)
            lpX.setInt(lp, place.left - page.originX)
            lpY.setInt(lp, place.top - page.originY)
            if (!LauncherLandscapeDrag.isDragging(view)) applyScale(view, place.scale)
        }
        logOnce("page:${page.items.hashCode()}:${page.slots.hashCode()}:${page.top}:${page.originX},${page.originY}",
            "Landscape layout: page ${cellLayout.width}x${cellLayout.height} at ${page.originX},${page.originY}, ${page.home}, " +
                "content=${page.content} icon=${page.icon} top=${page.top}, items ${page.views.size}, skipped ${page.skipped}, " +
                (if (page.fits) "" else "does not fit at full size: turned in place, widgets shrunk; ") +
                page.views.indices.joinToString(" ") { i ->
                    val cell = page.items[i]
                    "${page.views[i].javaClass.simpleName}(${cell.x},${cell.y},${cell.spanX}x${cell.spanY})" +
                        "=${page.slots[i].x},${page.slots[i].y}@${scales[page.views[i]] ?: 1f}"
                })
        LauncherLandscapeFolders.refresh(content, folderIconClass)
        return true
    }

    /**
     * 가로에서는 맨 윗줄(큰 폴더 등)이 페이지 위쪽 끝보다 위에 놓임. 평소에는 clipChildren = false 라 보이지만,
     * 앱 보관함으로 쓸어 올릴 때처럼 페이지가 반투명해지면 안드로이드가 뷰 크기의 그림판에 모아 그려서 윗부분이 잘림.
     * 겹침 처리를 끄면 그림판 없이 그리기마다 투명도를 적용하므로 잘리지 않음.
     */
    private fun keepOverhangVisible(content: View, cellLayout: View) {
        for (view in listOfNotNull(content, cellLayout, cellLayout.parent as? View)) {
            if (unclipped.containsKey(view)) continue
            unclipped[view] = view.hasOverlappingRendering()
            view.forceHasOverlappingRendering(false)
        }
    }

    private fun restoreClipping(content: View, cellLayout: View) {
        for (view in listOfNotNull(content, cellLayout, cellLayout.parent as? View)) {
            unclipped.remove(view)?.let { view.forceHasOverlappingRendering(it) }
        }
    }

    /** 자리만 바뀐 페이지를 바로 다시 놓음 (측정 없이). */
    fun relayout(content: ViewGroup) {
        if (!placeChildren(content)) return
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            val lp = child.layoutParams ?: continue
            if (lp.javaClass.name != LAYOUT_PARAMS || child.visibility == View.GONE) continue
            val x = lpX.getInt(lp)
            val y = lpY.getInt(lp)
            if (child.left != x || child.top != y) child.layout(x, y, x + child.width, y + child.height)
        }
    }

    /** [view] 를 담은 홈 페이지의 (항목 묶음, 그 안의 항목). 하단 바, 폴더 속, 앱 목록이면 null. */
    fun homeItem(view: View): Pair<ViewGroup, View>? {
        var item = view
        while (true) {
            val parent = item.parent as? ViewGroup ?: return null
            if (parent.javaClass.name == CONTAINER) return if (isWorkspacePage(parent.parent)) parent to item else null
            item = parent
        }
    }

    /** [view] 가 하단 바의 항목이면 그 항목. */
    fun dockItem(view: View): View? {
        var item = view
        while (true) {
            val parent = item.parent as? ViewGroup ?: return null
            if (parent.javaClass.name == CONTAINER) return item.takeIf { hotseatClass?.isInstance(parent.parent) == true }
            item = parent
        }
    }

    fun launcher(): Activity? = launcherRef?.get()

    fun hotseat(): ViewGroup? = runCatching { ModernReflect.callMethod(launcherRef?.get(), "getHotseat") as? ViewGroup }.getOrNull()

    /** 지금 보이는 홈 페이지의 항목 묶음. */
    fun currentPage(): ViewGroup? = runCatching {
        val workspace = ModernReflect.callMethod(launcherRef?.get(), "getWorkspace") as ViewGroup
        container(workspace.getChildAt(ModernReflect.callMethod(workspace, "getCurrentPage") as Int) as ViewGroup)
    }.getOrNull()

    /** 하단 바의 항목을 세로의 왼쪽부터. */
    fun dockViews(hotseat: ViewGroup): List<View> = container(hotseat)?.let(::dockChildren).orEmpty()

    fun dockIndex(view: View): Int = cellX.getInt(view.layoutParams)

    fun restingScale(view: View): Float = scales[view] ?: 1f

    /**
     * 두 손가락으로 오므려 편집 화면으로 가는 순정 동작은 상태 표시줄을 숨기고 홈 화면을 줄여 놓으므로 가로에서는 막음.
     * 이름이 바뀌는 클래스라 런처가 만든 뒤에 모양으로 찾음.
     */
    private fun blockPinch(dragLayer: Any) {
        val controllers = ModernReflect.getObjectField(dragLayer, "mControllers") as? Array<*> ?: return
        for (controller in controllers) {
            val type = controller?.javaClass ?: continue
            if (isPinchController(type)) hookPinch(type)
        }
    }

    private fun isPinchController(type: Class<*>) =
        type.interfaces.any { it.name == "com.android.launcher3.statemanager.StateManager\$StateListener" } &&
            type.declaredFields.any { it.type.name == "com.android.launcher3.OplusWorkspace" }

    /**
     * 런처가 켜진 채 APK 를 설치하면 새 모듈은 이전 후킹을 빠짐없이 다시 걸어야 함. 하나라도 빠지면 런처 기능이 모두 꺼지고
     * 가로 홈이 순정 배치로 나옴 (12-27 로그, Missing 1: c38.onControllerInterceptTouchEvent). [blockPinch] 는 런처가 화면을
     * 만들 때만 불리므로 이전 모듈이 걸어 둔 클래스를 설치할 때 이어받음.
     * 앱 보관함도 다른 클래스의 같은 이름 메서드를 후킹하므로 모양까지 확인함.
     */
    private fun restorePinch() {
        ModernHotReloadSession.current?.matchingPreviousTargets { it.name == PINCH_METHOD }.orEmpty()
            .map { it.declaringClass }.distinct().filter(::isPinchController).forEach(::hookPinch)
    }

    private fun hookPinch(type: Class<*>) {
        if (!pinchClasses.add(type.name)) return
        val handles = ModernHookBridge.hookAllMethods(type, PINCH_METHOD, HookInterceptor(before = { call ->
            val event = call.argOrNull(0) as? android.view.MotionEvent
            if (event != null && event.pointerCount >= 2 && launcherLandscape()) call.result = false
        }))
        HookLog.i(TAG, "Landscape layout: pinch blocked in landscape (${handles.size})")
    }

    private fun iconSize(view: View): Int? = runCatching {
        val launcher = launcherRef?.get() ?: return null
        val profile = ModernReflect.callMethod(launcher, "getDeviceProfile") ?: return null
        val sizes = ModernReflect.getObjectField(profile, "mWidgetSizeConfig") ?: return null
        (ModernReflect.callMethod(sizes, "getBubbleIconSize") as? Int)?.takeIf { it in 1..view.resources.displayMetrics.widthPixels }
    }.getOrNull()

    private fun applyScale(view: View, scale: Float) {
        if (scale >= 0.999f) {
            if (scales.remove(view) != null) { view.scaleX = 1f; view.scaleY = 1f }
            return
        }
        if (scales.put(view, scale) != scale || view.scaleX != scale) { view.scaleX = scale; view.scaleY = scale }
    }

    private fun restoreScales(content: ViewGroup) {
        if (scales.isEmpty()) return
        for (index in 0 until content.childCount) applyScale(content.getChildAt(index), 1f)
    }

    /** 자리는 직접 정하므로 여백은 없앰: 페이지가 화면 폭을 다 써서 옆 페이지가 하단 바 밑으로 비치지 않음. */
    private fun padWorkspace(workspace: View?) {
        if (workspace == null || !landscape(workspace)) return
        workspace.setPadding(0, 0, 0, 0)
        (workspace as? ViewGroup)?.apply { clipChildren = false; clipToPadding = false }
    }

    // ── 하단 바 ──
    // 순정 하단 바는 DragLayer 아래의 가로 막대. 측정 때 크기를 바꾸고, DragLayer 배치가 끝난 뒤 자리를 정함.

    private fun dockBox(hotseat: ViewGroup) =
        dockBox(hotseat, container(hotseat)?.let { LauncherLandscapeDrag.dockItems(it, dockChildren(it)) }.orEmpty().size)

    /** 아이콘 [count] 개일 때 하단 바의 자리 (화면 좌표). 간격을 줄인 만큼 짧고, 가운데는 세로 때와 같음. */
    fun dockBox(hotseat: View, count: Int): LauncherRotationRules.Box {
        val saved = portraitFor(hotseat)
        val short = saved.home.shortSide
        val length = spacing(hotseat, count).length
        val portrait = saved.dock.copy(left = saved.dock.left + (saved.dock.width - length) / 2, width = length)
        val box = LauncherRotationRules.dock(portrait, short, safeTop(hotseat) - (12 * short / 1272f).roundToInt(), margin(hotseat))
        if (LauncherLandscapeSearch.nativeBar(hotseat.parent as? ViewGroup) == null) return box
        // 검색바가 들어갈 자리만큼 독을 왼쪽으로.
        val reserve = ((SEARCH_WIDTH * LauncherLandscapeSearch.scale() + SEARCH_GAP + SEARCH_EDGE) * short / 1272f).roundToInt()
        return box.copy(left = minOf(box.left, saved.longSide - reserve - box.width))
    }

    /** 아이콘 [count] 개일 때 위에서부터 각 줄의 가운데 (화면 좌표). */
    fun dockCenters(hotseat: View, count: Int): List<Float> {
        val top = dockBox(hotseat, count).top
        val spacing = spacing(hotseat, count)
        return (0 until count).map { top + spacing.center(it) }
    }

    private fun spacing(view: View, count: Int): LauncherRotationRules.DockSpacing {
        val saved = portraitFor(view)
        return LauncherRotationRules.dockSpacing(saved.dock.width, iconSize(view) ?: (saved.home.cellWidth * 2 / 3), count)
    }

    /** 옮기는 동안 하단 바만 바로 다시 놓음. */
    fun arrangeDock(hotseat: ViewGroup) {
        if (!landscape(hotseat)) return
        measureHotseat(hotseat)
        val window = windowOrigin(hotseat)
        val box = dockBox(hotseat)
        val left = box.left - window[0]
        val top = box.top - window[1]
        hotseat.layout(left, top, left + box.width, top + box.height)
        layoutHotseat(hotseat)
    }

    private fun prepareHotseat(hotseat: ViewGroup?) {
        if (hotseat == null) return
        if (!landscape(hotseat)) {
            savedPadding.remove(hotseat)?.let { hotseat.setPadding(it[0], it[1], it[2], it[3]) }
            return
        }
        if (hotseat.paddingLeft or hotseat.paddingTop or hotseat.paddingRight or hotseat.paddingBottom != 0) {
            savedPadding[hotseat] = intArrayOf(hotseat.paddingLeft, hotseat.paddingTop, hotseat.paddingRight, hotseat.paddingBottom)
            hotseat.setPadding(0, 0, 0, 0)
        }
    }

    private fun measureHotseat(hotseat: ViewGroup?) {
        if (hotseat == null || !landscape(hotseat)) return
        val box = dockBox(hotseat)
        setMeasured?.invoke(hotseat, box.width, box.height)
        val content = container(hotseat) ?: return
        content.measure(View.MeasureSpec.makeMeasureSpec(box.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(box.height, View.MeasureSpec.EXACTLY))
        for ((view, slot) in dockSlots(content, box.width, box.height)) {
            val lp = view.layoutParams as ViewGroup.MarginLayoutParams
            lp.width = slot.width()
            lp.height = slot.height()
            // 세로 여백은 순정이 칸 높이 기준으로 넣으므로 정사각 칸의 가운데로 다시 맞춤.
            val icon = iconSize(view)
            if (icon != null) view.setPadding(view.paddingLeft, ((slot.height() - icon) / 2).coerceAtLeast(0), view.paddingRight, 0)
            view.measure(View.MeasureSpec.makeMeasureSpec(slot.width(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(slot.height(), View.MeasureSpec.EXACTLY))
        }
    }

    /** 하단 바 항목의 자리 (하단 바 안쪽 좌표). 세로의 맨 오른쪽 항목이 맨 위. */
    private fun dockSlots(content: ViewGroup, width: Int, height: Int): List<Pair<View, Rect>> {
        val items = LauncherLandscapeDrag.dockItems(content, dockChildren(content))
        if (items.isEmpty() || width <= 0 || height <= 0) return emptyList()
        val spacing = spacing(content, items.size)
        val size = minOf(width, spacing.pitch.toInt())
        return items.mapIndexedNotNull { index, view ->
            val row = LauncherRotationRules.dockRow(index, items.size)
            val left = (width - size) / 2
            val top = (spacing.center(row) - size / 2f).roundToInt()
            view?.let { it to Rect(left, top, left + size, top + size) }
        }
    }

    private fun dockChildren(content: ViewGroup): List<View> = (0 until content.childCount).map(content::getChildAt)
        .filter { it.visibility != View.GONE && it.layoutParams?.javaClass?.name == LAYOUT_PARAMS }
        .filterNot { it.javaClass.name.contains("Divider") }
        .sortedBy { cellX.getInt(it.layoutParams) }

    private fun layoutHotseat(hotseat: ViewGroup?) {
        if (hotseat == null || !enabled()) return
        if (!landscape(hotseat)) {
            LauncherLandscapeDrag.cancel()
            measurePortraitDock(hotseat)
            return
        }
        val content = container(hotseat) ?: return
        val width = hotseat.width
        val height = hotseat.height
        if (width <= 0 || height <= 0) return
        // 순정은 아이콘 묶음을 (left + right - 너비) / 2 에 둠 → 막대가 오른쪽에 있으면 화면 밖으로 밀림.
        content.layout(0, 0, width, height)
        for ((view, slot) in dockSlots(content, width, height)) {
            val lp = view.layoutParams
            lpX.setInt(lp, slot.left)
            lpY.setInt(lp, slot.top)
            view.layout(slot.left, slot.top, slot.right, slot.bottom)
        }
        updateDockerBounds?.invoke(hotseat)
        hotseat.invalidate()
    }

    private fun layoutDragLayer(dragLayer: ViewGroup?) {
        if (dragLayer == null) return
        // 화면을 돌린 뒤 다시 보이기 전에도 바로 맞춤.
        launcherRef?.get()?.let { launcher -> dragLayer.post { LauncherLandscapeStatusBar.sync(launcher) } }
        val children = (0 until dragLayer.childCount).map(dragLayer::getChildAt)
        val hotseat = children.firstOrNull { hotseatClass?.isInstance(it) == true } as? ViewGroup ?: return
        if (!landscape(hotseat)) {
            LauncherLandscapeSearch.remove()
            return
        }
        val window = windowOrigin(dragLayer)
        val box = dockBox(hotseat)
        val left = box.left - window[0]
        val top = box.top - window[1]
        if (hotseat.left != left || hotseat.top != top || hotseat.width != box.width || hotseat.height != box.height) {
            hotseat.layout(left, top, left + box.width, top + box.height)
        }
        val unit = screen(hotseat).first / 1272f
        LauncherLandscapeSearch.sync(dragLayer, hotseat, left + box.width + (SEARCH_GAP * unit).roundToInt(), top,
            (SEARCH_WIDTH * LauncherLandscapeSearch.scale() * unit).roundToInt(), box.height)
        LauncherLandscapeFolders.arrangeLibraryFolders(dragLayer)
        val workspace = children.firstOrNull { workspaceClass?.isInstance(it) == true }
        val indicator = workspace?.let { runCatching { ModernReflect.callMethod(it, "getPageIndicator") as? View }.getOrNull() }
        // 페이지 표시(알약)는 화면 밖으로 보냄. 세로 배치 때 순정이 제자리로 되돌림.
        // 홈 검색창은 LauncherLandscapeSearch 가 세로 모양으로 다시 배치함.
        if (indicator != null && indicator.parent === dragLayer) {
            val away = dragLayer.height * 2
            if (indicator.top < away) indicator.layout(indicator.left, away, indicator.right, away + indicator.height)
        }
        logOnce("dock:$box:${indicator?.javaClass?.simpleName}",
            "Landscape layout: dock at $box in ${dragLayer.width}x${dragLayer.height}, icons=${container(hotseat)?.childCount}, " +
                "translation=${hotseat.translationX},${hotseat.translationY}, indicator=${indicator?.javaClass?.simpleName} " +
                "(in drag layer=${indicator?.parent === dragLayer}), search=${LauncherLandscapeSearch.nativeBar(dragLayer) != null}")
    }

    fun logOnce(key: String, message: String) {
        if (loggedKeys.size > 400) loggedKeys.clear()
        if (loggedKeys.add(key)) HookLog.i(TAG, message)
    }
}
