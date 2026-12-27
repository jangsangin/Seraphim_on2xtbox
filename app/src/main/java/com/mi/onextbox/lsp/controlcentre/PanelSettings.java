package com.mi.onextbox.lsp.controlcentre;

import android.content.SharedPreferences;
import java.util.List;

/**
 * Keys and values of the Control Centre grid in ONextBox's LSPosed preferences (written by the ONextBox app,
 * read in SystemUI). The Yamada app's own settings screen, hot-reload requests and reset are not part of
 * ONextBox, so only the keys and the parsing of the stored values live here. Keys that the ONextBox app does
 * not write fall back to their defaults (stock radii, 100% icons, normal-width folders, names shown).
 */
public final class PanelSettings {
    /** Grid on/off: the ONextBox "Control Centre grid" switch. */
    public static final String ENABLED = "systemui_control_centre_grid_enabled";
    /** Opening cascade in percent (0..200); absent means 100, the system cascade. */
    public static final String CASCADE = "systemui_control_centre_grid_cascade";
    /** Tile corner radii and icon size, stored as "radius,r0,r1,r2,r3,r4,r5,iconPercent". */
    public static final String APPEARANCE = "systemui_control_centre_grid_appearance";
    /** Legacy switch: open folders with wide (2x1) tiles. Only read when {@link #FOLDER_TILE_SIZE} is absent. */
    public static final String WIDE_FOLDERS = "systemui_control_centre_grid_wide_folders";
    /** Tile size inside an open folder: one of {@link #FOLDER_TILE_SIZES}; absent falls back to the legacy switch. */
    public static final String FOLDER_TILE_SIZE = "systemui_control_centre_grid_folder_tile_size";
    /** Folder tile sizes, in the order the ONextBox app offers them (columns x rows). */
    public static final List<String> FOLDER_TILE_SIZES = List.of("1x1", "2x1", "2x2", "4x1");
    /** Show the stock tile names under the compact tiles (and under folder members); absent means on. */
    public static final String TILE_NAMES = "systemui_control_centre_grid_tile_names";
    /** Portrait tiles and spacing in the stock control centre's size (seven rows a page); absent means off. */
    public static final String STOCK_TILE_SIZE = "systemui_control_centre_grid_stock_tile_size";
    /** Tiles act on the lock screen (tap, long press, folders) without the unlock screen; absent means off. */
    public static final String LOCK_SCREEN_ACTIONS = "systemui_control_centre_grid_lock_screen_actions";
    /** Vertical page rail (heart and dots) at the right edge that jumps between grid pages; absent means off. */
    public static final String PAGE_RAIL = "systemui_control_centre_grid_page_rail";
    /**
     * Mark of each panel on the page rail, like favourites: a comma list of {@link #RAIL_ICONS} names for the
     * main panel and extra panels 1..4 (the media mark is fixed). Missing or unknown entries use the default.
     */
    public static final String PAGE_RAIL_ICONS = "systemui_control_centre_grid_page_rail_icons";
    /**
     * Control centre theme (from Yamada 1.0.180): one of "system", "dark" or "light"; absent means "system", where the
     * panel follows the system dark mode (Settings, Display and brightness, and the dark mode tile) like stock.
     */
    public static final String SHADE_THEME = "systemui_control_centre_grid_shade_theme";

    public enum ShadeTheme {
        SYSTEM, DARK, LIGHT;

        public static ShadeTheme read(SharedPreferences preferences) {
            return fromValue(preferences.getString(SHADE_THEME, "system"));
        }

        public static ShadeTheme fromValue(String value) {
            if ("dark".equals(value)) return DARK;
            if ("light".equals(value)) return LIGHT;
            return SYSTEM;
        }

        public String settingValue() {
            return switch (this) {
                case SYSTEM -> "system";
                case DARK -> "dark";
                case LIGHT -> "light";
            };
        }
    }
    /** Rail marks, in the order the ONextBox app offers them. */
    public static final List<String> RAIL_ICONS = List.of("heart", "music", "signal", "star", "home", "dot");
    /** Panels whose rail mark can be chosen: the main panel and the four extra panels. */
    public static final int RAIL_ICON_PAGES = 5;

    /**
     * The ONextBox "Control Centre corners" page (QsTileCornerSettings): an on/off switch and one percentage per
     * tile size (-1 = system). Its hook only reaches the stock panel's tiles, so the grid reads the same keys itself.
     */
    public static final String STOCK_CORNERS_ENABLED = "systemui_qs_tile_corner_enabled";
    private static final String STOCK_CORNER_PREFIX = "systemui_qs_tile_corner_radius_percent_";

    static boolean isStockCornerKey(String key) {
        return STOCK_CORNERS_ENABLED.equals(key) || (key != null && key.startsWith(STOCK_CORNER_PREFIX));
    }

    private static final String RADIUS_FORMAT = "radius,";
    // 900 is divisible by both the old 90-degree scale and the 100-percent scale.
    private static final int MAX_RADIUS = 900;

    public record Appearance(List<Integer> radii, int iconPercent) {
        float radiusFraction(TileLayout.Span span) {
            int index = span == null ? -1 : TileLayout.SIZES.indexOf(span);
            int radius = index >= 0 ? radii.get(index) : -1;
            return radius < 0 ? -1 : radius / (float) MAX_RADIUS;
        }

