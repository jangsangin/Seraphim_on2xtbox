package com.mi.onextbox.lsp

import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.Rect
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/**
 * Keeps the app window on its icon when apps open and close on a landscape home.
 *
 * The launcher converts every window rectangle between "home" and "window" coordinates. On a phone it always takes
 * the home as portrait, so with a home that really is in landscape the window was turned by 90 degrees: it grew and
 * shrank at (y, width - x) and was cut at the short side, while the icon flew to the right place.
 */
internal object LauncherLandscapeAppMotion {
    private const val TAG = "LauncherLandscapeMotion"
    private const val HELPER = "com.android.launcher3.anim.OplusLauncherAppTransitionHelper"
    private const val CREATORS = "com.android.launcher3.anim.engine.creator"

    /** Only animations between an app and its icon. Recents has its own turned layout and keeps the stock conversion. */
    private val animation = ThreadLocal<Boolean>()

    fun hook(loader: ClassLoader) {
        SystemUiHookActivation.installReversible(
            "launcher:landscape-app-motion", setOf(LauncherFeature.HomeRotation.key),
            enabled = { LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation) },
            legacyTarget = { false },
        ) { install(loader) }
    }

    private fun install(loader: ClassLoader) = runCatching {
        val convert = LauncherDexResolver.method(loader, "landscape-window-to-home") { dex ->
            dex.findMethod { matcher {
                usingStrings("applyWindowToHomeRotation: mDp is null, skip")
                returnType = "void"
                paramTypes(Matrix::class.java.name)
            } }.single()
        }
        val scopes = buildList {
            ModernReflect.findClass(HELPER, loader).declaredMethods
                .filterTo(this) { it.name == "startAppLaunchWindowAnim" || it.name == "startAppCloseWindowAnim" }
            for (name in listOf("SwipeToHomeAnimCreator", "SwipeToClientHomeAnimCreator", "SwipeBreakLaunchAnimCreator"))
                ModernReflect.findClassIfExists("$CREATORS.$name\$Companion", loader)?.declaredMethods
                    ?.filterTo(this) { it.name.startsWith("buildSpringAnimation") || it.name == "buildBreakOpenAnimation" }
        }.filterNot { it.isSynthetic || Modifier.isAbstract(it.modifiers) }
        check(scopes.isNotEmpty()) { "No app animation found" }
        scopes.forEachIndexed { index, method ->
            install("scope:$index", method) { chain ->
                val previous = animation.get()
                animation.set(true)
                try { chain.proceed() } finally {
                    if (previous == null) animation.remove() else animation.set(previous)
                }
            }
        }
        // The simulator also turns its own window matrix with this method; that one has to stay as it is.
        val own = convert.declaringClass.declaredFields
            .filter { it.type == Matrix::class.java && !Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
        install("convert", convert) { chain ->
            val matrix = chain.getArg(0) as? Matrix
            val turn = sideways[chain.thisObject]
            if (matrix != null && turn != null) {
                val before = Matrix(matrix)
                val result = chain.proceed()
                // The dragged window stays the way the app is shown; only the way to the icon needs the real turn.
                if (turned(FloatArray(9).also(matrix::getValues))) matrix.set(before)
                if (animation.get() == true && own.none { it.get(chain.thisObject) === matrix }) {
                    matrix.postConcat(Matrix().apply { setValues(turn) })
                    HookLog.i(TAG, "Portrait app turns to its icon in landscape")
                }
                return@install result
            }
            if (animation.get() != true || matrix == null || !LauncherLandscapeLayout.launcherLandscape() ||
                own.any { it.get(chain.thisObject) === matrix }) return@install chain.proceed()
            val before = Matrix(matrix)
            val result = chain.proceed()
            if (turned(FloatArray(9).also(matrix::getValues))) {
                matrix.set(before)
                HookLog.i(TAG, "App window follows its icon in landscape")
            }
            result
        }
        runCatching { followFinger(loader, convert.declaringClass) }
            .onFailure { HookLog.w(TAG, "App window does not follow the finger in landscape", it) }
        HookLog.i(TAG, "Landscape app motion ready: ${scopes.joinToString { "${it.declaringClass.simpleName}.${it.name}" }}")
    }.onFailure { HookLog.w(TAG, "Landscape app motion unavailable", it) }.let { }

    /**
     * While the finger drags an app up, its window is placed by a simulator that takes the phone home as portrait.
     * It gets the real, landscape home as soon as the launcher is up, mixes the two and puts the window off the
     * screen until the finger is lifted. Tell it that this home turns with the display, as on a tablet.
     * Only the simulators of the swipe change; recents has its own orientation state and keeps it.
     *
     * An app that only knows portrait keeps the display in portrait until the home is back. Its window lies sideways
     * in front of the landscape home, so the drag has to work like on a portrait home (stock settings and profile) and
     * the turn to the home belongs to the animation to the icon.
     */
    private fun followFinger(loader: ClassLoader, simulator: Class<*>) {
        val profile = ModernReflect.findClass("com.android.launcher3.DeviceProfile", loader)
        val endpoints = LauncherDexResolver.method(loader, "landscape-swipe-endpoints") { dex ->
            dex.findMethod { matcher {
                usingStrings("initTransitionEndpoints: scaleRangeDiff is 0")
                returnType = "void"
                paramTypes(profile.name)
            } }.single()
        }
        // On phones the visible part is cut to the portrait size when the display is turned.
        val uncut = LauncherDexResolver.field(loader, "landscape-swipe-uncut") { dex ->
            val written = dex.findMethod { matcher { declaredClass = simulator.name; name = "<init>" } }.single().usingFields
                .map { it.field.descriptor }.toSet()
            dex.findMethod { matcher {
                declaredClass = simulator.name
                usingStrings("TVS apply err ThumbnailPosition is empty. new=")
            } }.single().usingFields.map { it.field }.distinctBy { it.descriptor }.single {
                it.typeName == "boolean" && it.className == simulator.superclass!!.name && it.descriptor in written
            }
        }.apply { isAccessible = true }
        val orientation = fields(simulator).single {
            SharedPreferences.OnSharedPreferenceChangeListener::class.java.isAssignableFrom(it.type)
        }
        val setFlag = orientation.type.declaredMethods.single {
            !Modifier.isStatic(it.modifiers) && it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType))
        }.apply { isAccessible = true }
        // The rotation of the display the swipe started on.
        val rotation = orientation.type.declaredMethods.single {
            !Modifier.isStatic(it.modifiers) && it.returnType == Int::class.javaPrimitiveType && it.parameterCount == 0
        }.apply { isAccessible = true }
        val setRotation = orientation.type.declaredMethods.single {
            !Modifier.isStatic(it.modifiers) && it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
        }.apply { isAccessible = true }
        // Quarter turns between the display and the home, as the simulator itself applies them to its window.
        val quarters = simulator.declaredMethods.single {
            !Modifier.isStatic(it.modifiers) && it.returnType == Int::class.javaPrimitiveType && it.parameterCount == 0
        }.apply { isAccessible = true }
        val handles = fields(endpoints.declaringClass).single { field ->
            field.type.isArray && fields(field.type.componentType!!).any { it.type == simulator }
        }
        val inHandle = fields(handles.type.componentType!!).single { it.type == simulator }
        val handler = ModernReflect.findClass("com.android.launcher3.touch.PagedOrientationHandler", loader)
        val portrait = handler.getField("PORTRAIT")
        val distance = handler.getMethod("getDistanceToBottomOfRect", profile, Rect::class.java)
        // The distance from an empty rectangle at the top is the height of the home.
        fun height(home: Any?) = distance.invoke(portrait.get(null), home, Rect()) as Int
        install("endpoints", endpoints) { chain ->
            var upright: Any? = null
            runCatching {
                val home = chain.getArg(0)
                val height = height(home)
                val screen = Resources.getSystem().displayMetrics
                val wide = LauncherLandscapeLayout.enabled() && wideHome(height, screen.widthPixels, screen.heightPixels)
                val windows = (handles.get(chain.thisObject) as Array<*>).mapNotNull(inHandle::get)
                windows.forEach(sideways::remove)
                for (window in windows) {
                    // Leave windows alone that never had a landscape home.
                    if (wide) changed[window] = true else if (changed.remove(window) == null) continue
                    uncut.setBoolean(window, wide)
                    setFlag.invoke(orientation.get(window), HOME_ROTATION_ALLOWED, wide)
                }
                val first = windows.firstOrNull()
                if (!wide || first == null) return@runCatching
                // The rotation the swipe was told can be the one of the home, so ask the simulator first.
                val told = rotation.invoke(orientation.get(first)) as Int
                val applied = quarters.invoke(first) as Int
                val homeRotation = LauncherLandscapeLayout.homeRotation()
                val turn = turnToDisplay(displayRotation(told, applied, homeRotation), homeRotation, LauncherLandscapeLayout.screenSides())
                val seen = "home height $height, home rotation $homeRotation, swipe rotation $told, turned by $applied"
                if (turn == null) {
                    HookLog.i(TAG, "App window follows the finger in landscape: $seen")
                    return@runCatching
                }
                for (window in windows) {
                    changed.remove(window)
                    uncut.setBoolean(window, false)
                    setFlag.invoke(orientation.get(window), HOME_ROTATION_ALLOWED, false)
                    setRotation.invoke(orientation.get(window), 0, 0)
                    sideways[window] = turn
                }
                // While the launcher lies in landscape it only has profiles for landscape.
                val stock = uprights[home] ?: uprightProfile(home, homeRotation).also {
                    // Profiles hold on to each other, so old ones would never leave by themselves.
                    if (uprights.size >= 2) uprights.clear()
                    uprights[home] = it
                }
                val stockHeight = height(stock)
                if (wideHome(stockHeight, screen.widthPixels, screen.heightPixels)) {
                    HookLog.w(TAG, "No portrait profile for a portrait app: $seen, profile height $stockHeight")
                } else upright = stock
                HookLog.i(TAG, "Portrait app follows the finger in landscape: $seen, profile height $stockHeight")
            }.onFailure { HookLog.w(TAG, "Swipe keeps the portrait home", it) }
            val replaced = upright
            if (replaced == null) chain.proceed() else chain.proceed(arrayOf(replaced))
        }
        runCatching { separateTaskSizes(loader, profile) }
            .onFailure { HookLog.w(TAG, "Task size of the swipe may be the one of recents", it) }
        HookLog.i(TAG, "Landscape swipe ready: ${endpoints.declaringClass.name}.${endpoints.name}, ${uncut.name}")
    }

    /**
     * The launcher reuses the last task size for 16 ms, whatever profile it is asked for. Recents lays itself out in
     * landscape at the moment the swipe needs the portrait size, so neither may get the size of the other.
     */
    private fun separateTaskSizes(loader: ClassLoader, profile: Class<*>) {
        val calculate = LauncherDexResolver.method(loader, "landscape-swipe-task-size") { dex ->
            dex.findMethod { matcher {
                usingStrings("OplusBaseActivityInterface#calculateTaskSize")
                returnType = "void"
                paramTypes("android.content.Context", profile.name, Rect::class.java.name)
            } }.single()
        }
        val last = calculate.declaringClass.declaredFields
            .single { it.type == Rect::class.java && !Modifier.isStatic(it.modifiers) }.apply { isAccessible = true }
        val lastUpright = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
        install("task-size", calculate) { chain ->
            val asked = chain.getArg(1)
            val upright = asked != null && synchronized(uprights) { uprights.values.any { it === asked } }
            val owner = chain.thisObject
            if ((lastUpright.put(owner, upright) ?: false) != upright) (last.get(owner) as Rect).setEmpty()
            chain.proceed()
        }
    }

    /** The profile of the same launcher on a portrait screen, made the way the launcher copies its profiles. */
    private fun uprightProfile(home: Any, homeRotation: Int): Any {
        val context = checkNotNull(LauncherLandscapeLayout.launcherContext()) { "No launcher" }
        val builder = checkNotNull(ModernReflect.callMethod(home, "toBuilder", context))
        // A fresh copy of the bounds: screen and insets, usable size, rotation.
        val bounds = checkNotNull(ModernReflect.getObjectField(builder, "mWindowBounds"))
        val parts = fields(bounds.javaClass).toList()
        val (first, second) = parts.filter { it.type == Rect::class.java }.map { it.get(bounds) as Rect }
        val (whole, insets) = if (first.width() >= second.width()) first to second else second to first
        val turned = uprightInsets(insets.left, insets.top, insets.right, insets.bottom, homeRotation)
        val (width, height) = whole.height() to whole.width()
        check(width < height) { "Not a landscape profile: $whole" }
        whole.set(0, 0, width, height)
        insets.set(turned[0], turned[1], turned[2], turned[3])
        (parts.single { it.type == Point::class.java }.get(bounds) as Point)
            .set(width - insets.left - insets.right, height - insets.top - insets.bottom)
        parts.single { it.type == Int::class.javaPrimitiveType }.setInt(bounds, 0)
        ModernReflect.callMethod(builder, "setTransposeLayoutWithOrientation")
        return checkNotNull(ModernReflect.callMethod(builder, "build"))
    }

    /** Insets (left, top, right, bottom) of a landscape home as they lie on the portrait display. */
    internal fun uprightInsets(left: Int, top: Int, right: Int, bottom: Int, homeRotation: Int): IntArray =
        if (homeRotation == 3) intArrayOf(top, right, bottom, left) else intArrayOf(bottom, left, top, right)

    /** Portrait profiles by the landscape profile they were made from. */
    private val uprights = Collections.synchronizedMap(WeakHashMap<Any, Any>())

    /** Simulators whose settings were changed for a landscape home, to undo it when the home turns back. */
    private val changed = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())

    /** Simulators of a portrait app in front of a landscape home, with the turn from the home to the display. */
    private val sideways = Collections.synchronizedMap(WeakHashMap<Any, FloatArray>())

    /** RecentsOrientedState.FLAG_HOME_ROTATION_ALLOWED_IN_PREFS. */
    private const val HOME_ROTATION_ALLOWED = 4

    /** Whether a home of this height is a landscape one; the insets may take a little of either side. */
    internal fun wideHome(height: Int, screenWidth: Int, screenHeight: Int): Boolean =
        height > 0 && height < (screenWidth + screenHeight) / 2

    /**
     * Rotation of the display under the app. [applied] quarter turns are what the simulator really puts between the
     * display and the home; when it sees none, the rotation the swipe was [told] counts.
     */
    internal fun displayRotation(told: Int, applied: Int, home: Int): Int =
        if (applied % 2 != 0) (home + applied) % 4 else told

    /**
     * 3x3 matrix from a landscape home to a display that is still in portrait, or null when both lie the same way.
     * [screen] is the short and the long side. Rotations are the ones of android.view.Surface.
     */
    internal fun turnToDisplay(display: Int, home: Int, screen: Pair<Int, Int>): FloatArray? {
        val (short, long) = screen
        return when ((display - home + 4) % 4) {
            1 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, long.toFloat(), 0f, 0f, 1f)
            3 -> floatArrayOf(0f, -1f, short.toFloat(), 1f, 0f, 0f, 0f, 0f, 1f)
            else -> null
        }.takeIf { display % 2 == 0 && short > 0 }
    }

    private fun fields(type: Class<*>) = generateSequence(type) { it.superclass }.takeWhile { it != Any::class.java }
        .flatMap { it.declaredFields.asSequence() }.filterNot { Modifier.isStatic(it.modifiers) }
        .onEach { it.isAccessible = true }

    /** Whether the 3x3 matrix values contain a rotation. */
    internal fun turned(values: FloatArray): Boolean =
        values[Matrix.MSKEW_X] != 0f || values[Matrix.MSKEW_Y] != 0f || values[Matrix.MSCALE_X] < 0f

    private fun install(name: String, method: Method, body: (XposedInterface.Chain) -> Any?) {
        method.isAccessible = true
        ModernHookRegistry.installFast("$TAG:$name", method, XposedInterface.Hooker { body(it) })
        ModernHookRuntime.requireModule().deoptimize(method)
    }
}
