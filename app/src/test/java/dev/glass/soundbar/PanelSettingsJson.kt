package dev.glass.soundbar

/** The upstream tests round-trip through a JSON backup. Here the stored values take its place. */
internal object PanelSettingsJson {
    fun encode(settings: PanelSettings): Map<String, Any?> = settings.toValues() + ("enabled" to settings.enabled)
    fun decode(values: Map<String, Any?>): Result<PanelSettings> = runCatching { PanelSettings.fromValues(values) }
}
