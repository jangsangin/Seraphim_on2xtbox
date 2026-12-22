package com.mi.onextbox.lsp.compat

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import com.mi.onextbox.diagnostics.RuntimeDiagnostics
import com.mi.onextbox.diagnostics.SafeModePolicy
import com.mi.onextbox.lsp.HookLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** The crash observer must remain outside the feature gate, including during safe mode. */
internal object SafeModeRuntime {
    private const val TAG = "ONextBox-SafeMode"
    @Volatile private var automaticBlocked = false
    private var file: AtomicFile? = null
    private var state: SafeModePolicy.State? = null
    private val recorded = AtomicBoolean(false)
    private val reported = AtomicBoolean(false)
    private var initialized = false
    private var scopeName = ""

    val blocked: Boolean get() = HookConfigSnapshot.controlBoolean(SafeModePolicy.MANUAL, false) ||
        (automaticBlocked && HookConfigSnapshot.controlBoolean(SafeModePolicy.AUTOMATIC, true))

    fun initialize(process: String, system: Boolean) {
        if (initialized) return
        initialized = true
        val scope = SafeModePolicy.scope(process, system) ?: return
        scopeName = scope
        runCatching {
            val boot = bootIdentity()
            check(boot.isNotBlank()) { "Boot identity unavailable" }
            val directory = if (system) File("/data/system/onextbox-safe-mode") else
                File("/data/user_de/${Process.myUid() / 100000}/$scope/files/onextbox-safe-mode")
            check(directory.isDirectory || directory.mkdirs()) { "Crash state directory unavailable" }
            val storage = AtomicFile(File(directory, "state.json"))
            val previous = runCatching {
                val json = JSONObject(storage.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
                val times = json.optJSONArray("crashes") ?: JSONArray()
                val starts = json.optJSONArray("starts") ?: JSONArray()
                SafeModePolicy.State(json.getString("boot"), List(times.length()) { times.getLong(it) }, json.optBoolean("blocked"),
                    List(starts.length()) { starts.getLong(it) })
            }.getOrNull()
            val wasBlocked = previous?.takeIf { it.boot == boot }?.blocked == true
            state = SafeModePolicy.start(SafeModePolicy.forBoot(previous, boot), SystemClock.elapsedRealtime()) { from, to ->
                requestedExits(scope, from, to)
            }
            if (state!!.blocked && !wasBlocked) Log.w("ONextBox-SafeMode", "$scope restarted ${state!!.starts.size} times in " +
                "${SafeModePolicy.WINDOW_MS / 1000}s; feature hooks blocked until reboot")
            if (wasBlocked && !state!!.blocked) HookLog.i(TAG, "$scope protection released: its restarts were requested, not a crash loop")
            file = storage
            automaticBlocked = state!!.blocked
            save()
            RuntimeDiagnostics.event("safe_mode", scope, if (automaticBlocked) "Automatic protection active (starts=${state!!.starts.size}, crashes=${state!!.crashes.size}); reboot to clear" else "Crash protection ready")
            val handler = com.mi.onextbox.lsp.HostClassLookup.load("com.android.internal.os.RuntimeInit\$KillApplicationHandler")
            val method = handler.getDeclaredMethod("uncaughtException", Thread::class.java, Throwable::class.java)
            method.isAccessible = true
            ModernHotReloadSession.install(method) { chain ->
                runCatching { recordCrash(chain.args.getOrNull(1) as? Throwable) }
                chain.proceed()
            }
        }.onFailure {
            Log.w("ONextBox-SafeMode", "Crash protection unavailable in $scope", it)
            RuntimeDiagnostics.event("safe_mode", scope, "Protection unavailable: ${it.javaClass.simpleName}")
        }
    }

    /** Called where feature hooks are skipped, so the LSPosed log says why a scope has none. */
    fun reportBlocked(packageName: String) {
        if (!blocked || !reported.compareAndSet(false, true)) return
        val current = state
        HookLog.w(TAG, if (automaticBlocked) "Automatic protection: feature hooks skipped in $packageName until reboot " +
            "(starts=${current?.starts?.size}, crashes=${current?.crashes?.size})"
        else "Safe mode is on: feature hooks skipped in $packageName")
    }

    /**
     * Exits of [scope] between two elapsedRealtime stamps that a person or the app asked for. No Application exists
     * this early, so the activity service is asked directly. A failure counts nothing and leaves protection as is.
     */
    private fun requestedExits(scope: String, from: Long, to: Long): Int {
        if (scope == "system") return 0
        return runCatching {
            val service = checkNotNull(ActivityManager::class.java.getMethod("getService").invoke(null))
            val slice = service.javaClass.methods.single {
                it.name == "getHistoricalProcessExitReasons" && it.parameterCount == 4
            }.invoke(service, scope, 0, 0, Process.myUid() / 100000)
            val records = slice?.javaClass?.getMethod("getList")?.invoke(slice) as? List<*> ?: return@runCatching 0
            val bootWallClock = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            records.filterIsInstance<ApplicationExitInfo>().count {
                it.processName == scope && it.timestamp - bootWallClock in from..to &&
                    SafeModePolicy.isRequestedExit(it.reason, it.status)
            }
        }.onFailure { HookLog.w(TAG, "Exit history unavailable in $scope", it) }.getOrDefault(0)
    }

    @Synchronized private fun recordCrash(error: Throwable?) {
        if (blocked || !HookConfigSnapshot.isAvailable ||
            !HookConfigSnapshot.controlBoolean(SafeModePolicy.AUTOMATIC, true) || !recorded.compareAndSet(false, true)) return
        state = SafeModePolicy.crash(state ?: return, SystemClock.elapsedRealtime())
        automaticBlocked = state!!.blocked
        save()
        RuntimeDiagnostics.event("safe_mode", scopeName, "count=${state!!.crashes.size}; blocked=$automaticBlocked; ${error?.javaClass?.name}")
    }

    private fun save() {
        val current = state ?: return
        val storage = file ?: return
        val json = JSONObject().put("boot", current.boot).put("blocked", current.blocked)
            .put("crashes", JSONArray(current.crashes)).put("starts", JSONArray(current.starts))
        val output = storage.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            storage.finishWrite(output)
        } catch (error: Throwable) {
            storage.failWrite(output)
            throw error
        }
    }

    private fun bootIdentity(): String = runCatching {
        File("/proc/sys/kernel/random/boot_id").readText().trim()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: runCatching {
        com.mi.onextbox.lsp.HostClassLookup.load("android.os.SystemProperties").getMethod("get", String::class.java)
            .invoke(null, "ro.runtime.firstboot") as String
    }.getOrDefault("")
}
