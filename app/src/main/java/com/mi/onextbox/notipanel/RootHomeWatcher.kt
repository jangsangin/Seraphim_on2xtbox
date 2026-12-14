package com.mi.onextbox.notipanel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.concurrent.thread

/** Detects the foreground app while the sidebar is active and accessibility is unavailable. */
class RootHomeWatcher(private val ctx: Context, private val onPkg: (String) -> Unit) {

    private companion object {
        const val FAST_MS = 250L
        const val SLOW_MS = 750L
        const val SCREEN_OFF_MS = 1000L
    }

    @Volatile private var session: Any? = null
    private var shell: Process? = null
    /** 루트 상태: null=확인 중, true=동작, false=거부됨 */
    @Volatile var rootOk: Boolean? = null
        private set
    var onState: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    val homePkgs: Set<String> by lazy { queryHomePackages(ctx) }

    @Synchronized fun start() {
        if (session != null) return
        val owner = Any()
        session = owner
        thread(name = "root-home-watcher", isDaemon = true) { loop(owner) }
    }

    @Synchronized fun stop() {
        session = null
        main.removeCallbacksAndMessages(null)
        shell?.destroy()
        shell = null
    }

    private fun report(owner: Any, action: () -> Unit) {
        main.post { if (session === owner) action() }
    }

    private fun reportEnd(owner: Any) = report(owner) {
        synchronized(this) {
            if (session !== owner) return@report
            session = null
            rootOk = false
        }
        onState?.invoke()
    }

    private fun loop(owner: Any) {
        val p = runCatching { ProcessBuilder("su").redirectErrorStream(true).start() }.getOrNull()
        if (p == null) {
            reportEnd(owner)
            return
        }
        synchronized(this) {
            if (session !== owner) {
                p.destroy()
                return
            }
            shell = p
        }
        val w = OutputStreamWriter(p.outputStream)
        val r = BufferedReader(InputStreamReader(p.inputStream))
        val pm = ctx.getSystemService(PowerManager::class.java)
        val re = Regex("""u\d+ ([\w.]+)/""")
        var delay = FAST_MS
        var last: String? = null
        try {
            while (session === owner) {
                if (!pm.isInteractive) {
                    // Nothing changes in the foreground while the screen is off.
                    delay = FAST_MS
                    last = null
                    Thread.sleep(SCREEN_OFF_MS)
                    continue
                }
                w.write("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'; echo __END__\n")
                w.flush()
                var line: String?
                var pkg: String? = null
                while (r.readLine().also { line = it } != null) {
                    if (line == "__END__") break
                    if (pkg == null) pkg = re.find(line!!)?.groupValues?.get(1)
                }
                if (line == null) break
                report(owner) {
                    if (rootOk != true) {
                        rootOk = true
                        onState?.invoke()
                    }
                    pkg?.let(onPkg)
                }
                // dumpsys is heavy for system_server: poll fast right after a switch, then back off
                // while the same app stays in front.
                delay = if (pkg != last) FAST_MS else minOf(delay * 2, SLOW_MS)
                last = pkg
                Thread.sleep(delay)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            // Report a lost or denied shell only if its session is still active.
        } finally {
            p.destroy()
            synchronized(this) { if (shell === p) shell = null }
            if (session === owner) reportEnd(owner)
        }
    }
}
