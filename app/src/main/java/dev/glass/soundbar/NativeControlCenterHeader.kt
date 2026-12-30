package dev.glass.soundbar

import android.content.Context
import android.view.View
import java.util.WeakHashMap

internal enum class ControlCenterHeaderButton { EDIT, SETTINGS }

internal object ControlCenterHeaderPolicy {
    const val VISIBILITY_GONE = 8

    fun shouldHide(settings: PanelSettings, button: ControlCenterHeaderButton): Boolean {
        if (!settings.enabled) return false
        return when (button) {
            ControlCenterHeaderButton.EDIT -> settings.hideControlCenterEditButton
            ControlCenterHeaderButton.SETTINGS -> settings.hideControlCenterSettingsButton
        }
    }

    fun resolveVisibility(
        shouldHide: Boolean,
        currentVisibility: Int,
        savedStockVisibility: Int?,
    ): Pair<Int, Int?> {
        return if (shouldHide) {
            val stock = if (currentVisibility != VISIBILITY_GONE) {
                currentVisibility
            } else {
                savedStockVisibility ?: VISIBILITY_GONE
            }
            VISIBILITY_GONE to stock
        } else {
            if (savedStockVisibility != null) {
                savedStockVisibility to null
            } else {
                currentVisibility to null
            }
        }
    }
}

internal object NativeControlCenterHeader {
    private val savedVisibilities = WeakHashMap<View, Int>()
    private val editFieldNames = arrayOf("editBtn", "editBtnRedDot")
    private val quickEntranceSettingsFieldNames = arrayOf(
        "settingsButton",
        "settingsButtonRemote",
        "settingsButtonIcon",
    )
    private val footerSettingsFieldNames = arrayOf("mSettingsButton", "mSettingsButtonIcon")

    fun syncQuickEntrance(component: Any) {
        val context = resolveContext(component) ?: return
        val settings = PanelSettings.read(context)
        syncFieldViews(component, editFieldNames, ControlCenterHeaderButton.EDIT, settings)
        syncFieldViews(component, quickEntranceSettingsFieldNames, ControlCenterHeaderButton.SETTINGS, settings)
    }

    fun syncFooter(footer: View) {
        val settings = PanelSettings.read(footer.context)
        syncFieldViews(footer, footerSettingsFieldNames, ControlCenterHeaderButton.SETTINGS, settings)
    }

    private fun resolveContext(component: Any): Context? {
        (Reflect.fieldOrNull(component, "view") as? View)?.context?.let { return it }
        for (name in editFieldNames) {
            (Reflect.fieldOrNull(component, name) as? View)?.context?.let { return it }
        }
        for (name in quickEntranceSettingsFieldNames) {
            (Reflect.fieldOrNull(component, name) as? View)?.context?.let { return it }
        }
        return null
    }

    private fun syncFieldViews(
        owner: Any,
        fieldNames: Array<String>,
        button: ControlCenterHeaderButton,
        settings: PanelSettings,
    ) {
        for (name in fieldNames) {
            val view = runCatching { Reflect.fieldOrNull(owner, name) as? View }.getOrNull() ?: continue
            syncView(view, button, settings)
        }
    }

    private fun syncView(view: View, button: ControlCenterHeaderButton, settings: PanelSettings) {
        val hide = ControlCenterHeaderPolicy.shouldHide(settings, button)
        synchronized(savedVisibilities) {
            val (target, nextSaved) = ControlCenterHeaderPolicy.resolveVisibility(
                hide,
                view.visibility,
                savedVisibilities[view],
            )
            if (nextSaved == null) {
                savedVisibilities.remove(view)
            } else {
                savedVisibilities[view] = nextSaved
            }
            if (view.visibility != target) {
                view.visibility = target
            }
        }
    }
}
