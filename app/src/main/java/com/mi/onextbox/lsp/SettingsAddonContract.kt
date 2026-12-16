package com.mi.onextbox.lsp

/**
 * Wire format between the ONextBox app (SettingsAddonProvider) and the add-on pages that
 * SettingsAddonHost draws inside the native Settings app with stock COUI preferences.
 * The app owns every value, label and side effect; Settings only renders rows and forwards changes.
 */
internal object SettingsAddonContract {
    const val AUTHORITY = "com.mi.onextbox.settingsaddon"
    const val SETTINGS_PACKAGE = "com.android.settings"

    const val METHOD_PAGE = "page"
    const val METHOD_SET = "set"
    const val METHOD_ACTION = "action"
    /** Saves an image row: extras carry the picked image (IMAGE_FD, else IMAGE_URI) and the crop (CROP_X/Y/ZOOM). */
    const val METHOD_ARTWORK = "artwork"

    /** Fragment argument that marks a stock Settings fragment as an ONextBox add-on page. */
    const val PAGE_ARG = "onextbox_addon_page"

    const val PAGE_MAIN = "main"
    /** One page per group of features 리노 has turned on: "enabled:<FeaturePageMode name>". */
    const val PAGE_ENABLED_PREFIX = "enabled:"
    const val PAGE_CONTROL_CENTRE = "control_centre"
    const val PAGE_CORE_PATCH = "core_patch"
    const val PAGE_BADGES = "badges"
    const val PAGE_NOTI_PANEL = "noti_panel"
    val pages = listOf(PAGE_MAIN, PAGE_CONTROL_CENTRE, PAGE_CORE_PATCH, PAGE_BADGES, PAGE_NOTI_PANEL)

    // Bundle keys
    const val ROWS = "rows"
    const val TITLE = "title"
    const val COMPACT = "compact"
    const val TYPE = "type"
    const val KEY = "key"
    const val SUMMARY = "summary"
    const val VALUE = "value"
    const val LABELS = "labels"
    const val VALUES = "values"
    const val MIN = "min"
    const val MAX = "max"
    const val ENABLED = "enabled"
    const val INTENT = "intent"
    const val TARGET = "target"
    /** Page rows: packages whose app icon the row shows (first installed wins); MODULE_ICON = the ONextBox icon. */
    const val ICONS = "icons"
    const val MODULE_ICON = "onextbox:module"
    const val CONFIRM = "confirm"
    const val CONFIRM_OK = "confirm_ok"
    const val CONFIRM_CANCEL = "confirm_cancel"
    const val OK = "ok"
    const val MESSAGE = "message"
    const val REFRESH = "refresh"
    /** Slider extras: unit shown after the value, and the value the reset icon restores. */
    const val UNIT = "unit"
    const val DEFAULT = "default"
    /** Optional: "%1$s" template around value+unit, and one value shown as a fixed label (e.g. -1 = 시스템 기본값). */
    const val FORMAT = "format"
    const val SPECIAL_VALUE = "special_value"
    const val SPECIAL_LABEL = "special_label"
    /** Optional: value step (e.g. 500 ms) and display divisor (1000 shows ms as seconds). */
    const val STEP = "step"
    const val DIVISOR = "divisor"
    /** Optional: drop ".0" from divided numbers ("2" not "2.0"), and the value the reset icon stores (e.g. -1). */
    const val TRIM = "trim"
    const val RESET = "reset"
    /** Optional: the app's own text for every bar position, for values it formats in its own way. */
    const val VALUE_LABELS = "value_labels"
    /** Page scope (restart) button: action key, dialog title, button label, dialog message. */
    const val SCOPE = "scope"
    const val SCOPE_TITLE = "scope_title"
    const val SCOPE_LABEL = "scope_label"
    const val SCOPE_MESSAGE = "scope_message"

    const val TYPE_CATEGORY = "category"
    const val TYPE_SWITCH = "switch"
    const val TYPE_CHOICE = "choice"
    const val TYPE_SLIDER = "slider"
    const val TYPE_PAGE = "page"
    const val TYPE_LINK = "link"
    const val TYPE_ACTION = "action"
    const val TYPE_INFO = "info"
    /** A text row: tapping opens a stock dialog with a text field (VALUE = current text, HINT = placeholder). */
    const val TYPE_INPUT = "input"
    /** A colour row: swatch icon; tapping lists LABELS/VALUES (#AARRGGBB, "" = default, COLOR_CUSTOM = type a hex). */
    const val TYPE_COLOR = "color"
    const val HINT = "hint"
    /** Label of the "reboot the whole device" box in the scope dialog; ticking it runs SCOPE_REBOOT instead. */
    const val SCOPE_REBOOT_LABEL = "scope_reboot_label"
    const val SCOPE_REBOOT = "scope_reboot"
    const val COLOR_CUSTOM = "custom"
    /**
     * An image row (OTA 카드 이미지 선택 / 이미지 자르기): Settings opens the gallery (ARTWORK_PICK) or the saved image
     * (IMAGE_URI), shows the crop editor in a stock COUI dialog and sends the result with METHOD_ARTWORK.
     */
    const val TYPE_ARTWORK = "artwork"
    const val ARTWORK_PICK = "artwork_pick"
    const val ARTWORK_CLASSIC = "artwork_classic"
    const val IMAGE_URI = "image_uri"
    const val IMAGE_FD = "image_fd"
    const val CROP_X = "crop_x"
    const val CROP_Y = "crop_y"
    const val CROP_ZOOM = "crop_zoom"
    const val DIALOG_TITLE = "dialog_title"
    const val DIALOG_MESSAGE = "dialog_message"
    val types = setOf(TYPE_CATEGORY, TYPE_SWITCH, TYPE_CHOICE, TYPE_SLIDER, TYPE_PAGE, TYPE_LINK, TYPE_ACTION, TYPE_INFO, TYPE_INPUT,
        TYPE_COLOR, TYPE_ARTWORK)
}
