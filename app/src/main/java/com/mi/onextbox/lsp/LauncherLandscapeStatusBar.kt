package com.mi.onextbox.lsp

import android.app.Activity
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsController
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * 가로에서 런처의 상태 표시줄을 숨김 (홈 화면, 앱 보관함). 세로로 돌아가면 다시 보임. 다른 앱에는 영향 없음.
 *
 * 숨긴 상태 표시줄은 터치를 받지 못하므로, 화면 위쪽 끝에서 아래로 쓸면 순정 홈 화면의 "아래로 쓸어 알림 열기"와
 * 같은 길(StatusBarTouchController)로 터치를 시스템에 넘겨 알림 창과 제어 센터가 그대로 열리게 함.
 */
internal object LauncherLandscapeStatusBar {
    private const val TAG = "ONextBox-Launcher"
    private const val PULL_CONTROLLER = "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController"

    /** 상태 표시줄을 숨긴 런처. */
    @Volatile private var hiddenFor: WeakReference<Activity>? = null
    private var behavior = 0

    /** 위쪽 끝에서 시작한 터치. 시스템에 넘기기로 하면 [claimed]. */
    private class Pull(val down: MotionEvent, val controller: Any) { var claimed = false }
    private var pull: Pull? = null

    fun install(loader: ClassLoader): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        // 순정은 화면 상태가 바뀔 때마다 여러 곳에서 상태 표시줄을 다시 보이게 하므로, 보이게 하는 함수 하나를 막음.
        val show = ModernHookBridge.hookAllMethods(ModernReflect.findClass("android.view.InsetsController", loader), "show",
            HookInterceptor(before = { call -> keepHidden(call) }))
        val touch = ModernHookBridge.hookAllMethods(ModernReflect.findClass("com.android.launcher3.OplusDragLayer", loader),
            "dispatchTouchEvent", HookInterceptor(before = { call -> onTouch(call) }))
        if (show.isEmpty() || touch.isEmpty()) {
            HookLog.w(TAG, "Landscape status bar: show=${show.size}, touch=${touch.size}")
        }
        return show.size + touch.size
    }

    private fun wanted(launcher: Activity) =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && LauncherLandscapeLayout.landscape(launcher) && !launcher.isInMultiWindowMode

    /** 가로 홈 화면에서 상태 표시줄을 쓰지 않는지. */
    fun hidden(): Boolean = LauncherLandscapeLayout.launcher()?.let(::wanted) == true

    /** 화면 방향에 맞춰 숨기거나 되돌림. 이미 맞으면 아무것도 하지 않음. [force] = 숨김을 다시 요청함. */
    fun sync(launcher: Activity, force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val hide = wanted(launcher)
        val was = hiddenFor?.get() === launcher
        if (hide == was && !(hide && force)) return
        if (launcher.window?.peekDecorView() == null) return
        val controller = launcher.window.insetsController ?: return
        if (hide) {
            if (!was) behavior = controller.systemBarsBehavior
            hiddenFor = WeakReference(launcher)
            // 위쪽 끝을 쓸어도 상태 표시줄이 계속 남지 않고 잠시 뒤 다시 숨음.
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsets.Type.statusBars())
        } else {
            hiddenFor = null
            controller.systemBarsBehavior = behavior
            controller.show(WindowInsets.Type.statusBars())
        }
        if (hide != was) HookLog.i(TAG, "Landscape status bar: ${if (hide) "hidden" else "shown again"}")
    }

    private fun keepHidden(call: HookCall) {
        val launcher = hiddenFor?.get() ?: return
        val types = call.argOrNull(0) as? Int ?: return
        val status = WindowInsets.Type.statusBars()
        if (types and status == 0 || !wanted(launcher) || launcher.window?.insetsController !== call.thisObject) return
        val rest = types and status.inv()
        if (rest == 0) call.result = null else call[0] = rest
    }

    // ── 위쪽 끝에서 아래로 쓸기 ──

    private fun onTouch(call: HookCall) {
        val event = call.argOrNull(0) as? MotionEvent ?: return
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            drop()
            val layer = call.thisObject as? View ?: return
            if (hidden() && event.y <= edge(layer)) controller(layer)?.let { pull = Pull(MotionEvent.obtain(event), it) }
            return
        }
        val current = pull ?: return
        val ended = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        if (current.claimed) {
            send(current, event)
            if (ended) drop()
            call.result = true
            return
        }
        val dx = event.x - current.down.x
        val dy = event.y - current.down.y
        val slop = ViewConfiguration.get((call.thisObject as View).context).scaledTouchSlop
        when {
            ended || event.pointerCount > 1 || LauncherLandscapeDrag.active() || abs(dx) > slop && abs(dx) >= dy -> drop()
            event.actionMasked == MotionEvent.ACTION_MOVE && dy > slop && dy > abs(dx) -> {
                current.claimed = true
                HookLog.i(TAG, "Landscape status bar: pulled down from the top at x=${event.x.toInt()}")
                send(current, current.down)
                send(current, event)
                // 눌린 아이콘과 목록에는 취소로 보임.
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                call[0] = cancel
                call.onExit { cancel.recycle() }
            }
        }
    }

    private fun drop() {
        pull?.down?.recycle()
        pull = null
    }

    /** 상태 표시줄이 있던 높이. */
    private fun edge(view: View): Int {
        val height = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top ?: 0
        } else 0
        return height.takeIf { it > 0 } ?: (36 * view.resources.displayMetrics.density).toInt()
    }

    private fun send(current: Pull, event: MotionEvent) {
        runCatching { ModernReflect.callMethod(current.controller, "dispatchTouchEvent", event) }
            .onFailure { HookLog.w(TAG, "Landscape status bar: pull down could not be passed on", it) }
    }

    /** 순정 홈 화면의 아래로 쓸기 처리. 이름이 바뀌는 클래스라 부모 이름으로 찾음. */
    private fun controller(layer: View): Any? = runCatching {
        (ModernReflect.getObjectField(layer, "mControllers") as? Array<*>)?.firstOrNull { item ->
            item != null && generateSequence<Class<*>>(item.javaClass) { it.superclass }.any { it.name == PULL_CONTROLLER }
        }
    }.getOrNull().also {
        if (it == null) LauncherLandscapeLayout.logOnce("pull", "Landscape status bar: stock pull-down handler not found")
    }
}
