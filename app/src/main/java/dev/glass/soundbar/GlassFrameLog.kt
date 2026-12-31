package dev.glass.soundbar

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.View
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * Reports slow Control Center frames to the module's LSPosed log, with the time each step took. A recording of the
 * screen only shows that a frame was late, not whether the views, the render thread or the GPU held it up.
 */
internal object GlassFrameLog {
    private const val TAG = "GlassSoundbar"
    /** Three frames at 120 Hz. Shorter delays are hard to see. */
    internal const val SLOW_MS = 25f
    private const val MAX_LINES = 60
    private const val GAP_MS = 250L
    /** Frames long after the last glass drawing have another cause. */
    private const val RECENT_MS = 200L

    private var root: WeakReference<View>? = null
    /** The renderer keeps only a weak hold on some releases, so both stay here. */
    private var renderer: Any? = null
    private var observer: Any? = null
    private var stopped = false
    private var lines = 0
    private var lastLine = 0L
    private var suppressed = 0
    @Volatile private var lastDraw = 0L
    @Volatile private var recorded = 0
    @Volatile private var resized = 0
    @Volatile private var largest = ""

    private val handler by lazy { Handler(HandlerThread("GlassFrameLog").apply { start() }.looper) }

    /** Called for each Control Center surface that draws. Everything but the first call per window is a comparison. */
    fun attach(host: View) {
        lastDraw = SystemClock.uptimeMillis()
        if (stopped) return
        val current = host.rootView
        if (root?.get() === current && Reflect.callOrNull(current, "getThreadedRenderer") === renderer) return
        runCatching { observe(current) }.onFailure {
            stopped = true
            ModuleDebugLog.w(TAG, "Slow frame log is not available on this ROM", it)
        }
    }

    /** A surface was recorded again, and [newTexture] tells whether its texture changed size for that. */
    fun onRecorded(width: Int, height: Int, newTexture: Boolean) {
        recorded++
        if (newTexture) {
            resized++
            largest = "${width}x$height"
        }
    }

    private fun observe(current: View) {
        val target = Reflect.callOrNull(current, "getThreadedRenderer") ?: return
        detach()
        val type = Class.forName("android.graphics.HardwareRendererObserver")
        val listenerType = Class.forName("android.graphics.HardwareRendererObserver\$OnFrameMetricsAvailableListener")
        val metrics = FrameMetrics::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val timing = Reflect.field(metrics, "mTimingData") as LongArray
        val listener = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType), InvocationHandler { proxy, method, args ->
            when (method.name) {
                "onFrameMetricsAvailable" -> { runCatching { onFrame(metrics) }; null }
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "GlassFrameLog"
                else -> null
            }
        })
        val created = type.getDeclaredConstructor(
            listenerType, LongArray::class.java, Handler::class.java, java.lang.Boolean.TYPE,
        ).apply { isAccessible = true }.newInstance(listener, timing, handler, false)
        Reflect.call(target, "addObserver", created)
        root = WeakReference(current)
        renderer = target
        observer = created
        ModuleDebugLog.i(TAG, "Slow frame log started: frames over ${SLOW_MS.toInt()} ms, at most $MAX_LINES lines")
    }

    private fun detach() {
        val old = renderer
        val added = observer
        if (old != null && added != null) runCatching { Reflect.call(old, "removeObserver", added) }
        root = null
        renderer = null
        observer = null
    }

    private fun onFrame(metrics: FrameMetrics) {
        val now = SystemClock.uptimeMillis()
        if (now - lastDraw > RECENT_MS) {
            recorded = 0
            resized = 0
            return
        }
        fun ms(id: Int) = metrics.getMetric(id) / 1_000_000f
        val total = ms(FrameMetrics.TOTAL_DURATION)
        // The first frame of a window is always slow.
        if (total >= SLOW_MS && metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
            if (lines >= MAX_LINES || now - lastLine < GAP_MS) {
                suppressed++
            } else {
                lines++
                lastLine = now
                ModuleDebugLog.i(
                    TAG,
                    line(
                        total, ms(FrameMetrics.UNKNOWN_DELAY_DURATION),
                        ms(FrameMetrics.INPUT_HANDLING_DURATION) + ms(FrameMetrics.ANIMATION_DURATION) +
                            ms(FrameMetrics.LAYOUT_MEASURE_DURATION) + ms(FrameMetrics.DRAW_DURATION),
                        ms(FrameMetrics.SYNC_DURATION), ms(FrameMetrics.COMMAND_ISSUE_DURATION),
                        ms(FrameMetrics.SWAP_BUFFERS_DURATION), ms(FrameMetrics.GPU_DURATION),
                        recorded, resized, largest, suppressed,
                    ),
                )
                suppressed = 0
            }
        }
        recorded = 0
        resized = 0
    }

    internal fun line(
        total: Float, wait: Float, views: Float, sync: Float, commands: Float, swap: Float, gpu: Float,
        recorded: Int, resized: Int, largest: String, skipped: Int,
    ): String = buildString {
        append("Slow frame: ").append(total.toInt()).append(" ms (wait ").append(wait.toInt())
        append(", views ").append(views.toInt()).append(", sync ").append(sync.toInt())
        append(", commands ").append(commands.toInt()).append(", swap ").append(swap.toInt())
        append(", gpu ").append(gpu.toInt()).append("); glass recorded ").append(recorded)
        append(", new textures ").append(resized)
        if (resized > 0) append(" (last ").append(largest).append(')')
        if (skipped > 0) append("; ").append(skipped).append(" more slow frames not listed")
    }
}
