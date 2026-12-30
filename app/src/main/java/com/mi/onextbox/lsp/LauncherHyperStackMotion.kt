package com.mi.onextbox.lsp

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.mi.onextbox.lsp.LauncherHyperMotionProfile as Profile
import com.mi.onextbox.lsp.LauncherHyperMotionSettings as Settings

/**
 * Shows a widget stack as a fanned pile of cards while it is swiped.
 *
 * The stock stack is a vertical list clipped to one card. Scrolling, snapping and touch stay stock. Right before each
 * frame is drawn, the scroll position is read and every card is placed where it belongs while the pile is shuffled.
 */
internal object LauncherHyperStackMotion {
    private const val TAG = "LauncherHyperStack"
    private const val HOLD_MS = 1500L
    /** The stock plate fades out after three seconds; keep ours hidden longer. */
    private const val PLATE_MS = 4500L
    private const val CLIP_LEVELS = 4
    private const val BLEND_MS = 140f

    private class Targets(val group: Class<*>, val list: Class<*>, val scrollState: Method, val editing: Method,
        val plate: Method?, val info: Field?, val position: Method, val adapter: Method, val count: Method)

    /** Main thread only. */
    private val decks = WeakHashMap<View, Deck>()

    fun install(loader: ClassLoader, late: Boolean) {
        val int = Int::class.javaPrimitiveType!!
        val group = loader.loadClass("com.android.launcher3.stack.view.StackGroupView")
        val list = group.getDeclaredField("mStackRecyclerView").type
        val targets = Targets(group, list,
            scrollState = list.getMethod("getScrollState"),
            editing = group.getDeclaredMethod("getIsStackEditViewOpen"),
            plate = runCatching { list.getMethod("getBlurBackground") }.getOrNull(),
            info = runCatching { group.getDeclaredField("mInfo").apply { isAccessible = true } }.getOrNull(),
            position = list.getMethod("getChildAdapterPosition", View::class.java),
            adapter = list.getMethod("getAdapter"),
            count = list.getMethod("getAdapter").returnType.getMethod("getItemCount"))
        val hide = loader.loadClass("com.android.launcher3.stack.utils.StackCacheManager\$Companion").declaredMethods.single {
            val params = it.parameterTypes
            it.name == "hideOtherItemView" && Modifier.isStatic(it.modifiers) && params.size == 5 &&
                View::class.java.isAssignableFrom(params[0]) && params[1] == int && params[2] == int && params[3] == int &&
                params[4] == Boolean::class.javaPrimitiveType
        }
        fun rebind() = SystemUiWindowViews.find(loader, list::isInstance).forEach { attach(it as ViewGroup, targets) }
        HotReloadLifecycle.register(TAG,
            detach = { decks.values.toList().forEach { it.detach() }; decks.clear() },
            restore = { rebind() },
            resumeAfterRejection = { rebind() },
        )

        // hideOtherItemView(card, index, current index, card count, only show the current card)
        ModernHookRegistry.installFast("$TAG:hide", hide) { chain ->
            val card = chain.getArg(0) as? View ?: return@installFast chain.proceed()
            val index = chain.getArg(1) as Int
            val current = chain.getArg(2) as Int
            val count = chain.getArg(3) as Int
            if (count <= 1 || index == current) return@installFast chain.proceed()
            if (chain.getArg(4) == true) {
                // Right after a swipe the pile is still open. The deck hides these cards once it has closed.
                val deck = decks[card.parent as? View]
                if (deck?.active == true && neighbor(index, current, count)) null else chain.proceed()
            } else if ((index == (current + 2) % count || index == (current - 2).mod(count)) && Settings.active(Settings.STACK)) {
                // Stock only shows the direct neighbours. The pile has a third card, in either direction.
                card.visibility = View.VISIBLE
                null
            } else chain.proceed()
        }
        ModernHookRegistry.installFast("$TAG:attach", list.getDeclaredMethod("onAttachedToWindow")) { chain ->
            val result = chain.proceed()
            (chain.thisObject as? ViewGroup)?.let { attach(it, targets) }
            result
        }
        ModernHookRegistry.installFast("$TAG:detach", list.getDeclaredMethod("onDetachedFromWindow")) { chain ->
            decks.remove(chain.thisObject)?.detach()
            chain.proceed()
        }
        if (late) HotReloadLifecycle.afterCommit { rebind() }
    }

    private fun neighbor(index: Int, current: Int, count: Int) =
        listOf(1, 2, -1, -2).any { index == (current + it).mod(count) }

    private fun attach(list: ViewGroup, targets: Targets) {
        if (list in decks || !list.isAttachedToWindow) return
        val group = generateSequence(list.parent) { it.parent }.firstOrNull(targets.group::isInstance) as? ViewGroup ?: return
        decks[list] = Deck(list, group, targets).also { it.attach() }
    }

