package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernMethodHook
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SystemUI side of QsFreeResizeRules.
 * 1. EditTileAdapter.setResizeEnabled(enabled): both Control Center areas pass "edit mode" instead of
 *    the OEM's debug-property / hard-coded false.
 * 2. GridDataCache.gridData(id, size, data, validSizes, enabled): single-size 1x1/2x1 tiles get 1x1 and 2x1.
 */
internal object QsFreeResizeHooker {
    private const val TAG = "QsFreeResize"
    private const val ADAPTER = "com.oplus.systemui.plugins.qs.customize.view.EditTileAdapter"
    private const val GRID_CACHE = "com.oplus.systemui.plugins.qs.customize.viewmodel.model.GridDataCache"
    private const val SPAN_SIZE = "com.oplusos.systemui.common.model.SpanSize"
    private const val SPAN_CACHE = "com.oplusos.systemui.common.model.SpanCache"
    private const val AREA_PROXY = "com.oplus.systemui.plugins.qs.customize.component.proxy.CellSizeChangeProxy"
    private const val DRAG_RESIZE = "com.oplus.systemui.plugins.qs.customize.view.animation.deform.DragResizeHelper"
    private const val LOCATION_ALG = "com.oplus.systemui.plugins.qs.customize.data.algorithm.LocationAlgHelper"
    private val installed = AtomicBoolean(false)
    private val reportedFailure = AtomicBoolean(false)

    fun hook(loader: ClassLoader) {
        if (!QsFreeResizeSettings.enabledXposed() || !installed.compareAndSet(false, true)) return
        runCatching { install(loader) }
            .onSuccess { HookLog.i(TAG, "Control Center free resize hooks installed") }
            .onFailure { installed.set(false); HookLog.w(TAG, "Control Center free resize unavailable", it) }
    }

    private fun install(loader: ClassLoader) {
        val adapter = ModernReflect.findClass(ADAPTER, loader)
        val gridCache = ModernReflect.findClass(GRID_CACHE, loader)
        val spanSize = ModernReflect.findClass(SPAN_SIZE, loader)
        val spanCache = ModernReflect.findClass(SPAN_CACHE, loader)
        val boolType = Boolean::class.javaPrimitiveType!!
        val setResize = ModernReflect.findMethodExact(adapter, "setResizeEnabled", arrayOf(boolType))
        val editMode = adapter.getDeclaredField("isEditMode").apply { isAccessible = true }
        val gridData = ModernReflect.findMethodExact(
            gridCache, "gridData",
            arrayOf(Long::class.javaPrimitiveType!!, spanSize, Any::class.java, List::class.java, boolType),
        )
        val col = spanSize.getDeclaredMethod("getColSpan").apply { isAccessible = true }
        val row = spanSize.getDeclaredMethod("getRowSpan").apply { isAccessible = true }
        val cache = spanCache.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val make = spanCache.getDeclaredMethod("spanSize", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }

        fun size(value: Any?): QsFreeResizeRules.Size? = value?.let {
            QsFreeResizeRules.Size(col.invoke(it) as Int, row.invoke(it) as Int)
        }

        ModernHookRegistry.installCompat("qs-free-resize:enable", setResize, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!QsFreeResizeSettings.enabledXposed()) return
                safely { param.args[0] = editMode.getBoolean(checkNotNull(param.thisObject)) }
            }
        })
        // The top (personal) area is fixed to 4 rows while editing; give it room for every tile.
        val areaProxy = ModernReflect.findClass(AREA_PROXY, loader)
        val updateAreaRow = ModernReflect.findMethodExact(areaProxy, "updateAreaRow", arrayOf(Int::class.javaPrimitiveType!!))
        val personal = areaProxy.getDeclaredField("isForPersonalArea").apply { isAccessible = true }
        ModernHookRegistry.installCompat("qs-free-resize:rows", updateAreaRow, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!QsFreeResizeSettings.enabledXposed()) return
                safely {
                    if (!personal.getBoolean(checkNotNull(param.thisObject))) return@safely
                    val rows = param.args[0] as? Int ?: return@safely
                    param.args[0] = QsFreeResizeRules.editRows(rows)
                }
            }
        })
        // OEM bug: while measuring how far a tile can grow, DeformAlgHelper asks LocationAlgHelper about cells
        // past the area edge and getLocTile throws ArrayIndexOutOfBounds (seen on device, SystemUI crash).
        // A cell outside the area counts as occupied, so the tile simply cannot grow that way.
        val locationAlg = ModernReflect.findClass(LOCATION_ALG, loader)
        locationAlg.declaredMethods.filter { it.name == "isLocationUsed" && it.returnType == boolType }.forEach { method ->
            ModernHookRegistry.installFast("qs-free-resize:bounds:${method.toGenericString()}", method, XposedInterface.Hooker { chain ->
                try {
                    chain.proceed()
                } catch (_: IndexOutOfBoundsException) {
                    true
                }
            })
        }
        // The OEM resize gesture is unfinished: never let it take SystemUI down, and log what failed.
        val dragResize = ModernReflect.findClass(DRAG_RESIZE, loader)
        dragResize.declaredMethods.filter { it.name == "onTouchEvent" || it.name == "onActionDown" }.forEach { method ->
            ModernHookRegistry.installFast("qs-free-resize:guard:${method.name}", method, XposedInterface.Hooker { chain ->
                try {
                    chain.proceed()
                } catch (error: Throwable) {
                    HookLog.w(TAG, "Control Center resize gesture failed in ${method.name}; ignored", error)
                    false
                }
            })
        }
        ModernHookRegistry.installCompat("qs-free-resize:sizes", gridData, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!QsFreeResizeSettings.enabledXposed()) return
                safely {
                    val current = size(param.args[1])
                    val valid = (param.args[3] as? List<*>)?.map { size(it) ?: return@safely }
                    val sizes = QsFreeResizeRules.expandedSizes(current, valid) ?: return@safely
                    param.args[3] = sizes.map { make.invoke(cache, it.col, it.row) }
                }
            }
        })
    }

    private fun safely(block: () -> Unit) {
        runCatching(block).onFailure {
            if (reportedFailure.compareAndSet(false, true)) HookLog.w(TAG, "Control Center free resize skipped", it)
        }
    }
}
