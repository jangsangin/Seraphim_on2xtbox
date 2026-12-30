package com.mi.onextbox.lsp

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import com.mi.onextbox.lsp.compat.ModernReflect

/**
 * 세로 iOS 앱 보관함의 분류 목록이 스크롤 중 한 줄 순간이동하는 문제 (런처 17.6.5).
 *
 * 원인은 RecyclerView 자체의 경계 오류: 한 줄의 아래 끝이 위쪽 여백의 끝과 정확히 같을 때 다시 배치되면,
 * GridLayoutManager 는 그 줄을 "아직 보인다"며 기준으로 고르고 LinearLayoutManager 는 같은 줄을 "화면 밖"으로 보아
 * 여백 끝으로 끌어내림. 그래서 목록 전체가 한 줄 높이만큼 내려감.
 *
 * 여기서는 (1) 그때 바로 아래 줄을 기준으로 쓰게 하고, (2) 스크롤 중의 여백 변경과 목록 갱신을 멈춘 뒤로 미루고,
 * (3) 여백, 갱신, 배치 전후 위치를 LSPosed 로그에 남김 ("Library list" 로 시작).
 */
internal class LauncherLibraryList(private val recycler: ViewGroup) {
    private val deferred = linkedMapOf<String, () -> Unit>()
    private var number = 0
    private var skipped = 0
    private var lastLayoutLog = 0L
    private var request: String? = null

    /** 위치는 줄의 첫 항목 기준. top 은 여백을 포함한 화면 안 위치. */
    data class Row(val position: Int, val top: Int, val bottom: Int)

    private val manager: Any? get() = ModernReflect.callMethod(recycler, "getLayoutManager")
    private val scrollState: Int get() = ModernReflect.callMethod(recycler, "getScrollState") as Int

    fun owns(view: Any?): Boolean = view === recycler
    fun ownsManager(value: Any?): Boolean = value != null && value === manager

    // ── 미루기 ──

    /** 스크롤 중이면 [action] 을 멈춘 뒤로 미루고 true. 같은 [key] 는 마지막 것만 남음. */
    fun defer(key: String, action: () -> Unit): Boolean {
        if (scrollState == 0) return false
        if (deferred.remove(key) == null) log("$key deferred until the scroll ends, state=$scrollState")
        deferred[key] = action
        return true
    }

    /** 스크롤이 멈춘 다음 순서대로 실행. 상태가 바뀌는 도중에는 목록을 고칠 수 없으므로 다음 차례로 넘김. */
    fun onScrollState(state: Int) {
        if (state == 0 && deferred.isNotEmpty()) recycler.post(::flush)
    }

    private fun flush() {
        if (deferred.isEmpty() || scrollState != 0) return
        val actions = deferred.toMap()
        deferred.clear()
        for ((key, action) in actions) {
            log("$key applied after the scroll")
            runCatching(action).onFailure { HookLog.w(TAG, "Library list: $key failed", it) }
        }
    }

    /** 멈춤 신호를 놓쳤을 때도 미룬 일이 남지 않도록 그리기 전마다 확인함. */
    fun onFrame() {
        if (deferred.isNotEmpty() && scrollState == 0) recycler.post(::flush)
    }

    fun clear() = deferred.clear()

    // ── 기준 줄 ──

    /** [chosen] 이 여백 끝에 딱 걸쳐 끌려 내려갈 줄이면 바로 아래 줄을 돌려줌. */
    fun keepAnchor(chosen: View): View {
        val manager = manager ?: return chosen
        val row = row(manager, chosen)
        if (!LauncherCategoryPageRules.anchorSnaps(row.top, row.bottom, recycler.paddingTop)) return chosen
        val views = (0 until recycler.childCount).map(recycler::getChildAt)
            .filter { it !== chosen && !removed(it) }
        val rows = views.map { row(manager, it) }
        val index = LauncherCategoryPageRules.rowBelow(row.position, row.bottom, rows.map { it.position }, rows.map { it.top })
        if (index < 0) {
            log("row edge on padding ${recycler.paddingTop}, no row below $row")
            return chosen
        }
        log("jump prevented: row edge on padding ${recycler.paddingTop}, anchor $row -> ${rows[index]}, " +
            "stock would move the list by ${recycler.paddingTop - row.top}, state=$scrollState")
        return views[index]
    }

    private fun removed(view: View): Boolean =
        ModernReflect.callMethod(ModernReflect.callMethod(recycler, "getChildViewHolder", view), "isRemoved") == true

    private fun row(manager: Any, view: View): Row {
        val margins = view.layoutParams as? ViewGroup.MarginLayoutParams
        return Row(ModernReflect.callMethod(manager, "getPosition", view) as Int,
            ModernReflect.callMethod(manager, "getDecoratedTop", view) as Int - (margins?.topMargin ?: 0),
            ModernReflect.callMethod(manager, "getDecoratedBottom", view) as Int + (margins?.bottomMargin ?: 0))
    }

    // ── 로그 ──

    /** 짧은 시간에 되풀이되는 같은 내용도 남도록 번호를 붙임. */
    private fun log(message: String) = HookLog.i(TAG, "Library list ${++number}: $message")

    fun logPadding(source: String, before: Int, after: Int) {
        if (before != after) log("top padding $before -> $after by $source, state=$scrollState")
    }

    fun logUpdate(event: String, args: List<Any?>) =
        log("$event(${args.filterIsInstance<Int>().joinToString()}), state=$scrollState")

    /** 배치를 처음 요청한 쪽을 기억해 두었다가 배치 로그에 붙임. */
    fun noteRequest() {
        if (request != null || recycler.isLayoutRequested || recycler.width == 0) return
        request = Throwable().stackTrace.asSequence()
            .filterNot { frame -> IGNORED.any { frame.className.startsWith(it) } }
            .take(6).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" }
    }

    private fun firstRow(manager: Any): Row? = (0 until recycler.childCount).asSequence().map(recycler::getChildAt)
        .map { row(manager, it) }.filter { it.position >= 0 && it.bottom > recycler.paddingTop }
        .minWithOrNull(compareBy({ it.top }, { it.position }))

    fun <T> traceLayout(native: () -> T): T {
        val manager = manager ?: return native()
        val before = runCatching { firstRow(manager) }.getOrNull()
        val result = native()
        runCatching {
            val same = before?.let { ModernReflect.callMethod(manager, "findViewByPosition", it.position) as? View }
                ?.let { row(manager, it) }
            val moved = if (before != null && same != null) same.top - before.top else 0
            val now = SystemClock.uptimeMillis()
            // 위치가 바뀐 배치는 모두, 그대로인 배치는 1초에 네 번까지만 남김.
            if (moved == 0 && now - lastLayoutLog < 250L) skipped++
            else {
                lastLayoutLog = now
                log("layout moved=$moved, before=$before, after=${same ?: firstRow(manager)}, padding=${recycler.paddingTop}, " +
                    "state=$scrollState, quiet=$skipped, request=$request")
                skipped = 0
            }
        }.onFailure { HookLog.w(TAG, "Library list: layout log unavailable", it) }
        request = null
        return result
    }

    private companion object {
        const val TAG = "LauncherCategoryPage"
        val IGNORED = listOf("java.", "jdk.", "android.view.", "android.os.", "android.app.", "com.android.internal.",
            "dalvik.", "org.lsposed.", "io.github.libxposed.", "LSPHooker", "com.mi.onextbox.lsp.LauncherLibraryList")
    }
}
