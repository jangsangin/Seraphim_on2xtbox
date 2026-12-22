package com.mi.onextbox.lsp

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetHostView
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * Closing the Google app (back, home key or swipe up) shrinks it into the search bar or the home
 * screen widget it was opened from, instead of the middle of the screen.
 *
 * Behaviour ported from Rove24's "OPlus Google Search Box" (Apache-2.0). Launcher 17.6.x drops the
 * bottom bar on purpose: Launcher.getFirstMatchForAppClose returns null for it. Every close path
 * (findLauncherView for back/close, findWorkspaceView for the swipe) asks that one method, and the
 * launcher derives the target rect, the widget layer and the hidden view from its answer, so
 * answering it is enough. All hooked members keep their names in 17.6.3 and 17.6.5.
 */
internal object LauncherSearchReturnAnimation {
    private const val TAG = "LauncherSearchReturn"
    private const val GOOGLE_PKG = "com.google.android.googlequicksearchbox"
    private const val CONTAINER = "com.android.launcher.bottomsearch.BottomSearchBoxContainerView"
    private const val WIDGET_HOST = "com.android.launcher3.widget.CustomLauncherAppWidgetHostView"
    private const val INTERACTION = "com.android.launcher3.uioverrides.QuickstepInteractionHandler"

    /** One close asks several times, and the launcher forgets the opener after its first answer. */
    const val SAME_CLOSE_MS = 1000L

    enum class Target { NATIVE, WIDGET, BAR }

    private var openedWidget = WeakReference<View>(null)
    private var lastTarget = Target.NATIVE
    private var lastTargetAt = 0L

    private fun enabled() =
        LspConfig.getLauncherSearchBarModeXposed() == LspConfig.LAUNCHER_SEARCH_BAR_MODE_INTERNATIONAL

    /**
     * A view the launcher found itself (app icon, widget) wins, except while the same close already
     * went to the bar: the launcher would then jump to the Google icon mid-animation.
     */
    fun choose(nativeFound: Boolean, widgetReady: Boolean, barReady: Boolean, sameCloseToBar: Boolean): Target = when {
        barReady && sameCloseToBar -> Target.BAR
        nativeFound -> Target.NATIVE
        widgetReady -> Target.WIDGET
        barReady -> Target.BAR
        else -> Target.NATIVE
    }

    fun hook(loader: ClassLoader) {
        SystemUiHookActivation.installReversible(TAG, setOf("launcher_taskbar_search_box"), ::enabled) {
            runCatching { hookCloseTarget(loader) }
                .onFailure { HookLog.w(TAG, "Search return animation unavailable", it) }
            runCatching { hookWidgetOpen(loader) }
                .onFailure { HookLog.w(TAG, "Search widget tracking unavailable", it) }
            runCatching { hookBarRadius(loader) }
                .onFailure { HookLog.w(TAG, "Search bar corner radius unavailable", it) }
            HotReloadLifecycle.register("$TAG:state", detach = ::reset)
        }
    }

    private fun reset() {
        openedWidget = WeakReference(null)
        lastTarget = Target.NATIVE
        lastTargetAt = 0L
    }

