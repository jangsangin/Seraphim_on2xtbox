package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.Locale

/**
 * 홈 화면 회전 스위치를 시스템 런처 설정(홈 화면 설정)에 추가함.
 *
 * 순정 런처(Launcher3 기반)는 이미 `com.android.launcher3.prefs` / `pref_allowRotation` 값으로 홈 화면 회전을 처리함
 * (RotationHelper: 꺼짐 = 세로 고정(5), 켜짐 = 자동 회전 따름(-1). 최근 작업 화면도 같은 값을 리스너로 받음).
 * 폰에는 그 값을 바꾸는 화면만 없어서, 스위치를 하나 넣고 순정 값을 그대로 바꾸게 함.
 * 설정 화면은 런처와 같은 프로세스라 순정 리스너가 바로 받아서 재시작 없이 적용됨.
 * 17.6.3 에서는 설정 프래그먼트(c), addPreference(g), 변경 리스너 인터페이스 이름이 난독화돼 있어 구조로 찾음.
 */
internal object LauncherHomeRotation {
    private const val TAG = "ONextBox-Launcher"
    private const val STOCK_PREFS = "com.android.launcher3.prefs"
    private const val STOCK_KEY = "pref_allowRotation"
    private const val SWITCH_KEY = "onextbox_allow_home_rotation"
    private const val SETTINGS_ACTIVITY = "com.android.launcher.settings.LauncherSettingsActivity"
    private const val NAMED_FRAGMENT = "com.android.launcher.settings.LauncherSettingsFragment"
    private const val OBFUSCATED_FRAGMENT = "com.android.launcher.settings.c"
    private const val PREF_FRAGMENT = "androidx.preference.PreferenceFragment"
    private const val PREF_FRAGMENT_COMPAT = "androidx.preference.PreferenceFragmentCompat"
    private const val PREFERENCE = "androidx.preference.Preference"
    private const val PREFERENCE_GROUP = "androidx.preference.PreferenceGroup"
    private const val COUI_SWITCH = "com.coui.appcompat.preference.COUISwitchPreference"
    private const val LAYOUT_CATEGORY = "category_launcher_layout"

    @Volatile private var hookedFragment: Class<*>? = null

    @Synchronized
    fun install(loader: ClassLoader) {
        val fragment = findSettingsFragment(loader) ?: run {
            HookLog.w(TAG, "Home rotation: launcher settings fragment not found")
            return
        }
        if (hookedFragment == fragment) return
        val handles = runCatching {
            ModernHookBridge.hookAllMethods(fragment, "onCreatePreferences", HookInterceptor(
                after = fun(param: HookCall) {
                    runCatching { addSwitch(loader, param.thisObject ?: return) }
                        .onFailure { HookLog.w(TAG, "Home rotation: adding the switch failed", it) }
                },
            ))
        }.onFailure { HookLog.w(TAG, "Home rotation: settings hook failed", it) }.getOrDefault(emptySet())
        if (handles.isNotEmpty()) {
            hookedFragment = fragment
            HookLog.i(TAG, "Home rotation: settings hook ok (${fragment.name})")
        } else {
            HookLog.w(TAG, "Home rotation: no onCreatePreferences in ${fragment.name}")
        }
    }

    /** 설정 액티비티가 들고 있는 프래그먼트 필드의 타입, 없으면 알려진 이름. */
    private fun findSettingsFragment(loader: ClassLoader): Class<*>? {
        val base = ModernReflect.findClassIfExists(PREF_FRAGMENT, loader)
            ?: ModernReflect.findClassIfExists(PREF_FRAGMENT_COMPAT, loader) ?: return null
        ModernReflect.findClassIfExists(SETTINGS_ACTIVITY, loader)?.declaredFields?.forEach { field ->
            if (base.isAssignableFrom(field.type) && field.type != base) return field.type
        }
        return listOf(NAMED_FRAGMENT, OBFUSCATED_FRAGMENT)
            .mapNotNull { ModernReflect.findClassIfExists(it, loader) }
            .firstOrNull { base.isAssignableFrom(it) }
    }

