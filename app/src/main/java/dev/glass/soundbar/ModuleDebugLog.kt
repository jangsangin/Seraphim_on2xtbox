package dev.glass.soundbar

import android.content.Context
import android.util.Log
import com.mi.onextbox.lsp.HookLog

/** Sends the glass engine's diagnostics to the module's LSPosed log. */
internal object ModuleDebugLog {
    private const val PREFIX = "ONextBox-ColorGlass"
    @Volatile private var started = false

    fun initialize(context: Context) {
        if (started) return
        started = true
        i("ColorGlass", "Module logging started: process=${context.packageName}; ${DeviceProfile.detectionSummary}")
    }

    /** Verbose output is dropped. Debug output follows the module's own debug logging switch. */
    fun accepts(priority: Int): Boolean = priority >= Log.DEBUG

    fun v(tag: String, message: String) = write(Log.VERBOSE, tag, message, null)
    fun d(tag: String, message: String) = write(Log.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = write(Log.INFO, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = write(Log.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = write(Log.ERROR, tag, message, error)

    fun write(priority: Int, tag: String, message: String, error: Throwable?) {
        if (!accepts(priority)) return
        val line = if (tag == "GlassSoundbar") message else "$tag: $message"
        when (priority) {
            Log.ERROR -> HookLog.e(PREFIX, line, error)
            Log.WARN -> HookLog.w(PREFIX, line, error)
            Log.INFO -> HookLog.i(PREFIX, line, error)
            else -> HookLog.d(PREFIX, line, error)
        }
    }
}