    private class Deck(private val list: ViewGroup, private val group: ViewGroup, private val targets: Targets) :
        ViewTreeObserver.OnPreDrawListener {
        private val density = list.resources.displayMetrics.density
        private val screenHeight get() = list.resources.displayMetrics.heightPixels
        private val spring = Profile.Spring(.85, 2 * PI / sqrt(450.0))
        /** Every card we changed, with its blur radius in half pixels. */
        private val touched = WeakHashMap<View, Int>()
        private val wake = Runnable { list.invalidate() }
        private val showPlate = Runnable { if (!active) plateAlpha(1f) }

        var active = false
            private set
        private var failed = false
        private var observer: ViewTreeObserver? = null
        private var spread = 0f
        private var speed = 0f
        private var lastFrame = 0L
        private var idleSince = 0L
        private var layout = Profile.stackLayout(0, 0)
        private val shuffle = Profile.Shuffle()
        /** Poses of the last frame by card, to pass smoothly into a pile that is shuffled the other way. */
        private val poses = mutableMapOf<Int, Profile.Pose>()
        private var blendFrom = emptyMap<Int, Profile.Pose>()
        private var blendStart = 0L

        // Restored when the pile closes.
        private var clipOutline = false
        private var clipPadding = false
        private var groupZ = 0f
        private val unclipped = mutableListOf<ViewGroup>()

        fun attach() {
            observer = list.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        }

        fun detach() {
            if (active) finish(hideOthers = list.isAttachedToWindow)
            list.removeCallbacks(wake)
            list.removeCallbacks(showPlate)
            plateAlpha(1f)
            setOfNotNull(observer, list.viewTreeObserver).filter { it.isAlive }.forEach { it.removeOnPreDrawListener(this) }
            observer = null
        }

        override fun onPreDraw(): Boolean {
            if (!failed) HotReloadLifecycle.withHook(fallback = {}, action = {
                runCatching(::frame).onFailure {
                    failed = true
                    HookLog.w(TAG, "Stack motion stopped; stock look retained", it)
                    if (active) runCatching { finish(hideOthers = true) }
                }
            })
            return true
        }

        private fun frame() {
            val scrolling = targets.scrollState.invoke(list) as Int != 0
            if (!active && (!scrolling || !Settings.active(Settings.STACK))) return
            if (targets.editing.invoke(group) == true) {
                if (active) finish(hideOthers = false)
                return
            }
            val now = SystemClock.uptimeMillis()
            if (!active) begin(now)
            if (scrolling) idleSince = 0L
            else if (idleSince == 0L) {
                idleSince = now
                list.removeCallbacks(wake)
                list.postDelayed(wake, HOLD_MS + 20)
            }
            // Opening an app or the shade closes the pile at once.
            if (!scrolling && !list.hasWindowFocus()) return finish(hideOthers = true)
            val target = if (scrolling || now - idleSince < HOLD_MS) 1f else 0f
            val seconds = ((now - lastFrame) / 1000f).coerceIn(0f, .034f)
            lastFrame = now
            val next = spring.position(seconds, spread, target, speed)
            speed = spring.velocity(seconds, spread, target, speed)
            spread = next
            if (abs(spread - target) < .004f && abs(speed) < .03f) {
                spread = target
                speed = 0f
                if (target == 0f) return finish(hideOthers = true)
            } else list.postInvalidateOnAnimation()
            apply(now)
        }

        private fun begin(now: Long) {
            active = true
            spread = 0f
            speed = 0f
            lastFrame = now
            idleSince = 0L
            layout = readLayout()
            poses.clear()
            blendFrom = emptyMap()
            shuffle.reset(nearest()?.first ?: 0)
            clipOutline = list.clipToOutline
            clipPadding = list.clipToPadding
            groupZ = group.translationZ
            list.clipToOutline = false
            list.clipToPadding = false
            // Let the cards reach out of the frame: list … group, and the container around the group.
            generateSequence<Any>(list) { (it as? View)?.parent }.take(CLIP_LEVELS).filterIsInstance<ViewGroup>()
                .filter { it.clipChildren }.forEach { it.clipChildren = false; unclipped += it }
            group.translationZ = groupZ + 1f
            list.removeCallbacks(showPlate)
            plateAlpha(0f)
            HookLog.i(TAG, "Stack fanned out: ${list.childCount} cards")
        }

        private fun readLayout() = runCatching {
            val info = requireNotNull(targets.info?.get(group))
            fun span(name: String) = info.javaClass.getMethod(name).invoke(info) as Int
            Profile.stackLayout(span("getSpanX"), span("getSpanY"))
        }.getOrDefault(Profile.stackLayout(0, 0))

        /** Distance between two cards of the stock list. */
        private fun step(): Float {
            var best = 0f
            for (index in 1 until list.childCount) {
                val gap = (list.getChildAt(index).top - list.getChildAt(index - 1).top).toFloat()
                if (gap > 1f && (best == 0f || gap < best)) best = gap
            }
            return if (best > 0f) best else list.height.coerceAtLeast(1).toFloat()
        }

        /** Adapter position of the card closest to its resting place, and how far it is away. */
        private fun nearest(): Pair<Int, Float>? {
            var card = -1
            var offset = Float.MAX_VALUE
            for (index in 0 until list.childCount) {
                val view = list.getChildAt(index)
                val distance = (view.top - list.paddingTop).toFloat()
                if (abs(distance) >= abs(offset)) continue
                val position = targets.position.invoke(list, view) as Int
                if (position >= 0) { card = position; offset = distance }
            }
            return if (card < 0) null else card to offset
        }

        private fun apply(now: Long) {
            val count = targets.adapter.invoke(list)?.let { targets.count.invoke(it) as Int } ?: return
            val (card, distance) = nearest() ?: return
            if (count <= 0) return
            val step = step()
            val direction = shuffle.direction
            shuffle.follow(card - distance / step, count)
            if (shuffle.direction != direction && poses.isNotEmpty()) {
                // Another card now lies behind the front one. Do not let the pile jump.
                blendFrom = poses.toMap()
                blendStart = now
            }
            val blend = ((now - blendStart) / BLEND_MS).coerceIn(0f, 1f)
            if (blend >= 1f) blendFrom = emptyMap() else list.postInvalidateOnAnimation()
            val size = Profile.StackSize(group.width / density, step / density, screenHeight / density,
                Settings.value(Settings.stackAmount) / 100f)
            val blur = Settings.active(Settings.STACK_BLUR)
            for (index in 0 until list.childCount) {
                val view = list.getChildAt(index)
                val position = targets.position.invoke(list, view) as Int
                // The list can hold an emptied box for a card which it shows elsewhere.
                val empty = position < 0 || (view as? ViewGroup)?.childCount == 0
                val placed = if (empty) Profile.PlacedPose(Profile.Pose(alpha = 0f), count)
                    else Profile.stackPose(layout, size, shuffle, position, count, spread)
                val pose = blendFrom[position]?.takeUnless { empty }?.toward(placed.pose, blend) ?: placed.pose
                if (!empty) poses[position] = pose
                touched.putIfAbsent(view, 0)
                view.translationX = pose.x * density
                // Every card leaves its place in the list; the pile stays where the front card rests.
                view.translationY = pose.y * density - (view.top - list.paddingTop)
                view.rotation = pose.tilt
                view.scaleX = pose.scale
                view.scaleY = pose.scale
                view.alpha = pose.alpha
                // Only sets the drawing order; far too small for a shadow.
                view.translationZ = (count + 1 - placed.rank) * .01f
                blur(view, if (blur && pose.alpha > 0f) pose.blur else 0f)
            }
        }

        private fun blur(card: View, amount: Float) {
            val sigma = amount * density * .45f
            val radius = if (sigma <= .5f) 0 else ((sigma - .5f) * 1.732f * 2f).roundToInt()
            val previous = touched.put(card, radius) ?: 0
            if (previous != radius) card.setRenderEffect(if (radius == 0) null
                else RenderEffect.createBlurEffect(radius / 2f, radius / 2f, Shader.TileMode.DECAL))
        }

        private fun finish(hideOthers: Boolean) {
            active = false
            spread = 0f
            speed = 0f
            list.removeCallbacks(wake)
            val step = step()
            val behind = mutableListOf<View>()
            // Includes cards which the list has put aside for reuse.
            for (card in touched.keys.toList()) {
                val shown = card.parent === list
                val front = shown && abs(card.top - list.paddingTop) < step * .5f
                card.translationX = 0f
                card.translationY = 0f
                card.translationZ = 0f
                card.rotation = 0f
                card.alpha = 1f
                // The stock list keeps cards off the front at 85%.
                card.scaleX = if (front) 1f else .85f
                card.scaleY = if (front) 1f else .85f
                card.setRenderEffect(null)
                if (shown && !front) behind += card
            }
            touched.clear()
            list.clipToOutline = clipOutline
            list.clipToPadding = clipPadding
            unclipped.forEach { it.clipChildren = true }
            unclipped.clear()
            group.translationZ = groupZ
            list.removeCallbacks(showPlate)
            list.postDelayed(showPlate, PLATE_MS)
            if (hideOthers && behind.isNotEmpty()) list.post {
                if (!active) behind.forEach { if (it.parent === list) it.visibility = View.GONE }
            }
        }

        /** The translucent plate which the stock stack shows behind the cards while swiping. */
        private fun plateAlpha(value: Float) {
            runCatching { (targets.plate?.invoke(list) as? View)?.transitionAlpha = value }
        }
    }
}
