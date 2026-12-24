package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * 가로 홈 화면에서 위로 쓸어 올려 앱 목록(또는 앱 보관함) 열기.
 *
 * 순정은 제스처 서비스가 아는 화면 방향이 가로(1, 3)면 작은 화면에서는 앱 목록을 열지 않음
 * ("won't support goto AllApps ... landscape for small screen"). 그 확인을 하는 동안만 방향을 세로(0)로 보이게 함.
 * 나머지 조건과 여는 화면은 순정 그대로라 세로와 같은 화면이 열림.
 */
internal object LauncherLandscapeSwipe {
    private const val TAG = "ONextBox-Launcher"
    private const val CONTROLLER = "com.android.launcher3.uioverrides.touchcontrollers.OplusPortraitStatesTouchController"
    private const val SERVICE = "com.android.quickstep.OplusBaseTouchInteractionService"
    private const val DISPLAY_LISTENER = "com.android.launcher3.util.DisplayController\$DisplayInfoChangeListener"

    fun install(loader: ClassLoader): Int {
        val controller = ModernReflect.findClass(CONTROLLER, loader)
        val service = ModernReflect.findClass(SERVICE, loader)
        // 서비스 자신을 담은 정적 필드와, 그 안의 화면 상태 필드. 값은 쓸어 올릴 때만 읽음.
        val holder = service.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == service }.apply { isAccessible = true }
        val state = service.declaredFields.single { field ->
            !Modifier.isStatic(field.modifiers) && field.type.interfaces.any { it.name == DISPLAY_LISTENER }
        }.apply { isAccessible = true }
        val numbers = state.type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
            .onEach { it.isAccessible = true }
        val methods = controller.declaredMethods.filter { it.name.startsWith("canInterceptTouch") && it.parameterCount == 1 }
        for (method in methods) {
            ModernHookBridge.hookMethodFast(method, HookInterceptor(before = { call -> allow(call, holder, state, numbers) }))
        }
        if (methods.isEmpty()) HookLog.w(TAG, "Landscape swipe: canInterceptTouch not found")
        return methods.size
    }

    private fun allow(call: HookCall, holder: Field, state: Field, numbers: List<Field>) {
        if (!LauncherLandscapeLayout.launcherLandscape()) return
        val rotation = LauncherLandscapeLayout.rotation()
        if (rotation != 1 && rotation != 3) return
        val target = holder.get(null)?.let(state::get) ?: return
        val turned = numbers.filter { it.getInt(target) == rotation }
        turned.forEach { it.setInt(target, 0) }
        call.onExit { turned.forEach { it.setInt(target, rotation) } }
        LauncherLandscapeLayout.logOnce("swipe:$rotation", "Landscape swipe: swipe up allowed at rotation $rotation (${turned.size} fields)")
    }
}
