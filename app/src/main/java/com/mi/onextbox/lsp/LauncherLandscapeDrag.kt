package com.mi.onextbox.lsp

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.mi.onextbox.lsp.LauncherRotationRules.Cell
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 가로 홈 화면에서 아이콘, 폴더, 위젯 옮기기.
 *
 * 순정 옮기기는 칸을 세로 배치(데이터베이스)에 저장하므로 쓰지 않음. 홈 페이지 안에서 옮긴 자리는 ONextBox 가 페이지마다 따로
 * 저장하고, 세로 배치는 바뀌지 않음. 길게 누르면 손가락을 따라오고, 놓으면 가장 가까운 칸에 들어가며 있던 항목은 비켜 줌.
 * 하단 바에 넣거나 빼는 것은 세로와 함께 쓰는 배치라 [LauncherLandscapeDock] 이 런처에 저장함.
 * 다른 페이지로는 옮기지 않음.
 */
internal object LauncherLandscapeDrag {
    private const val TAG = "ONextBox-Launcher"
    private const val PREFS = "onextbox_home_rotation"
    private const val HOVER_MS = 120L
    private const val MOVE_MS = 180L
    private val ICON = Cell(0, 0, 1, 1)

    /** 놓을 자리. [dock] 이 있으면 하단 바의 그 순서(세로의 왼쪽부터), 없으면 홈 페이지의 [slots]. */
    private data class Plan(val slots: List<Cell>, val dock: Int?)

    /** 옮기는 동안 함께 움직이는 홈 페이지. [free] = 하단 바에서 온 항목이 들어갈 수 있는지. */
    private class Home(val content: ViewGroup, val page: LauncherLandscapeLayout.Page, val screen: Int, val free: Boolean)

    private class Drag(
        val launcher: Activity, val view: View, val home: Home?, val hotseat: ViewGroup?,
        /** 하단 바에 남는 항목 (끌고 있는 항목 제외). */
        val dockViews: List<View>,
        val fromDock: Boolean, val index: Int, val item: Cell, val start: Plan,
        val spotColor: Int, val ambientColor: Int,
    ) {
        /** 지금 보여 주는 배치. 놓으면 저장됨. */
        var plan = start
        /** 손가락이 가리키는 배치 (잠시 머물러야 [plan] 이 됨). */
        var wanted = start
        var grabX = Float.NaN
        var grabY = Float.NaN
        var centerX = 0f
        var centerY = 0f
        /** 눌린 아이콘에게 취소를 보냈는지. */
        var claimed = false
        val layer: View? = if (fromDock) hotseat else home?.content?.parent?.parent as? View
        val apply = Runnable { if (drag === this) show(this, wanted) }
    }

    @Volatile private var drag: Drag? = null
    /** 페이지 → 저장된 글자. 배치할 때마다 설정 파일을 읽지 않게 함. */
    private val cache = HashMap<Int, String>()

    fun install(loader: ClassLoader): Int {
        // 홈 항목의 길게 누르기 처리. 이름이 바뀌는 클래스라 필드의 선언 형식으로 찾음 (값은 읽지 않음).
        val listener = ModernReflect.findClass("com.android.launcher3.touch.ItemLongClickListener", loader)
            .getDeclaredField("INSTANCE_WORKSPACE").type
        val longClick = ModernHookBridge.hookAllMethods(listener, "onLongClick", HookInterceptor(before = { call ->
            val view = call.argOrNull(0) as? View
            if (view != null && LauncherLandscapeLayout.landscape(view) && begin(view)) call.result = true
        }))
        val touch = ModernHookBridge.hookAllMethods(ModernReflect.findClass("com.android.launcher3.OplusDragLayer", loader),
            "dispatchTouchEvent", HookInterceptor(before = { call -> onTouch(call) }))
        if (longClick.isEmpty() || touch.isEmpty()) {
            HookLog.w(TAG, "Landscape drag: long press=${longClick.size}, touch=${touch.size}; icons cannot be moved in landscape")
        }
        return longClick.size + touch.size
    }

    fun active() = drag != null

    fun isDragging(view: View) = drag?.view === view

    // ── 저장 ──

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun id(view: View): Int? = view.tag?.let { tag -> runCatching { ModernReflect.getIntField(tag, "id") }.getOrNull() }

    private fun screenId(views: List<View>): Int? = views.firstNotNullOfOrNull { view ->
        view.tag?.let { tag -> runCatching { ModernReflect.getIntField(tag, "screenId") }.getOrNull() }
    }

