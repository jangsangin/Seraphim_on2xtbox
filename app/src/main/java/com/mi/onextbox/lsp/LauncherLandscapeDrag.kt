package com.mi.onextbox.lsp

import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.mi.onextbox.lsp.LauncherRotationRules.Cell
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 가로 홈 화면에서 아이콘, 폴더, 위젯 옮기기.
 *
 * 순정 옮기기는 칸을 세로 배치(데이터베이스)에 저장하므로 쓰지 않음. 가로에서 옮긴 자리는 ONextBox 가 페이지마다 따로
 * 저장하고, 세로 배치는 바뀌지 않음. 길게 누르면 손가락을 따라오고, 놓으면 가장 가까운 칸에 들어가며 있던 항목은 비켜 줌.
 * 같은 페이지 안에서만 옮김: 어느 페이지에 있는지는 세로와 함께 쓰는 값이기 때문.
 */
internal object LauncherLandscapeDrag {
    private const val TAG = "ONextBox-Launcher"
    private const val PREFS = "onextbox_home_rotation"
    private const val HOVER_MS = 120L
    private const val MOVE_MS = 180L

    private class Drag(
        val content: ViewGroup, val view: View, val index: Int, val page: LauncherLandscapeLayout.Page,
        val base: List<Cell>, val screen: Int, val spotColor: Int, val ambientColor: Int,
    ) {
        /** 지금 보여 주는 배치. 놓으면 저장됨. */
        var slots = base
        /** 손가락이 가리키는 배치 (잠시 머물러야 [slots] 가 됨). */
        var wanted = base
        var grabX = Float.NaN
        var grabY = Float.NaN
        var centerX = 0f
        var centerY = 0f
        /** 눌린 아이콘에게 취소를 보냈는지. */
        var claimed = false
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

    fun isDragging(view: View) = drag?.view === view

    // ── 저장 ──

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun id(view: View): Int? = view.tag?.let { tag -> runCatching { ModernReflect.getIntField(tag, "id") }.getOrNull() }

    private fun screenId(views: List<View>): Int? = views.firstNotNullOfOrNull { view ->
        view.tag?.let { tag -> runCatching { ModernReflect.getIntField(tag, "screenId") }.getOrNull() }
    }

    /** 순정 순서 [slots] 에 옮기는 중이거나 저장된 자리를 입힘. [columns]×[rows] 는 가로 칸 수. */
    fun ownSlots(content: ViewGroup, views: List<View>, items: List<Cell>, slots: List<Cell>, columns: Int, rows: Int): List<Cell> {
        drag?.takeIf { it.content === content }?.let { current ->
            if (current.page.views == views && current.page.items == items) return current.slots
            // 옮기는 동안 페이지 내용이 바뀜.
            content.post { cancel(content) }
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

    private fun save(current: Drag) {
        val places = current.page.views.mapIndexedNotNull { index, view ->
            val item = current.page.items[index]
            id(view)?.let { LauncherRotationRules.SavedSlot(it, item.x, item.y, current.slots[index].x, current.slots[index].y) }
        }
        val text = LauncherRotationRules.formatSlots(places)
        synchronized(cache) { cache[current.screen] = text }
        prefs(current.view.context).edit().putString("slots:${current.screen}", text).apply()
    }

    // ── 옮기기 ──

    private fun begin(pressed: View): Boolean {
        val (content, view) = LauncherLandscapeLayout.homeItem(pressed) ?: return false
        drag?.let { finish(it, keep = false) }
        val page = LauncherLandscapeLayout.page(content) ?: return false
        val index = page.views.indexOf(view)
        val screen = screenId(page.views)
        if (index < 0 || screen == null || id(view) == null) return false
        val colored = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val current = Drag(content, view, index, page, page.slots, screen,
            if (colored) view.outlineSpotShadowColor else 0, if (colored) view.outlineAmbientShadowColor else 0)
        val place = page.place(index)
        current.centerX = place.left + place.width / 2f
        current.centerY = place.top + place.height / 2f
        drag = current
        // 다른 항목 위로 떠 보이게 함. 그림자는 없음.
        if (colored) { view.outlineSpotShadowColor = 0; view.outlineAmbientShadowColor = 0 }
        view.translationZ = 40f
        val lifted = LauncherLandscapeLayout.restingScale(view) * 1.08f
        view.animate().cancel()
        view.animate().scaleX(lifted).scaleY(lifted).setDuration(MOVE_MS).start()
        HookLog.i(TAG, "Landscape drag: start ${view.javaClass.simpleName} on page $screen at ${page.slots[index]}")
        return true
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
        current.content.removeCallbacks(current.apply)
        if (next != current.slots) current.content.postDelayed(current.apply, HOVER_MS)
    }

    /** 배치가 바뀌어도 항목이 손가락 아래에 남게 함. */
    private fun stick(current: Drag) {
        val view = current.view
        view.translationX = current.centerX - current.page.originX - view.left - view.width / 2f
        view.translationY = current.centerY - current.page.originY - view.top - view.height / 2f
    }

    /** 손가락 위치에서 가장 가까운 칸에 놓은 배치. 비켜 줄 자리가 없으면 원래 배치. */
    private fun target(current: Drag): List<Cell> {
        val page = current.page
        val own = current.base[current.index]
        val spot = (0..page.rows - own.spanY).flatMap { y -> (0..page.columns - own.spanX).map { x -> own.copy(x = x, y = y) } }
            .minByOrNull {
                val place = page.place(current.index, it)
                hypot(place.left + place.width / 2f - current.centerX, place.top + place.height / 2f - current.centerY)
            } ?: return current.base
        if (spot == own) return current.base
        return LauncherRotationRules.moveSlot(current.base, current.index, spot.x, spot.y, page.columns, page.rows) ?: current.base
    }

    /** 다른 항목을 새 자리로 부드럽게 옮김. */
    private fun show(current: Drag, slots: List<Cell>) {
        if (slots == current.slots) return
        val before = current.page.views.map { it.left + it.translationX to it.top + it.translationY }
        current.slots = slots
        LauncherLandscapeLayout.relayout(current.content)
        current.page.views.forEachIndexed { index, view ->
            if (view === current.view) return@forEachIndexed
            val x = before[index].first - view.left
            val y = before[index].second - view.top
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
        current.content.removeCallbacks(current.apply)
        show(current, if (keep) current.wanted else current.base)
        if (keep && current.slots != current.base) save(current)
        drag = null
        val view = current.view
        // 옮기는 동안 미뤄 둔 크기까지 맞춤.
        LauncherLandscapeLayout.relayout(current.content)
        val scale = LauncherLandscapeLayout.restingScale(view)
        view.animate().cancel()
        view.animate().translationX(0f).translationY(0f).scaleX(scale).scaleY(scale).setDuration(MOVE_MS).withEndAction { settle(current) }.start()
        HookLog.i(TAG, "Landscape drag: ${if (keep) "dropped" else "cancelled"} at ${current.slots[current.index]} on page ${current.screen}")
    }

    private fun settle(current: Drag) {
        val view = current.view
        if (isDragging(view)) return
        view.translationZ = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.outlineSpotShadowColor = current.spotColor
            view.outlineAmbientShadowColor = current.ambientColor
        }
    }

    /** 세로로 돌아가거나 페이지가 바뀌면 옮기기를 바로 끝냄. */
    fun cancel(content: ViewGroup) {
        val current = drag?.takeIf { it.content === content } ?: return
        current.content.removeCallbacks(current.apply)
        drag = null
        for (view in current.page.views) {
            view.animate().cancel()
            view.translationX = 0f
            view.translationY = 0f
        }
        val scale = LauncherLandscapeLayout.restingScale(current.view)
        current.view.scaleX = scale
        current.view.scaleY = scale
        settle(current)
        HookLog.i(TAG, "Landscape drag: stopped, the page changed")
    }
}
