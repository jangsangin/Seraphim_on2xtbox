package com.mi.onextbox.lsp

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
 * 기능을 끄면 ONextBox 가 켰던 값만 되돌림 (다른 곳에서 켠 값은 건드리지 않음).
 */
internal object LauncherHomeRotation {
    private const val TAG = "ONextBox-Launcher"
    private const val LAUNCHER = "com.android.launcher3.Launcher"
    private const val STOCK_PREFS = "com.android.launcher3.prefs"
    private const val STOCK_KEY = "pref_allowRotation"
    private const val OWNED_KEY = "onextbox_home_rotation_owned"

    private const val DEVICE_PROFILE = "com.android.launcher3.DeviceProfile"

    @Volatile private var hookedClass: Class<*>? = null
    @Volatile private var hookedConfig: Class<*>? = null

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
                    val context = param.thisObject as? Context ?: return
                    runCatching { sync(context) }
                        .onFailure { HookLog.w(TAG, "Home rotation: sync failed", it) }
                },
            ))
        }.onFailure { HookLog.w(TAG, "Home rotation: onResume hook failed", it) }.getOrDefault(emptySet())
        if (handles.isNotEmpty()) {
            hookedClass = launcher
            HookLog.i(TAG, "Home rotation: hook ok, enabled=${enabled()}")
        }
        runCatching { installLandscapeProfile(loader) }
            .onFailure { HookLog.w(TAG, "Home rotation: landscape profile hook failed", it) }
    }

    /**
     * 폰 빌드의 DeviceProfile 설정(mConfig, 17.6.3 td2)은 생성자에서 isLandscape(e)를 항상 false 로 둠.
     * 그래서 가로로 돌려도 세로용 계산(아래 하단 바, 세로 격자)으로 그려져 아이콘이 겹침.
     * 순정 최근 작업 화면(RecentsActivity)이 하는 것처럼 생성 직후 e = 가로(u > v)로 바꾸고
     * 표시 옵션 인덱스(z)도 맞춰서, 순정의 가로 배치 계산을 쓰게 함. 기능이 켜져 있을 때만.
     */
    private fun installLandscapeProfile(loader: ClassLoader) {
        val profile = ModernReflect.findClassIfExists(DEVICE_PROFILE, loader) ?: return
        val config = runCatching { profile.getDeclaredField("mConfig").type }.getOrNull() ?: run {
            HookLog.w(TAG, "Home rotation: DeviceProfile.mConfig not found")
            return
        }
        if (hookedConfig == config) return
        val fields = listOf("e", "l", "r", "u", "v", "z").associateWith { name ->
            runCatching { config.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
        }
        val landscape = fields["e"]?.takeIf { it.type == Boolean::class.javaPrimitiveType }
        val width = fields["u"]?.takeIf { it.type == Int::class.javaPrimitiveType }
        val height = fields["v"]?.takeIf { it.type == Int::class.javaPrimitiveType }
        if (landscape == null || width == null || height == null) {
            HookLog.w(TAG, "Home rotation: ${config.name} fields changed; landscape layout left stock")
            return
        }
        val index = fields["z"]?.takeIf { it.type == Int::class.javaPrimitiveType }
        val twoPanel = fields["r"]?.takeIf { it.type == Boolean::class.javaPrimitiveType }
        val handles = ModernHookBridge.hookAllConstructors(config, HookInterceptor(
            after = fun(param: HookCall) {
                if (!enabled()) return
                val target = param.thisObject ?: return
                runCatching {
                    val wide = width.getInt(target) > height.getInt(target)
                    if (!wide || landscape.getBoolean(target)) return
                    landscape.setBoolean(target, true)
                    if (index != null && twoPanel?.getBoolean(target) != true) index.setInt(target, 1)
                    logLandscapeOnce(target, fields)
                }.onFailure { HookLog.w(TAG, "Home rotation: landscape flag failed", it) }
            },
        ))
        if (handles.isNotEmpty()) {
            hookedConfig = config
            HookLog.i(TAG, "Home rotation: landscape profile hook ok (${config.name})")
        }
    }

    @Volatile private var loggedLandscape = false

    private fun logLandscapeOnce(target: Any, fields: Map<String, java.lang.reflect.Field?>) {
        if (loggedLandscape) return
        loggedLandscape = true
        val values = fields.entries.joinToString { (name, field) -> "$name=${runCatching { field?.get(target) }.getOrNull()}" }
        HookLog.i(TAG, "Home rotation: landscape profile applied ($values)")
    }

    private fun enabled() = LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation)

    private fun sync(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(STOCK_PREFS, Context.MODE_PRIVATE)
        val current = prefs.getBoolean(STOCK_KEY, false)
        val owned = prefs.getBoolean(OWNED_KEY, false)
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
