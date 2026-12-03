package com.mi.onextbox.lsp.controlcentre;

/**
 * Keys of the Control Centre grid in ONextBox's LSPosed preferences (written by the ONextBox app, read in
 * SystemUI). The Yamada app's own settings screen, hot-reload requests and reset are not part of ONextBox.
 */
public final class PanelSettings {
    /** Grid on/off: the ONextBox "Control Centre grid" switch. */
    public static final String ENABLED = "systemui_control_centre_grid_enabled";
    /** Opening cascade in percent (0..200); absent means 100, the system cascade. */
    public static final String CASCADE = "systemui_control_centre_grid_cascade";

    private PanelSettings() {}
}
