package dev.glass.soundbar

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * Debug only: records which state changes when launcher folder glass switches from the live
 * backdrop to a scaled wallpaper. Only changes are written, up to [LIMIT] lines per process.
 */
internal object LauncherGlassDiagnostics {
    private const val TAG = "LauncherDiag"
    private const val LIMIT = 400
    private var lines = 0
    private var initialized = false
    private val describedClasses = HashSet<Class<*>>()
    private val lastState = WeakHashMap<Drawable, String>()
    private val fieldCache = HashMap<Class<*>, List<Field>>()
    private val location = IntArray(2)

    /** Called on the launcher main thread, from draw and pre-draw. */
    fun observe(event: String, host: View, drawable: Drawable) {
        if (lines >= LIMIT) return
        runCatching {
            if (!initialized) {
                initialized = true
                ModuleDebugLog.initialize(host.context)
            }
            if (!ModuleDebugLog.accepts(android.util.Log.DEBUG)) return
            if (describedClasses.add(drawable.javaClass)) describeClass(drawable)
            val state = state(host, drawable)
            if (lastState[drawable] == state) return
            lastState[drawable] = state
            host.getLocationInSurface(location)
            write("${id(drawable)} $event at=${location[0]},${location[1]} $state")
        }.onFailure {
            lines = LIMIT
            ModuleDebugLog.w(TAG, "stopped", it)
        }
    }

    private fun write(message: String) {
        lines++
        ModuleDebugLog.d(TAG, message)
        if (lines == LIMIT) ModuleDebugLog.d(TAG, "line limit reached")
    }

    private fun id(value: Any?): String = if (value == null) "null" else Integer.toHexString(System.identityHashCode(value))

    /** Position is excluded, otherwise every scrolled frame would count as a change. */
    private fun state(host: View, drawable: Drawable): String = buildString {
        append(drawable.javaClass.simpleName).append(" host=").append(host.javaClass.simpleName)
        append(" alpha=").append(drawable.alpha)
        for (field in fields(drawable.javaClass)) {
            when (val value = field.get(drawable)) {
                is Boolean, is Int -> append(' ').append(field.name).append('=').append(value)
                is RenderEffect -> append(' ').append(field.name).append('=').append(id(value))
                is RenderNode -> append(' ').append(field.name).append("=list:").append(value.hasDisplayList())
            }
        }
        append(" layers=")
        var view: View? = host
        while (view != null) {
            val layered = view.layerType != View.LAYER_TYPE_NONE
            val translucent = view.alpha < 1f && view.hasOverlappingRendering()
            val fading = view.isHorizontalFadingEdgeEnabled || view.isVerticalFadingEdgeEnabled
            if (layered || translucent || fading) {
                append(view.javaClass.simpleName)
                if (layered) append(":layer").append(view.layerType)
                if (translucent) append(":alpha")
                if (fading) append(":fade")
                append(',')
            }
            view = view.parent as? View
        }
    }

    private fun describeClass(drawable: Drawable) {
        val type = drawable.javaClass
        write("class ${type.name} methods=" + type.declaredMethods.joinToString { method ->
            method.name + method.parameterTypes.joinToString(",", "(", ")") { it.simpleName }
        })
        write("fields " + fields(type).joinToString { "${it.name}:${it.type.simpleName}=${brief(it.get(drawable))}" })
        val blur = runCatching { Reflect.field(drawable, "mBlurDrawable") }.getOrNull()
        if (blur != null) {
            write("inner ${blur.javaClass.name} " + fields(blur.javaClass).joinToString { "${it.name}:${it.type.simpleName}=${brief(it.get(blur))}" })
        }
        write("RenderNode " + RenderNode::class.java.declaredMethods.filter {
            it.name.contains("backdrop", true) || it.name.contains("oplus", true)
        }.joinToString { method -> method.name + method.parameterTypes.joinToString(",", "(", ")") { it.simpleName } })
    }

    private fun brief(value: Any?): String = when (value) {
        null, is Number, is Boolean, is Rect, is Matrix -> value.toString()
        is Bitmap -> "Bitmap${value.width}x${value.height}"
        else -> value.javaClass.simpleName + "@" + id(value)
    }

    private fun fields(type: Class<*>): List<Field> = fieldCache.getOrPut(type) {
        generateSequence<Class<*>>(type) { it.superclass }
            .takeWhile { !it.name.startsWith("android.") && it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .filterNot { Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
            .toList()
    }
}
