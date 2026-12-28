package com.mi.onextbox.lsp.controlcentre;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class GridPreferences {
    private final SharedPreferences preferences;
    private final Map<String, TileLayout.Span> sizes = new HashMap<>();
    private final Map<String, TileLayout.Position> positions = new HashMap<>();
    private final Set<String> manuallyPlaced = new HashSet<>();
    private final List<String> legacyOrder = new ArrayList<>();

    GridPreferences(SharedPreferences preferences) {
        this.preferences = preferences;
        try {
            JSONObject saved = new JSONObject(preferences.getString("layout", "{}"));
            JSONArray savedOrder = saved.optJSONArray("order");
            if (savedOrder != null) {
                for (int i = 0; i < savedOrder.length(); i++) legacyOrder.add(savedOrder.getString(i));
            }
            JSONObject savedSizes = saved.optJSONObject("sizes");
            if (savedSizes != null) {
                savedSizes.keys().forEachRemaining(id -> {
                    JSONArray size = savedSizes.optJSONArray(id);
                    if (size == null) return;
                    try {
                        sizes.put(id, new TileLayout.Span(size.optInt(0), size.optInt(1)));
                    } catch (IllegalArgumentException ignored) {
                        // A malformed size uses the tile's default.
                    }
                });
            }
            JSONObject savedPositions = saved.optJSONObject("positions");
            if (savedPositions != null) {
                savedPositions.keys().forEachRemaining(id -> {
                    JSONArray position = savedPositions.optJSONArray(id);
                    if (position != null) positions.put(id,
                            new TileLayout.Position(position.optInt(0, -1), position.optInt(1, -1)));
                });
            }
            JSONArray savedManual = saved.optJSONArray("manuallyPlaced");
            if (savedManual != null) {
                for (int i = 0; i < savedManual.length(); i++) manuallyPlaced.add(savedManual.getString(i));
            }
        } catch (JSONException ignored) {
            legacyOrder.clear();
        }
    }

    TileLayout.Span size(String id, TileLayout.Span fallback) {
        return sizes.getOrDefault(id, fallback);
    }

    TileLayout.Span catalogDevice() {
        return switch (preferences.getInt("catalog_my_devices", 0)) {
            case 2 -> TileLayout.Span.WIDE;
            case 4 -> TileLayout.Span.FULL_WIDE;
            default -> null;
        };
    }

    void setCatalogDevice(TileLayout.Span size) {
        preferences.edit().putInt("catalog_my_devices", size == null ? 0 : size.columns()).apply();
    }

    /** Tiles of each extra rail panel (each panel its own list; a tile may be in several panels). */
    List<List<String>> railPanels() {
        List<List<String>> result = new ArrayList<>();
        try {
            JSONArray panels = new JSONArray(preferences.getString("rail_panels", "[]"));
            for (int i = 0; i < panels.length() && result.size() < PageRail.MAX_EXTRA_PANELS; i++) {
                JSONArray specs = panels.optJSONArray(i);
                List<String> ids = new ArrayList<>();
                for (int j = 0; specs != null && j < specs.length(); j++) {
                    String id = specs.optString(j);
                    if (id.isEmpty()) continue;
                    // A list saved while brightness and volume were one card opens as the two tiles.
                    for (String tile : RailPanel.tileIds(id)) if (!ids.contains(tile)) ids.add(tile);
                }
                result.add(ids);
            }
        } catch (JSONException ignored) {
            // A damaged list starts the rail without extra panels.
        }
        return result;
    }

    /**
     * Puts the brightness and volume tiles where a panel had them as one 2x2 card: side by side in its place.
     * Returns whether there was such a card; its own entry is gone afterwards, so this happens once.
     */
    static boolean splitSliderCard(SharedPreferences preferences) {
        try {
            JSONObject saved = new JSONObject(preferences.getString("layout", "{}"));
            JSONObject positions = saved.optJSONObject("positions"), sizes = saved.optJSONObject("sizes");
            JSONArray card = positions == null ? null : positions.optJSONArray(SystemControls.SLIDER_SPEC);
            if (card == null) return false;
            if (sizes == null) saved.put("sizes", sizes = new JSONObject());
            JSONArray manual = saved.optJSONArray("manuallyPlaced");
            Set<String> placed = new HashSet<>();
            for (int i = 0; manual != null && i < manual.length(); i++) placed.add(manual.getString(i));
            boolean cardPlaced = placed.remove(SystemControls.SLIDER_SPEC);
            for (int i = 0; i < SystemControls.SLIDER_IDS.size(); i++) {
                String id = SystemControls.SLIDER_IDS.get(i);
                positions.put(id, new JSONArray().put(card.optInt(0) + i).put(card.optInt(1)));
                sizes.put(id, new JSONArray().put(TileLayout.Span.TALL.columns()).put(TileLayout.Span.TALL.rows()));
                if (cardPlaced) placed.add(id);
                else placed.remove(id);
            }
            positions.remove(SystemControls.SLIDER_SPEC);
            sizes.remove(SystemControls.SLIDER_SPEC);
            saved.put("manuallyPlaced", new JSONArray(placed));
            preferences.edit().putString("layout", saved.toString()).apply();
            return true;
        } catch (JSONException damaged) {
            // The tiles then take the first free places.
            return false;
        }
    }

    void saveRailPanels(List<List<String>> panels) {
        JSONArray saved = new JSONArray();
        for (List<String> ids : panels) saved.put(new JSONArray(ids));
        preferences.edit().putString("rail_panels", saved.toString()).apply();
    }

    TileLayout.Span pluginSize(String id, TileLayout.Span fallback) {
        int columns = preferences.getInt("plugin_width_" + id, 0);
        return switch (columns) {
            case 2 -> TileLayout.Span.WIDE;
            case 4 -> TileLayout.Span.FULL_WIDE;
            default -> fallback;
        };
    }

    void setPluginSize(String id, TileLayout.Span span) {
        SharedPreferences.Editor editor = preferences.edit();
        if (span == null) editor.remove("plugin_width_" + id);
        else editor.putInt("plugin_width_" + id, span.columns());
        editor.apply();
    }

    TileLayout.Position position(String id) { return positions.get(id); }
    boolean manuallyPlaced(String id) { return manuallyPlaced.contains(id); }
    List<String> legacyOrder() { return legacyOrder; }

    Map<String, List<String>> folders() {
        Map<String, List<String>> result = new LinkedHashMap<>();
        JSONObject saved = new JSONObject();
        try {
            saved = new JSONObject(preferences.getString("folders", "{}"));
        } catch (JSONException ignored) {
            // A damaged folder list leaves the individual tiles available.
        }
        JSONObject folders = saved;
        saved.keys().forEachRemaining(id -> {
            JSONArray members = folders.optJSONArray(id);
            if (members == null || !id.startsWith("folder:")) return;
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < members.length(); i++) {
                String member = members.optString(i);
                if (!member.isEmpty() && !ids.contains(member)) ids.add(member);
            }
            if (ids.size() >= 2) result.put(id, ids);
        });
        return result;
    }

    void saveFolders(Map<String, List<String>> folders) {
        JSONObject saved = new JSONObject();
        try {
            for (var entry : folders.entrySet()) saved.put(entry.getKey(), new JSONArray(entry.getValue()));
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        preferences.edit().putString("folders", saved.toString()).apply();
    }

    /** Size of each tile inside its folder (member id to size); tiles without an entry use the default size. */
    Map<String, TileLayout.Span> folderMemberSizes() {
        Map<String, TileLayout.Span> result = new HashMap<>();
        try {
            JSONObject saved = new JSONObject(preferences.getString("folder_member_sizes", "{}"));
            saved.keys().forEachRemaining(id -> {
                String value = saved.optString(id);
                for (TileLayout.Span span : TileLayout.FOLDER_SIZES) {
                    if ((span.columns() + "x" + span.rows()).equals(value)) result.put(id, span);
                }
            });
        } catch (JSONException ignored) {
            // A damaged list means every tile uses the default folder size.
        }
        return result;
    }

    void saveFolderMemberSizes(Map<String, TileLayout.Span> sizes) {
        JSONObject saved = new JSONObject();
        try {
            for (var entry : sizes.entrySet()) {
                saved.put(entry.getKey(), entry.getValue().columns() + "x" + entry.getValue().rows());
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        preferences.edit().putString("folder_member_sizes", saved.toString()).apply();
    }

    void setFolderPosition(String id, TileLayout.Position position) {
        positions.put(id, position);
    }

    void saveLayout(Map<String, TileLayout.Cell> layout, Set<String> manual) {
        Map<String, TileLayout.Span> newSizes = new HashMap<>(sizes);
        Map<String, TileLayout.Position> newPositions = new HashMap<>(positions);
        Set<String> newManual = new HashSet<>(manuallyPlaced);
        newManual.removeAll(layout.keySet());
        newManual.addAll(manual);
        layout.forEach((id, cell) -> {
            newSizes.put(id, cell.span());
            newPositions.put(id, cell.position());
        });
        if (legacyOrder.isEmpty() && sizes.equals(newSizes) && positions.equals(newPositions)
                && manuallyPlaced.equals(newManual)) return;

        JSONObject saved = new JSONObject();
        JSONObject savedSizes = new JSONObject();
        JSONObject savedPositions = new JSONObject();
        try {
            for (Map.Entry<String, TileLayout.Span> entry : newSizes.entrySet()) {
                TileLayout.Span span = entry.getValue();
                savedSizes.put(entry.getKey(), new JSONArray().put(span.columns()).put(span.rows()));
            }
            for (Map.Entry<String, TileLayout.Position> entry : newPositions.entrySet()) {
                TileLayout.Position position = entry.getValue();
                savedPositions.put(entry.getKey(), new JSONArray().put(position.column()).put(position.row()));
            }
            saved.put("sizes", savedSizes);
            saved.put("positions", savedPositions);
            saved.put("manuallyPlaced", new JSONArray(newManual));
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        legacyOrder.clear();
        sizes.clear();
        sizes.putAll(newSizes);
        positions.clear();
        positions.putAll(newPositions);
        manuallyPlaced.clear();
        manuallyPlaced.addAll(newManual);
        preferences.edit().putString("layout", saved.toString()).apply();
    }
}
