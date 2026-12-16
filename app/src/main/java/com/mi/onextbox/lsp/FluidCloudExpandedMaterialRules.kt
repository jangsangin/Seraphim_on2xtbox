package com.mi.onextbox.lsp

/** Expanded-card color parameters from PuiThemePluginColor.apk, not an installed overlay. */
internal object FluidCloudExpandedMaterialRules {
    const val BLEND_COLOR = 0x2a585858
    const val MIX_COLOR = 0x20282828
    const val GRADIENT_COLOR = 0x40000000
    const val NO_BLUR_COLOR = 0x50282828
    const val MATERIAL_MODE = 4

    /** R8 package the 17.99 plugin (and later) moved its obfuscated classes into. */
    const val R8_PACKAGE = "${FluidCloudMaterialRules.PLUGIN_PACKAGE}.r8."

    /** Classes known to own the expanded-card background builder, oldest first. */
    val BUILDER_OWNERS = listOf(
        "com.heytap.log.nx.obus.a",
        "${R8_PACKAGE}t41",
    )

    fun blurModeOwners(separateOverlay: Boolean): List<String> {
        val plugin = FluidCloudMaterialRules.PLUGIN_PACKAGE
        return if (separateOverlay) listOf("$plugin.seedling.util.d", "${R8_PACKAGE}b50")
        else listOf("$plugin.seedling.util.e")
    }

    /** Native callers that may inline the builder; deoptimized so the hook always runs. */
    fun builderCallers(r8Layout: Boolean): List<Pair<String, List<String>>> {
        val plugin = FluidCloudMaterialRules.PLUGIN_PACKAGE
        return listOf(
            "$plugin.seedling.card.ui.view.CardBackgroundView" to listOf("onAttachedToWindow", "onConfigurationChanged"),
            "$plugin.seedling.card.ui.view.InstantContainer" to listOf(if (r8Layout) "v" else "u"),
            (if (r8Layout) "${R8_PACKAGE}jk" else "$plugin.seedling.capsule.g") to listOf("onLayoutChange"),
        )
    }

    fun isBackgroundHost(className: String?, instantContent: Boolean): Boolean =
        className == "${FluidCloudMaterialRules.PLUGIN_PACKAGE}.seedling.card.ui.view.CardBackgroundView" || instantContent

    fun shouldReplaceParams(scoped: Boolean, mode: Int, blendSize: Int?, mixSize: Int?): Boolean =
        scoped && mode == MATERIAL_MODE && blendSize == 4 && mixSize == 4

    fun rgba(color: Int): FloatArray = floatArrayOf(
        ((color ushr 16) and 255) / 255f,
        ((color ushr 8) and 255) / 255f,
        (color and 255) / 255f,
        ((color ushr 24) and 255) / 255f,
    )
}

/** Restricts shared framework hooks to one native expanded-card background initialization. */
internal class FluidCloudExpandedBuildScope {
    data class Style(val modernBlur: Boolean)

    private val active = ThreadLocal<Style>()
    val current: Style? get() = active.get()

    fun <T> duringBuild(style: Style?, build: () -> T): T {
        val previous = active.get()
        if (style == null) active.remove() else active.set(style)
        return try {
            build()
        } finally {
            if (previous == null) active.remove() else active.set(previous)
        }
    }
}
