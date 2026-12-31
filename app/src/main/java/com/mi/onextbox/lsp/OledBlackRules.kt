package com.mi.onextbox.lsp

/** Which colours turn into pure black, and which processes are never touched. No Android dependency. */
internal object OledBlackRules {
    /** R, G and B must all be at or below this: #0B0B0B changes, #191919 stays. */
    const val MAX_LEVEL = 0x12
    /** A larger difference between R, G and B is a tint, not a grey. */
    const val MAX_SPREAD = 6

    /** A fault here would take the whole phone's UI down, so these are skipped even when chosen. */
    private val excluded = setOf(
        "android", "system", "system_server", "com.android.systemui",
        "com.android.launcher", "com.oppo.launcher", "net.oneplus.launcher", "com.mi.onextbox",
    )

    fun isExcluded(name: String): Boolean = name.substringBefore(':') in excluded

    fun matches(argb: Int): Boolean {
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        val max = maxOf(r, g, b)
        if (max == 0 || max > MAX_LEVEL || argb ushr 24 == 0) return false
        return max - minOf(r, g, b) <= MAX_SPREAD
    }

    /** Keeps the alpha and clears RGB. */
    fun blacken(argb: Int): Int = argb and 0xFF000000.toInt()

    /** Alpha of a SRC_IN tint: the product of both alphas. */
    fun blackWithAlpha(alphaA: Int, alphaB: Int): Int = (alphaA * alphaB + 127) / 255 shl 24
}
