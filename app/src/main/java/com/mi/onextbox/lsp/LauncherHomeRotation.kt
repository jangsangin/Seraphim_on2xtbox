package com.mi.onextbox.lsp

import android.app.Activity
import android.content.Context
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect

/**
 * 홈 화면 회전 (ONextBox 시스템 런처 > 레이아웃).
 *
 * 순정 런처(Launcher3 기반)는 `com.android.launcher3.prefs` / `pref_allowRotation` 값으로 홈 화면 회전을 처리함.
 * RotationHelper 는 이 값이 꺼져 있으면 세로 고정(5), 켜져 있으면 -1(시스템 자동 회전 = 제어 센터 설정을 따름),
 * 최근 작업 화면(RecentsOrientedState)과 작업 표시줄도 같은 값을 리스너로 받음.
 * 폰에서는 이 값을 바꾸는 화면만 없으므로, 홈 화면이 다시 보일 때마다(onResume) ONextBox 설정에 맞춰 순정 값을 맞춤.
 * 순정 리스너가 바로 받아서 런처 재시작 없이 적용됨.
 * 가로 배치는 [LauncherLandscapeLayout] 이 맡음.
 * 기능을 끄면 ONextBox 가 켰던 값만 되돌림 (다른 곳에서 켠 값은 건드리지 않음).
 */
internal object LauncherHomeRotation {
    private const val TAG = "ONextBox-Launcher"
    private const val LAUNCHER = "com.android.launcher3.Launcher"
    private const val STOCK_PREFS = "com.android.launcher3.prefs"
    private const val STOCK_KEY = "pref_allowRotation"
    private const val OWNED_KEY = "onextbox_home_rotation_owned"

    @Volatile private var hookedClass: Class<*>? = null

    @Synchronized
    fun install(loader: ClassLoader) {
        val launcher = ModernReflect.findClassIfExists(LAUNCHER, loader) ?: run {
            HookLog.w(TAG, "Home rotation: $LAUNCHER not found")
            return
        }
        if (hookedClass == launcher) return
        val handles = runCatching {
            ModernHookBridge.hookAllMethods(launcher, "onResume", HookInterceptor(
                after = fun(param: HookCall) {
                    val context = param.thisObject as? Activity ?: return
                    LauncherLandscapeLayout.attach(context)
                    runCatching { sync(context) }
                        .onFailure { HookLog.w(TAG, "Home rotation: sync failed", it) }
                },
            ))
        }.onFailure { HookLog.w(TAG, "Home rotation: onResume hook failed", it) }.getOrDefault(emptySet())
        if (handles.isNotEmpty()) {
            hookedClass = launcher
            HookLog.i(TAG, "Home rotation: hook ok, enabled=${enabled()}")
        }
        runCatching {
            ModernHookBridge.hookAllMethods(launcher, "initDeviceProfile", HookInterceptor(
                before = fun(param: HookCall) {
                    val activity = param.thisObject as? Activity ?: return
                    LauncherLandscapeLayout.attach(activity)
                    val grid = param.argOrNull(0) ?: return
                    LauncherLandscapeFolders.applyGrid(grid, LauncherLandscapeLayout.landscape(activity))
                },
            ))
        }.onFailure { HookLog.w(TAG, "Home rotation: profile hook failed", it) }
        LauncherLandscapeLayout.install(loader)
    }

    private fun enabled() = LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation)

    private fun sync(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(STOCK_PREFS, Context.MODE_PRIVATE)
        val current = prefs.getBoolean(STOCK_KEY, false)
        val owned = prefs.getBoolean(OWNED_KEY, false)
        // 처음 켤 때 홈 배치를 복사해 둠. 가로 배치는 저장된 배치를 바꾸지 않지만 만약을 위한 것.
        if (enabled()) LauncherHomeBackup.runOnce(context)
        when {
            enabled() && !current -> {
                prefs.edit().putBoolean(STOCK_KEY, true).putBoolean(OWNED_KEY, true).apply()
                HookLog.i(TAG, "Home rotation: $STOCK_KEY=true (follows the control centre auto-rotate)")
            }
            !enabled() && owned -> {
                prefs.edit().putBoolean(STOCK_KEY, false).remove(OWNED_KEY).apply()
                HookLog.i(TAG, "Home rotation: $STOCK_KEY=false (portrait, stock)")
            }
        }
    }
}