        public float radiusPercent(int index) {
            int radius = radii.get(index);
            return radius < 0 ? -1 : radius / 9f;
        }

        public Appearance withRadiusPercent(int index, int percent) {
            List<Integer> updated = new java.util.ArrayList<>(radii);
            updated.set(index, percent < 0 ? -1 : Math.min(100, percent) * 9);
            return new Appearance(List.copyOf(updated), iconPercent);
        }
    }
    static final Appearance DEFAULT_APPEARANCE = new Appearance(List.of(-1, -1, -1, -1, -1, -1), 100);

    private PanelSettings() {}

    public static Appearance defaultAppearance() { return DEFAULT_APPEARANCE; }

    static Appearance readAppearance(SharedPreferences preferences) {
        String stored = preferences.getString(APPEARANCE, "");
        boolean radiusFormat = stored.startsWith(RADIUS_FORMAT);
        String[] fields = (radiusFormat ? stored.substring(RADIUS_FORMAT.length()) : stored).split(",");
        if (fields.length != 7 && (radiusFormat || fields.length != 9)) return DEFAULT_APPEARANCE;
        try {
            List<Integer> radii = new java.util.ArrayList<>(6);
            for (int i = 0; i < 6; i++) {
                int value = Integer.parseInt(fields[i]);
                radii.add(radiusFormat ? boundedRadius(value) : legacyRadius(value));
            }
            if (fields.length == 9 && "1".equals(fields[6])) {
                java.util.Collections.fill(radii, Math.max(0, legacyRadius(Integer.parseInt(fields[7]))));
            }
            return new Appearance(List.copyOf(radii),
                    Math.max(75, Math.min(150, Integer.parseInt(fields[fields.length - 1]))));
        } catch (NumberFormatException invalid) {
            return DEFAULT_APPEARANCE;
        }
    }

    /**
     * The grid's own radii, with every size it leaves at the system value taken from the ONextBox corner page
     * while that page is switched on (100% = half the short side, the same scale on both).
     */
    static Appearance readAppearanceWithStockCorners(SharedPreferences preferences) {
        Appearance own = readAppearance(preferences);
        if (!preferences.getBoolean(STOCK_CORNERS_ENABLED, false)) return own;
        List<Integer> radii = new java.util.ArrayList<>(own.radii());
        for (int i = 0; i < radii.size() && i < TileLayout.SIZES.size(); i++) {
            if (radii.get(i) >= 0) continue;
            TileLayout.Span span = TileLayout.SIZES.get(i);
            int percent;
            try {
                percent = preferences.getInt(STOCK_CORNER_PREFIX + span.columns() + "x" + span.rows(), -1);
            } catch (ClassCastException invalid) {
                percent = -1;
            }
            if (percent >= 0) radii.set(i, Math.min(100, percent) * 9);
        }
        return new Appearance(List.copyOf(radii), own.iconPercent());
    }

    /** Default rail mark: a heart for the main panel, an antenna for the first extra panel, then dots. */
    public static String defaultRailIcon(int page) { return page == 0 ? "heart" : page == 1 ? "signal" : "dot"; }

    /** Rail marks for pages 1..{@link #RAIL_ICON_PAGES} from the stored comma list. */
    public static List<String> parseRailIcons(String stored) {
        String[] fields = stored == null ? new String[0] : stored.split(",", -1);
        List<String> icons = new java.util.ArrayList<>(RAIL_ICON_PAGES);
        for (int i = 0; i < RAIL_ICON_PAGES; i++) {
            String field = i < fields.length ? fields[i].trim() : "";
            icons.add(RAIL_ICONS.contains(field) ? field : defaultRailIcon(i));
        }
        return List.copyOf(icons);
    }

    /** Stored form of {@link #parseRailIcons}. */
    public static String formatRailIcons(List<String> icons) {
        return String.join(",", parseRailIcons(String.join(",", icons)));
    }

    /** Tile size of an open folder's members: the chosen size, else the legacy "wide folders" switch. */
    static TileLayout.Span readFolderSpan(SharedPreferences preferences) {
        String stored = preferences.getString(FOLDER_TILE_SIZE, "");
        if (!FOLDER_TILE_SIZES.contains(stored)) {
            return preferences.getBoolean(WIDE_FOLDERS, false) ? TileLayout.Span.WIDE : TileLayout.Span.SMALL;
        }
        return switch (stored) {
            case "2x1" -> TileLayout.Span.WIDE;
            case "2x2" -> TileLayout.Span.LARGE;
            case "4x1" -> TileLayout.Span.FULL_WIDE;
            default -> TileLayout.Span.SMALL;
        };
    }

    static List<String> readRailIcons(SharedPreferences preferences) {
        return parseRailIcons(preferences.getString(PAGE_RAIL_ICONS, ""));
    }

    private static int boundedRadius(int radius) { return radius < 0 ? -1 : Math.min(MAX_RADIUS, radius); }

    private static int legacyRadius(int value) { return value < 0 ? -1 : Math.min(90, value) * 10; }
}