    /** 순정 순서 [slots] 에 옮기는 중이거나 저장된 자리를 입힘. [columns]×[rows] 는 가로 칸 수. */
    fun ownSlots(content: ViewGroup, views: List<View>, items: List<Cell>, slots: List<Cell>, columns: Int, rows: Int): List<Cell> {
        drag?.takeIf { it.home?.content === content }?.let { current ->
            val page = requireNotNull(current.home).page
            if (page.views == views && page.items == items) return current.plan.slots.take(views.size)
            // 옮기는 동안 페이지 내용이 바뀜.
            content.post { if (drag === current) cancel() }
        }
        val screen = screenId(views) ?: return slots
        val text = synchronized(cache) {
            cache.getOrPut(screen) { prefs(content.context).getString("slots:$screen", null).orEmpty() }
        }
        val saved = LauncherRotationRules.parseSlots(text)
        if (saved.isEmpty()) return slots
        // 저장한 뒤 세로에서 옮긴 항목은 새 세로 자리를 따라감.
        val places = views.mapIndexed { index, view ->
            saved[id(view)]?.takeIf { it.portraitX == items[index].x && it.portraitY == items[index].y }?.let { it.x to it.y }
        }
        return LauncherRotationRules.withSaved(slots, places, columns, rows)
    }

    /** 옮기는 동안 하단 바에 보일 항목. null 은 비워 둔 자리. */
    fun dockItems(content: ViewGroup, items: List<View>): List<View?> {
        val current = drag?.takeIf { it.hotseat != null && content.parent === it.hotseat } ?: return items
        val others = items.filter { it !== current.view }
        val gap = current.plan.dock ?: return others
        return others.toMutableList<View?>().apply { add(gap.coerceAtMost(size), current.view.takeIf { current.fromDock }) }
    }

    private fun save(home: Home, places: List<LauncherRotationRules.SavedSlot>) {
        val text = LauncherRotationRules.formatSlots(places)
        synchronized(cache) { cache[home.screen] = text }
        prefs(home.content.context).edit().putString("slots:${home.screen}", text).apply()
    }

    private fun places(home: Home, slots: List<Cell>, without: View? = null) = home.page.views.mapIndexedNotNull { index, view ->
        val item = home.page.items[index]
        id(view)?.takeIf { view !== without }
            ?.let { LauncherRotationRules.SavedSlot(it, item.x, item.y, slots[index].x, slots[index].y) }
    }

    // ── 옮기기 ──

    private fun begin(pressed: View): Boolean {
        val launcher = LauncherLandscapeLayout.launcher() ?: return false
        val onHome = LauncherLandscapeLayout.homeItem(pressed)
        val onDock = if (onHome == null) LauncherLandscapeLayout.dockItem(pressed) else null
        val view = onHome?.second ?: onDock ?: return false
        if (id(view) == null) return false
        drag?.let { finish(it, keep = false) }
        val hotseat = LauncherLandscapeLayout.hotseat()
        val dock = hotseat?.let(LauncherLandscapeLayout::dockViews).orEmpty()
        val content = onHome?.first ?: LauncherLandscapeLayout.currentPage()
        val page = content?.let(LauncherLandscapeLayout::page)
        val screen = page?.let { screenId(it.views) }
        val spot = page?.let { LauncherRotationRules.freeCell(it.slots, it.columns, it.rows) }
        val free = spot != null && LauncherRotationRules.freeCell(page.items, page.home.columns, page.home.rows) != null
        val home = if (page != null && screen != null) Home(content, page, screen, free) else null
        val index: Int
        val item: Cell
        val start: Plan
        if (onHome != null) {
            home ?: return false
            index = home.page.views.indexOf(view)
            if (index < 0) return false
            item = home.page.items[index]
            start = Plan(home.page.slots, null)
        } else {
            // 하단 바에서 온 항목은 페이지 목록의 맨 끝에 둠.
            index = home?.page?.views?.size ?: 0
            item = ICON
            val place = dock.indexOf(view)
            if (place < 0) return false
            start = Plan(home?.page?.slots.orEmpty() + (spot ?: ICON), place)
        }
        val colored = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val current = Drag(launcher, view, home, hotseat, dock.filter { it !== view }, onDock != null, index, item, start,
            if (colored) view.outlineSpotShadowColor else 0, if (colored) view.outlineAmbientShadowColor else 0)
        val center = restingCenter(view)
        current.centerX = center.first
        current.centerY = center.second
        drag = current
        // 다른 항목과 하단 바 위로 떠 보이게 함. 그림자는 없음.
        if (colored) { view.outlineSpotShadowColor = 0; view.outlineAmbientShadowColor = 0 }
        view.translationZ = 40f
        current.layer?.translationZ = 1f
        if (current.fromDock) {
            hotseat?.clipChildren = false
            (view.parent as? ViewGroup)?.clipChildren = false
        }
        val lifted = LauncherLandscapeLayout.restingScale(view) * 1.08f
        view.animate().cancel()
        view.animate().scaleX(lifted).scaleY(lifted).setDuration(MOVE_MS).start()
        HookLog.i(TAG, "Landscape drag: start ${view.javaClass.simpleName} $item from ${if (current.fromDock) "dock ${start.dock}" else "home ${start.slots[index]}"}, " +
            "page=${home?.screen} free=${home?.free}, dock=${dock.size}/${hotseat?.let(LauncherLandscapeDock::capacity)}")
        return true
    }

