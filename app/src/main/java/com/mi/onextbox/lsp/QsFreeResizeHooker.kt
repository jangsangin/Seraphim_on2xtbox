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
 * 3. installOneArea: a bigger top area, and the lower area hidden once it is empty.
 */
internal object QsFreeResizeHooker {
    private const val TAG = "QsFreeResize"
    private const val ADAPTER = "com.oplus.systemui.plugins.qs.customize.view.EditTileAdapter"
    private const val GRID_CACHE = "com.oplus.systemui.plugins.qs.customize.viewmodel.model.GridDataCache"
    private const val SPAN_SIZE = "com.oplusos.systemui.common.model.SpanSize"
    private const val SPAN_CACHE = "com.oplusos.systemui.common.model.SpanCache"
    private const val DRAG_RESIZE = "com.oplus.systemui.plugins.qs.customize.view.animation.deform.DragResizeHelper"
    private const val LOCATION_ALG = "com.oplus.systemui.plugins.qs.customize.data.algorithm.LocationAlgHelper"
    private const val PERSONAL = "com.oplus.systemui.plugins.qs.customize.component.OplusQSPersonalComponent"
    private const val TILES = "com.oplus.systemui.plugins.qs.customize.component.OplusQSTilesComponent"
    private const val AREA_PROXY = "com.oplus.systemui.plugins.qs.customize.component.proxy.CellSizeChangeProxy"
    private const val CALCULATOR = "com.oplus.systemui.plugins.qs.CellCalculatorManager"
    private const val ADD_TILE = "com.oplus.systemui.plugins.qs.addtile.AddTileComponent"
    private const val ADD_PANEL_MIN_SCREEN_SHARE = 0.45f
    private val enteringEdit = ThreadLocal<Boolean>()
    @Volatile private var editMode = false
    @Volatile private var lowerTiles: Int? = null
    @Volatile private var calculatorInstance: Any? = null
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
        runCatching { installOneArea(loader) }
            .onFailure { HookLog.w(TAG, "Control Center single top area unavailable", it) }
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

    /**
     * One big top area, like the single free box of newer Control Centers.
     * - Edit mode: the top (personal) area gets 6 rows instead of 4 (QsFreeResizeRules.editRows).
     * - Normal mode: once the lower tile area holds no tile, it gets 0 rows, which the OEM already handles
     *   (its own "not enough space" path), so only the top area is shown.
     * - The add-tile panel is sized to the lower area; it keeps a usable height when that area has 0 rows.
     */
    private fun installOneArea(loader: ClassLoader) {
        val intType = Int::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!
        val personal = ModernReflect.findClass(PERSONAL, loader)
        val tiles = ModernReflect.findClass(TILES, loader)
        val areaProxy = ModernReflect.findClass(AREA_PROXY, loader)
        val calculator = ModernReflect.findClass(CALCULATOR, loader)
        val addTile = ModernReflect.findClass(ADD_TILE, loader)
        val forPersonal = areaProxy.getDeclaredField("isForPersonalArea").apply { isAccessible = true }
        val lowerRows = calculator.getDeclaredField("noPersonalRowCountPort").apply { isAccessible = true }
        val setLowerRows = calculator.getDeclaredMethod("setNoPersonalRowCountPort", intType).apply { isAccessible = true }
        val areaProviderField = calculator.getDeclaredField("cellAreaProvider").apply { isAccessible = true }
        val tilesRecycler = tiles.getDeclaredField("recyclerView").apply { isAccessible = true }
        val addPanelView = addTile.getDeclaredField("addPanelView").apply { isAccessible = true }

        ModernHookRegistry.installCompat("qs-free-resize:enter-edit", ModernReflect.findMethodExact(personal, "onEnterEditMode", arrayOf(boolType)), object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                editMode = true
                enteringEdit.set(true)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                enteringEdit.set(false)
            }
        })
        ModernHookRegistry.installCompat("qs-free-resize:exit-edit", ModernReflect.findMethodExact(personal, "onExitEditMode", arrayOf(boolType)), object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                editMode = false
            }
        })
        ModernHookRegistry.installCompat("qs-free-resize:rows", ModernReflect.findMethodExact(areaProxy, "updateAreaRow", arrayOf(intType)), object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!QsFreeResizeSettings.enabledXposed()) return
                safely {
                    if (!forPersonal.getBoolean(checkNotNull(param.thisObject))) return@safely
                    val rows = param.args[0] as? Int ?: return@safely
                    param.args[0] = QsFreeResizeRules.editRows(rows, enteringEdit.get() == true)
                }
            }
        })
        ModernHookRegistry.installCompat("qs-free-resize:lower-tiles", ModernReflect.findMethodExact(tiles, "bindData", arrayOf(List::class.java)), object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!QsFreeResizeSettings.enabledXposed()) return
                safely {
                    val count = (param.args[0] as? List<*>)?.size ?: return@safely
                    val wasEmpty = lowerTiles == 0
                    lowerTiles = count
                    if (wasEmpty == (count == 0) || editMode) return@safely
                    // Emptiness changed outside edit mode: lay the areas out again (after this bind finishes).
                    val provider = calculatorInstance?.let { areaProviderField.get(it) } ?: return@safely
                    val recycler = tilesRecycler.get(checkNotNull(param.thisObject)) as? android.view.View ?: return@safely
                    recycler.post {
                        safely { provider.javaClass.getDeclaredMethod("updateCellAreaConfig").apply { isAccessible = true }.invoke(provider) }
                    }
                }
            }
        })
        ModernHookRegistry.installCompat("qs-free-resize:lower-rows", ModernReflect.findMethodExact(calculator, "allocateCellSpace", arrayOf(intType, boolType)), object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!QsFreeResizeSettings.enabledXposed()) return
                safely {
                    val manager = checkNotNull(param.thisObject)
                    calculatorInstance = manager
                    if (param.args[1] == true) return@safely // landscape split layout: left as is
                    if (!QsFreeResizeRules.hideLowerArea(editMode, lowerTiles)) return@safely
                    if (lowerRows.getInt(manager) > 0) setLowerRows.invoke(manager, 0)
                }
            }
        })
        ModernHookRegistry.installCompat("qs-free-resize:add-panel", ModernReflect.findMethodExact(addTile, "onEnterAddingMode", arrayOf(boolType, boolType, android.os.Bundle::class.java)), object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!QsFreeResizeSettings.enabledXposed() || param.args[0] != true) return
                safely {
                    val manager = calculatorInstance ?: return@safely
                    if (lowerRows.getInt(manager) > 0) return@safely
                    val panel = addPanelView.get(checkNotNull(param.thisObject)) as? android.view.View ?: return@safely
                    val params = panel.layoutParams ?: return@safely
                    val minHeight = (panel.resources.displayMetrics.heightPixels * ADD_PANEL_MIN_SCREEN_SHARE).toInt()
                    if (params.height in 0 until minHeight) {
                        params.height = minHeight
                        panel.layoutParams = params
                    }
                }
            }
        })
        HookLog.i(TAG, "Control Center single top area hooks installed")
    }

    private fun safely(block: () -> Unit) {
        runCatching(block).onFailure {
            if (reportedFailure.compareAndSet(false, true)) HookLog.w(TAG, "Control Center free resize skipped", it)
        }
    }
}
