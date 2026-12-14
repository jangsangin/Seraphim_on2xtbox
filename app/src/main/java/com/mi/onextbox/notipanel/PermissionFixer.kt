package com.mi.onextbox.notipanel

import android.content.Context
import com.mi.onextbox.ui.common.ShellLogger
import com.topjohnwu.superuser.Shell
import kotlin.concurrent.thread

/**
 * 재부팅 등으로 풀린 권한을 다시 켜기 (설정 화면, 부팅, 패널 시작 때).
 * 접근성, 알림 접근, 다른 앱 위에 표시, 알림 표시, 배터리 최적화 제외, 백그라운드 실행 허용.
 */
object PermissionFixer {

    fun script(c: Context): String {
        val pkg = c.packageName
        val a11y = "$pkg/${A11yService::class.java.name}"
        val listener = "$pkg/${NotiListenerService::class.java.name}"
        return """
            cur=${'$'}(settings get secure enabled_accessibility_services)
            case "${'$'}cur" in
              *"$a11y"*) ;;
              ""|null) settings put secure enabled_accessibility_services "$a11y" ;;
              *) settings put secure enabled_accessibility_services "${'$'}cur:$a11y" ;;
            esac
            settings put secure accessibility_enabled 1
            cmd notification allow_listener $listener
            appops set $pkg SYSTEM_ALERT_WINDOW allow
            pm grant $pkg android.permission.POST_NOTIFICATIONS
            dumpsys deviceidle whitelist +$pkg
            cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow
            cmd appops set $pkg RUN_IN_BACKGROUND allow
            pm grant $pkg android.permission.WRITE_SECURE_SETTINGS
            echo __DONE__
        """.trimIndent()
    }

    fun hasSecureSettings(c: Context) =
        c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /** 루트 없이 복구 (보안 설정 쓰기 권한이 있을 때): 접근성 다시 켜기 */
    fun restoreNoRoot(c: Context): Boolean {
        if (!hasSecureSettings(c)) return false
        return runCatching {
            val cr = c.contentResolver
            val comp = "${c.packageName}/${A11yService::class.java.name}"
            val cur = android.provider.Settings.Secure.getString(
                cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            if (!cur.split(':').any { it.equals(comp, true) || it.equals("${c.packageName}/.notipanel.A11yService", true) }) {
                val next = if (cur.isBlank()) comp else "$cur:$comp"
                android.provider.Settings.Secure.putString(
                    cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next
                )
            }
            android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, "1")
            true
        }.getOrDefault(false)
    }

    /** 이 폰에서 루트가 실제로 되는지 (앱 공용 libsu 셸로 확인) */
    fun checkRoot(done: (Boolean) -> Unit) {
        thread(name = "root-check") {
            val ok = runCatching { Shell.getShell().isRoot }.getOrDefault(false)
            done(ok)
        }
    }

    /** 루트로 실행하고 끝나면 done(성공 여부) — 백그라운드 스레드에서 실행됨 */
    fun restore(c: Context, done: (Boolean) -> Unit = {}) {
        val app = c.applicationContext
        thread(name = "perm-fix") {
            val ok = runCatching {
                // 앱 공용 libsu 셸을 쓴다. 루트가 없으면 일반 셸이 되므로 먼저 확인한다.
                Shell.getShell().isRoot &&
                    ShellLogger.exec("NotiPanelPermissionFix", script(app)).out.contains("__DONE__")
            }.getOrDefault(false)
            done(ok)
        }
    }
}
