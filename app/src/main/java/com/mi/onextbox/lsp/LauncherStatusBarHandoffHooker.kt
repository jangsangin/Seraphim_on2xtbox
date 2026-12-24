package com.mi.onextbox.lsp

import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernReflect
import java.util.Collections
import java.util.WeakHashMap

/**
 * 가로 홈 화면에서 제어 센터를 여닫을 때 상태 표시줄이 잠깐 보였다가 늦게 사라지지 않게 함 (시스템 UI 쪽).
 *
 * 런처가 상태 표시줄을 숨겨도, 제어 센터가 열려 있는 동안은 제어 센터 창이 상태 표시줄을 다시 보이게 함. 닫힌 뒤 런처에게
 * 돌아갈 때까지 약 0.3초가 걸려 그동안 상태 표시줄이 남음. 그래서 런처가 가로에서 숨긴 동안에는 상태 표시줄 내용과,
 * 제어 센터가 여닫힐 때 그 모양을 따라 그리는 그림(StatusBarFakeFrame)을 그리지 않음. 제어 센터 자체의 윗줄은 그대로.
 */
internal object LauncherStatusBarHandoffHooker {
    private const val TAG = "ONextBox-StatusBar"
    private const val KEY = "$TAG:LauncherHandoff"
    private const val LAUNCHER = "com.android.launcher"
    private const val SYSTEM_UI = "com.android.systemui"
    private const val FAKE = "com.oplus.systemui.seamless.widget."

    private val bars = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** 화면 맨 앞이 상태 표시줄을 숨긴 런처인지. */
    @Volatile private var launcherHides = false

    /**
     * 상태 표시줄을 정하는 창이 바뀔 때의 새 값. 제어 센터와 알림 창(시스템 UI)이 앞에 있는 동안은 그 아래 화면의 값을 유지하고,
     * 다른 앱이 앞에 오면 해제함.
     */
    fun next(current: Boolean, owner: String?, requested: Int, statusBars: Int): Boolean = when (owner) {
        LAUNCHER -> requested and statusBars == 0
        SYSTEM_UI, null -> current
        else -> false
    }

    fun hook(loader: ClassLoader) = SystemUiHookActivation.installReversible(
        KEY, setOf(LauncherFeature.HomeRotation.key), ::enabled,
    ) { install(loader) }

    private fun enabled() = LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation)

    private fun install(loader: ClassLoader) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val queue = ModernReflect.findClass("com.android.systemui.statusbar.CommandQueue", loader)
            val changed = queue.declaredMethods.single { it.name == "onSystemBarAttributesChanged" }
            // (화면, 모양, 영역, 내비게이션 색, 동작, 요청한 막대, 창의 패키지, 여백)
            val types = changed.parameterTypes
            require(types.size == 8 && types[0] == Integer.TYPE && types[5] == Integer.TYPE && types[6] == String::class.java) {
                "onSystemBarAttributesChanged${types.contentToString()}"
            }
            ModernHookRegistry.installFast("$KEY:owner", changed, HookInterceptor(before = { call ->
                if (call.argOrNull(0) == 0) {
                    val owner = call.argOrNull(6) as? String
                    val hides = next(launcherHides, owner, call.argOrNull(5) as Int, WindowInsets.Type.statusBars())
                    if (hides != launcherHides) {
                        launcherHides = hides
                        HookLog.i(TAG, "Launcher status bar: ${if (hides) "hidden by the launcher" else "back to stock"}, window of $owner")
                        main.post(::apply)
                    }
                }
            }))
            val bar = ModernReflect.findClass("com.android.systemui.statusbar.phone.PhoneStatusBarView", loader)
            for (name in listOf("onAttachedToWindow", "onConfigurationChanged")) {
                val method = bar.declaredMethods.single { it.name == name }
                ModernHookRegistry.installFast("$KEY:$name", method, HookInterceptor(after = { call ->
                    (call.thisObject as? View)?.let { view ->
                        bars[view] = true
                        apply(view)
                    }
                }))
            }
            var fakes = 0
            for (name in listOf("StatusBarFakeFrame", "SystemIconFakeFrame", "NotificationFakeFrame")) {
                val method = ModernReflect.findClassIfExists(FAKE + name, loader)?.declaredMethods
                    ?.singleOrNull { it.name == "dispatchDraw" } ?: continue
                ModernHookRegistry.installFast("$KEY:$name", method, HookInterceptor(before = { call ->
                    if (hidden(call.thisObject as? View)) call.result = null
                }))
                fakes++
            }
            HookLog.i(TAG, "Launcher status bar: hooks ok, copies=$fakes")
        }.onFailure { HookLog.w(TAG, "Launcher status bar: hooks unavailable, stock timing kept", it) }
    }

    /** 세로에서는 항상 순정 그대로. */
    private fun hidden(view: View?): Boolean = launcherHides && view != null &&
        view.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun apply() = synchronized(bars) { bars.keys.toList() }.forEach(::apply)

    /** 순정은 이 뷰의 alpha 를 쓰므로 따로 곱해지는 transitionAlpha 를 씀. */
    private fun apply(view: View) {
        val alpha = if (hidden(view)) 0f else 1f
        if (view.transitionAlpha != alpha) view.transitionAlpha = alpha
    }
}