    private fun addSwitch(loader: ClassLoader, fragment: Any) {
        if (ModernReflect.callMethod(fragment, "findPreference", SWITCH_KEY as CharSequence) != null) return
        val context = ModernReflect.callMethod(fragment, "getContext") as? Context ?: return
        val preferenceClass = ModernReflect.findClass(PREFERENCE, loader)
        val groupClass = ModernReflect.findClass(PREFERENCE_GROUP, loader)

        // 홈 화면 레이아웃 묶음에 넣고, 없으면 전체 화면 끝에
        val group = ModernReflect.callMethod(fragment, "findPreference", LAYOUT_CATEGORY as CharSequence)
            ?.takeIf(groupClass::isInstance)
            ?: runCatching { ModernReflect.callMethod(fragment, "getPreferenceScreen") }.getOrNull()
            ?: run {
                HookLog.w(TAG, "Home rotation: no preference group")
                return
            }

        val prefs = context.applicationContext.getSharedPreferences(STOCK_PREFS, Context.MODE_PRIVATE)
        val switch = ModernReflect.findClass(COUI_SWITCH, loader).getConstructor(Context::class.java).newInstance(context)
        val (title, summary) = texts()
        ModernReflect.callMethod(switch, "setKey", SWITCH_KEY)
        ModernReflect.callMethod(switch, "setPersistent", false)
        ModernReflect.callMethod(switch, "setTitle", title as CharSequence)
        ModernReflect.callMethod(switch, "setSummary", summary as CharSequence)
        ModernReflect.callMethod(switch, "setChecked", prefs.getBoolean(STOCK_KEY, false))

        // 변경 리스너 인터페이스는 난독화됨 → setOnPreferenceChangeListener 의 인자 타입으로 만듦
        val setListener = findSingleArgMethod(preferenceClass, "setOnPreferenceChangeListener")
            ?: throw NoSuchMethodException("setOnPreferenceChangeListener")
        val listenerType = setListener.parameterTypes[0]
        val listener = Proxy.newProxyInstance(listenerType.classLoader ?: loader, arrayOf(listenerType)) { proxy, method, args ->
            when {
                method.declaringClass == Any::class.java -> when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    else -> "OnextboxHomeRotationListener"
                }
                method.returnType == Boolean::class.javaPrimitiveType && args?.size == 2 -> {
                    val enabled = args[1] == true
                    prefs.edit().putBoolean(STOCK_KEY, enabled).apply()
                    HookLog.i(TAG, "Home rotation: $STOCK_KEY=$enabled")
                    true
                }
                else -> null
            }
        }
        setListener.isAccessible = true
        setListener.invoke(switch, listener)

        val add = findAddPreference(groupClass, preferenceClass) ?: throw NoSuchMethodException("PreferenceGroup.addPreference")
        add.isAccessible = true
        add.invoke(group, switch)
        HookLog.i(TAG, "Home rotation: switch added, current=${prefs.getBoolean(STOCK_KEY, false)}")
    }

    /** 이름이 남아 있으면 addPreference, 17.6.3 처럼 난독화됐으면 Preference 하나를 받는 void 메서드(g). */
    private fun findAddPreference(groupClass: Class<*>, preferenceClass: Class<*>): Method? {
        val candidates = groupClass.declaredMethods.filter { it.parameterTypes.singleOrNull() == preferenceClass }
        return candidates.firstOrNull { it.name == "addPreference" }
            ?: candidates.firstOrNull { it.returnType == Void.TYPE }
    }

    private fun findSingleArgMethod(type: Class<*>, name: String): Method? =
        generateSequence(type) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == name && it.parameterTypes.size == 1 }

    private fun texts(): Pair<String, String> = when (Locale.getDefault().language) {
        "ko" -> "홈 화면 회전" to "자동 회전이 켜져 있으면 홈 화면도 가로로 돌아갑니다"
        "zh" -> "主屏幕旋转" to "开启自动旋转时，主屏幕也可横屏显示"
        else -> "Home screen rotation" to "Rotate the home screen when auto-rotate is on"
    }
}