    private fun hookCloseTarget(loader: ClassLoader) {
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        val container = loader.loadClass(CONTAINER)
        val searchWidget = container.getMethod("getSearchBoxWidgetView")
        val dragLayer = launcher.getMethod("getDragLayer")
        val backToAllApps = launcher.getMethod("isBackToAllApps")
        val closeTarget = launcher.declaredMethods.single { it.name == "getFirstMatchForAppClose" && !it.isBridge }

        fun bar(activity: Any): View? {
            val layer = dragLayer.invoke(activity) as? ViewGroup ?: return null
            val box = (0 until layer.childCount).map(layer::getChildAt).firstOrNull(container::isInstance)
                ?.takeIf { it.visibility != View.GONE } ?: return null
            return (searchWidget.invoke(box) as? AppWidgetHostView)?.takeIf { isGoogle(it) && isLaidOut(it) }
        }

        ModernHookRegistry.installFast("$TAG:closeTarget", closeTarget) { chain ->
            val native = chain.proceed()
            if (chain.args.none { it == GOOGLE_PKG } || !enabled()) return@installFast native
            runCatching {
                val activity = chain.thisObject as Activity
                // Returning to the app drawer or the category page keeps the launcher's own answer.
                if (backToAllApps.invoke(activity) == true) return@runCatching native
                val now = SystemClock.uptimeMillis()
                val sameClose = now - lastTargetAt < SAME_CLOSE_MS
                // The tracked widget belongs to one close; a later launch may come from elsewhere.
                if (lastTargetAt != 0L && !sameClose) openedWidget = WeakReference(null)
                val widget = openedWidget.get()?.takeIf { isLaidOut(it) && isOnScreen(it) }
                val bar = bar(activity)
                val target = choose(native != null, widget != null, bar != null, sameClose && lastTarget == Target.BAR)
                if (!sameClose || target != lastTarget) {
                    HookLog.i(TAG, "Google app close target: $target (native=${native?.javaClass?.simpleName}, " +
                        "widget=${widget != null}, bar=${bar?.run { "${width}x$height" }})")
                    lastTargetAt = now
                }
                lastTarget = target
                when (target) {
                    Target.WIDGET -> widget
                    Target.BAR -> bar
                    Target.NATIVE -> native
                }
            }.onFailure { HookLog.w(TAG, "Google app close target failed", it) }.getOrDefault(native)
        }
        HookLog.i(TAG, "Search return animation installed")
    }

    /** Remembers the home screen Google widget that opened the app; the bar is the default. */
    private fun hookWidgetOpen(loader: ClassLoader) {
        val interaction = loader.loadClass(INTERACTION).getDeclaredMethod(
            "onInteraction", View::class.java, PendingIntent::class.java,
            RemoteViews.RemoteResponse::class.java,
        )
        ModernHookRegistry.installFast("$TAG:widgetOpen", interaction) { chain ->
            runCatching {
                val host = generateSequence(chain.getArg(0) as? View) { it.parent as? View }
                    .firstOrNull { it is AppWidgetHostView } as AppWidgetHostView?
                if (host != null) {
                    openedWidget = WeakReference(host.takeIf { isGoogle(it) && !isInBar(it) })
                    lastTarget = Target.NATIVE
                    lastTargetAt = 0L
                }
            }.onFailure { HookLog.w(TAG, "Google widget open not tracked", it) }
            chain.proceed()
        }
    }

    /** The bar is a pill; the launcher's own estimate is the app icon radius. */
    private fun hookBarRadius(loader: ClassLoader) {
        val radius = loader.loadClass(WIDGET_HOST).getDeclaredMethod("getWidgetCornerRadius")
        ModernHookRegistry.installFast("$TAG:barRadius", radius) { chain ->
            val view = chain.thisObject as? AppWidgetHostView
            if (view == null || view.height <= 0 || !isInBar(view) || !isGoogle(view) || !enabled()) {
                chain.proceed()
            } else {
                (view.height / 2f).roundToInt()
            }
        }
    }

    private fun isGoogle(host: AppWidgetHostView) = host.appWidgetInfo?.provider?.packageName == GOOGLE_PKG

    private fun isInBar(view: View) =
        generateSequence(view.parent as? View) { it.parent as? View }.any { it.javaClass.name == CONTAINER }

    private fun isLaidOut(view: View) = view.isAttachedToWindow && view.width > 0 && view.height > 0

    /** A widget on another home page has no visible place to return to. */
    private fun isOnScreen(view: View): Boolean {
        val position = IntArray(2).also(view::getLocationInWindow)
        return position[0] + view.width / 2 in 0..view.rootView.width
    }
}
