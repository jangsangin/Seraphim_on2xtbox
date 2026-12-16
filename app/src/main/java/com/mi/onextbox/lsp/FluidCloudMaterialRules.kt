package com.mi.onextbox.lsp

/** Only expanded/notification templates participate, never capsules or generic QS tiles. */
internal object FluidCloudMaterialRules {
    const val PLUGIN_PACKAGE = "com.oplus.systemui.plugins"
    const val CUSTOM_CARD = "CUSTOM"
    const val NOTIFICATION_CARD = "NOTIFICATION"
    const val PAGE_PACKAGE = "$PLUGIN_PACKAGE.shared.template.page.entity"
    const val SINGLE_BACKGROUND = "$PAGE_PACKAGE.SingleCardPage\$bind\$1\$4\$4"
    const val MINI_BACKGROUND = "$PAGE_PACKAGE.j"

    /** Mini-card background lambda: owner class plus its branch and page fields. */
    data class MiniBackground(val className: String, val branchField: String, val pageField: String)

    val MINI_BACKGROUNDS = listOf(
        MiniBackground(MINI_BACKGROUND, "b", "c"),
        MiniBackground("$PLUGIN_PACKAGE.r8.su0", "c", "d"),
    )

    /**
     * Template view wrappers. [configMethod] takes the UI Bundle, [flagMethod] the int content
     * flag (seedling: disableContentBgColor; classic: disableBgColor when [flagSetsBackground]).
     */
    data class TemplateWrapper(
        val className: String,
        val seedling: Boolean,
        val configMethod: String,
        val flagMethod: String?,
        val flagSetsBackground: Boolean,
        val r8: Boolean,
    )

    val TEMPLATE_WRAPPERS = listOf(
        TemplateWrapper("com.oplus.systemui.livealert.seedling.origin.F", true, "p", "t", false, false),
        TemplateWrapper("com.oplus.systemui.livealert.classic.origin.o", false, "p", "t", true, false),
        TemplateWrapper("com.oplus.systemui.livealert.notification.origin.e", false, "p", "t", true, false),
        // ColorOS 17.99 plugin: everything moved into the r8 package.
        TemplateWrapper("$PLUGIN_PACKAGE.r8.kc1", true, "o", "s", false, true),
        TemplateWrapper("$PLUGIN_PACKAGE.r8.by0", false, "o", "s", true, true),
        TemplateWrapper("$PLUGIN_PACKAGE.r8.j00", false, "o", null, false, true),
    )

    fun isR8Layout(loader: ClassLoader): Boolean =
        runCatching { Class.forName("$PLUGIN_PACKAGE.r8.t41", false, loader) }.isSuccess

    fun notificationMode(night: Boolean): String = if (night) "SHADE_DARK" else "SHADE_LIGHT"

    fun notificationMode(night: Boolean, nativeMode: String?): String =
        nativeMode?.takeIf(::isNotificationMode)
            ?: notificationMode(night)

    fun isNotificationMode(mode: String?): Boolean = when (mode) {
        "SHADE_LIGHT", "SHADE_DARK", "WALLPAPER_A", "WALLPAPER_B" -> true
        else -> false
    }

    fun isExpandedTemplate(size: String?): Boolean =
        size == "VIEW_SIZE_MD" || size == "VIEW_SIZE_LG" || size == "VIEW_SIZE_IMMERSIVE"

    fun shouldUseNotificationMaterial(enabled: Boolean, cardType: String?): Boolean =
        enabled && cardType == CUSTOM_CARD

    fun shouldClearMiniBackground(enabled: Boolean, branch: Int): Boolean = enabled && branch != 0

    fun blurAmount(alpha: Int): Float = alpha.coerceIn(0, 255) / 255f

    fun canClearTemplate(enabled: Boolean, nativeRendererReady: Boolean, blurDisabled: Boolean): Boolean =
        enabled && nativeRendererReady && !blurDisabled

    fun canUseReference(mode: String?, referenceMode: String?, colorized: Boolean, stacked: Boolean): Boolean =
        isNotificationMode(mode) && mode == referenceMode && !colorized && !stacked

    data class StyleKey(
        val mode: String,
        val night: Boolean,
        val motion: Boolean,
        val width: Int,
        val height: Int,
        val resources: Int,
        val revision: Int,
    )
}
