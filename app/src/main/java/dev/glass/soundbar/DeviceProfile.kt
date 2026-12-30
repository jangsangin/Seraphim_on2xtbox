package dev.glass.soundbar

/** Reflection-verified SystemUI volume contracts (platform blur vs legacy edge stroke), not device-model locks. */
internal enum class DeviceProfile(
    val backgroundOwner: String?,
    val backgroundField: String,
    val visualBoundsMethod: String,
    val usesLegacyEdgeStroke: Boolean,
) {
    LEGACY_DYNAMIC_BLUR(null, "mVolumeBackgroundBlurDrawable", "resolveVisualCapsuleInto", true),
    PLATFORM_BLUR("blurHostHelper", "panelBackground", "resolveVisualShapeInto", false);

    companion object {
        @Volatile var current: DeviceProfile? = null
            private set
        var detectionSummary: String = "not detected"
            private set

        fun detect(loader: ClassLoader): DeviceProfile? {
            val attempts = mutableListOf<String>()
            current = select { profile ->
                runCatching {
                    val view = Class.forName("com.oplus.systemui.volume.view.OplusVolumeDialogView", false, loader)
                    val slider = Class.forName("com.oplus.systemui.volume.OplusVolumeSeekBar", false, loader)
                    val host = fieldType(slider, "mMaterialHost")
                    listOf("mDialogView", "mVolumeRecyclerview", "volumeListAdapter", "volumeInteractor", "mMoreRowStreamLl").forEach {
                        fieldType(view, it)
                    }
                    verifyContract(profile, view, host)
                    if (profile.usesLegacyEdgeStroke) {
                        Class.forName("com.oplus.systemui.volume.utils.material.OplusVolumeSettingsButtonMaterialHost", false, loader)
                    }
                }.fold(
                    onSuccess = { attempts += "$profile matched"; true },
                    onFailure = { attempts += "$profile rejected: ${it.javaClass.simpleName}: ${it.message}"; false }
                )
            }
            detectionSummary = "source=contract-scan selected=$current; ${attempts.joinToString("; ")}"
            return current
        }

        /** Scan verified SystemUI volume contracts in priority order (platform blur first, then legacy). */
        fun select(matches: (DeviceProfile) -> Boolean): DeviceProfile? =
            listOf(PLATFORM_BLUR, LEGACY_DYNAMIC_BLUR).firstOrNull(matches)

        fun verifyContract(profile: DeviceProfile, view: Class<*>, host: Class<*>) {
            val owner = profile.backgroundOwner?.let { fieldType(view, it) } ?: view
            fieldType(owner, profile.backgroundField)
            host.getMethod(profile.visualBoundsMethod, android.graphics.Rect::class.java)
        }

        private fun fieldType(owner: Class<*>, name: String): Class<*> {
            var type: Class<*>? = owner
            while (type != null) {
                try { return type.getDeclaredField(name).type }
                catch (_: NoSuchFieldException) { type = type.superclass }
            }
            throw NoSuchFieldException("${owner.name}.$name")
        }
    }
}
