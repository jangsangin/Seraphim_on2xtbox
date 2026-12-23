package com.mi.onextbox.lsp

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** 홈 화면 회전을 처음 켤 때 런처의 홈 배치 데이터베이스를 한 번 복사해 둠. */
internal object LauncherHomeBackup {
    private const val TAG = "ONextBox-Launcher"
    private const val FOLDER = "onextbox_home_backup"
    private var started = false

    @Synchronized
    fun runOnce(context: Context) {
        val app = context.applicationContext
        if (started) return
        started = true
        thread(name = "onextbox-home-backup") {
            runCatching {
                val folder = File(app.filesDir, FOLDER)
                if (!folder.list().isNullOrEmpty()) return@runCatching
                val target = File(folder, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()))
                // 홈 배치는 launcher*.db (모드·격자별로 하나씩). 아이콘 캐시는 다시 만들어지므로 제외.
                val files = app.databaseList().filter { it.startsWith("launcher") && ".db" in it }.map(app::getDatabasePath)
                if (files.isEmpty()) {
                    HookLog.w(TAG, "Home backup: no launcher database found in ${app.databaseList().joinToString()}")
                    return@runCatching
                }
                check(target.mkdirs()) { "cannot create $target" }
                runCatching { files.forEach { it.copyTo(File(target, it.name), overwrite = true) } }
                    .onFailure { target.deleteRecursively() }.getOrThrow()
                HookLog.i(TAG, "Home backup: ${files.joinToString { "${it.name}(${it.length()})" }} -> $target")
            }.onFailure { HookLog.w(TAG, "Home backup failed", it) }
        }
    }
}