    /** 이동 효과를 뺀, 배치된 자리의 가운데 (화면 좌표). */
    private fun restingCenter(view: View): Pair<Float, Float> {
        val origin = IntArray(2)
        (view.parent as? View)?.getLocationOnScreen(origin)
        return origin[0] + view.left + view.width / 2f to origin[1] + view.top + view.height / 2f
    }

    private fun onTouch(call: HookCall) {
        val current = drag ?: return
        val event = call.argOrNull(0) as? MotionEvent ?: return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 앞의 끝나는 신호를 받지 못한 경우.
                finish(current, keep = false)
                return
            }
            MotionEvent.ACTION_CANCEL -> {
                finish(current, keep = false)
                if (current.claimed) call.result = true
                return
            }
        }
        if (current.grabX.isNaN()) {
            current.grabX = current.centerX - event.rawX
            current.grabY = current.centerY - event.rawY
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(current, event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionIndex == 0) finish(current, keep = true)
        }
        if (current.claimed) {
            call.result = true
        } else {
            // 눌린 아이콘과 페이지 넘기기에는 취소로 보여 앱이 열리거나 화면이 넘어가지 않음.
            current.claimed = true
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            call[0] = cancel
            call.onExit { cancel.recycle() }
        }
    }

    private fun follow(current: Drag, event: MotionEvent) {
        current.centerX = event.rawX + current.grabX
        current.centerY = event.rawY + current.grabY
        stick(current)
        val next = target(current)
        if (next == current.wanted) return
        current.wanted = next
        current.view.removeCallbacks(current.apply)
        if (next != current.plan) current.view.postDelayed(current.apply, HOVER_MS)
    }

    /** 배치가 바뀌어도 항목이 손가락 아래에 남게 함. */
    private fun stick(current: Drag) {
        val (x, y) = restingCenter(current.view)
        current.view.translationX = current.centerX - x
        current.view.translationY = current.centerY - y
    }

    /** 손가락 위치에서 가장 가까운 자리에 놓은 배치. 놓을 수 없으면 원래 배치. */
    private fun target(current: Drag): Plan {
        val hotseat = current.hotseat
        if (hotseat != null && current.item.spanX == 1 && current.item.spanY == 1) {
            val count = current.dockViews.size + 1
            val box = LauncherLandscapeLayout.dockBox(hotseat, count)
            if (current.centerX >= box.left) {
                if (!current.fromDock && count > LauncherLandscapeDock.capacity(hotseat)) return current.start
                val row = LauncherLandscapeLayout.dockCenters(hotseat, count).withIndex().minBy { abs(it.value - current.centerY) }.index
                return Plan(current.start.slots, LauncherRotationRules.dockRow(row, count))
            }
        }
        val home = current.home ?: return current.start
        if (current.fromDock && !home.free) return current.start
        val page = home.page
        val own = current.start.slots[current.index]
        val spot = (0..page.rows - own.spanY).flatMap { y -> (0..page.columns - own.spanX).map { x -> own.copy(x = x, y = y) } }
            .minByOrNull {
                val place = page.place(current.item, it)
                hypot(place.left + place.width / 2f - current.centerX, place.top + place.height / 2f - current.centerY)
            } ?: return current.start
        if (spot == own) return Plan(current.start.slots, null)
        return LauncherRotationRules.moveSlot(current.start.slots, current.index, spot.x, spot.y, page.columns, page.rows)
            ?.let { Plan(it, null) } ?: current.start
    }

    /** 다른 항목을 새 자리로 부드럽게 옮김. */
    private fun show(current: Drag, plan: Plan) {
        if (plan == current.plan) return
        val moving = (current.home?.page?.views.orEmpty() + current.dockViews).filter { it !== current.view }
        val before = moving.map { view -> restingCenter(view).let { it.first + view.translationX to it.second + view.translationY } }
        val dockChanged = plan.dock != current.plan.dock
        current.plan = plan
        current.home?.let { LauncherLandscapeLayout.relayout(it.content) }
        if (dockChanged) current.hotseat?.let(LauncherLandscapeLayout::arrangeDock)
        moving.forEachIndexed { index, view ->
            val center = restingCenter(view)
            val x = before[index].first - center.first
            val y = before[index].second - center.second
            if (abs(x) < 1f && abs(y) < 1f) return@forEachIndexed
            view.animate().cancel()
            view.translationX = x
            view.translationY = y
            view.animate().translationX(0f).translationY(0f).setDuration(MOVE_MS).start()
        }
        stick(current)
    }

    private fun finish(current: Drag, keep: Boolean) {
        if (drag !== current) return
        current.view.removeCallbacks(current.apply)
        show(current, if (keep) current.wanted else current.start)
        drag = null
        val changed = keep && current.plan != current.start
        val moved = changed && runCatching { commit(current) }
            .onFailure { HookLog.w(TAG, "Landscape drag: could not be saved", it) }.getOrDefault(false)
        HookLog.i(TAG, "Landscape drag: ${if (keep) "dropped" else "cancelled"}, " +
            (current.plan.dock?.let { "dock $it" } ?: "home ${current.plan.slots.getOrNull(current.index)} page=${current.home?.screen}"))
        if (moved) {
            // 다른 곳으로 옮겨 붙인 항목은 새로 배치된 뒤에 자리를 알 수 있음.
            afterLayout(current)
        } else {
            current.home?.let { LauncherLandscapeLayout.relayout(it.content) }
            current.hotseat?.let(LauncherLandscapeLayout::arrangeDock)
            settle(current)
        }
    }

    /** 놓은 자리를 저장함. 항목이 홈 화면과 하단 바 사이를 오갔으면 true. */
    private fun commit(current: Drag): Boolean {
        val home = current.home
        val hotseat = current.hotseat
        val dock = current.plan.dock
        when {
            !current.fromDock && dock == null -> save(requireNotNull(home), places(home, current.plan.slots))
            !current.fromDock -> {
                // 남는 항목은 지금 보이는 자리에 그대로 둠.
                save(requireNotNull(home), places(home, current.plan.slots, without = current.view))
                LauncherLandscapeDock.insert(current.launcher, requireNotNull(hotseat), current.view, current.dockViews, requireNotNull(dock))
                return true
            }
            dock != null -> LauncherLandscapeDock.reorder(current.launcher, requireNotNull(hotseat),
                current.dockViews.toMutableList().apply { add(dock, current.view) })
            else -> {
                val page = requireNotNull(home).page
                val slot = current.plan.slots[current.index]
                val cell = requireNotNull(LauncherRotationRules.portraitCell(page.items, slot, page.home.columns, page.home.rows))
                save(home, places(home, current.plan.slots) +
                    LauncherRotationRules.SavedSlot(requireNotNull(id(current.view)), cell.x, cell.y, slot.x, slot.y))
                LauncherLandscapeDock.takeOut(current.launcher, requireNotNull(hotseat), current.view, current.dockViews, home.screen, cell.x, cell.y)
                return true
            }
        }
        return false
    }

    private fun afterLayout(current: Drag) {
        val view = current.view
        val observer = view.rootView.viewTreeObserver
        view.requestLayout()
        observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            private var tries = 0
            override fun onPreDraw(): Boolean {
                if ((view.isLayoutRequested || view.width <= 0) && ++tries < 5) return true
                val alive = view.rootView.viewTreeObserver
                if (alive.isAlive) alive.removeOnPreDrawListener(this)
                if (drag != null) return true
                stick(current)
                settle(current)
                return true
            }
        })
    }

    /** 놓은 항목을 자리로 부드럽게 보내고 띄운 효과를 없앰. */
    private fun settle(current: Drag) {
        val view = current.view
        val scale = LauncherLandscapeLayout.restingScale(view)
        view.animate().cancel()
        view.animate().translationX(0f).translationY(0f).scaleX(scale).scaleY(scale).setDuration(MOVE_MS)
            .withEndAction { lower(current) }.start()
    }

    private fun lower(current: Drag) {
        val view = current.view
        if (isDragging(view)) return
        view.translationZ = 0f
        if (drag?.layer !== current.layer) current.layer?.translationZ = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.outlineSpotShadowColor = current.spotColor
            view.outlineAmbientShadowColor = current.ambientColor
        }
    }

    /** 세로로 돌아가거나 페이지가 바뀌면 옮기기를 바로 끝냄. */
    fun cancel() {
        val current = drag ?: return
        current.view.removeCallbacks(current.apply)
        drag = null
        for (view in current.home?.page?.views.orEmpty() + current.dockViews + current.view) {
            view.animate().cancel()
            view.translationX = 0f
            view.translationY = 0f
        }
        val scale = LauncherLandscapeLayout.restingScale(current.view)
        current.view.scaleX = scale
        current.view.scaleY = scale
        lower(current)
        current.hotseat?.let { it.post(it::requestLayout) }
        HookLog.i(TAG, "Landscape drag: stopped, the page changed")
    }
}
