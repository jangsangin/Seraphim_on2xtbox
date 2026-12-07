package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Stock quick tiles for rail panels that are not in the main panel. Rail panels choose from every stock
 * tile, so the tiles the main panel lacks are created through the stock tile host (the one that made the
 * main panel's tiles) and kept here until the control centre session ends.
 */
final class RailTilePool {
    private final NativeTile.Api api;
    private final Context context;
    private final Map<String, NativeTile> created = new LinkedHashMap<>();
    private final Set<String> failed = new LinkedHashSet<>();
    private List<String> stockSpecs;
    private Object host;
    private Method createTile;
    private boolean hostLogged;

    RailTilePool(NativeTile.Api api, Context context) {
        this.api = api;
        this.context = context;
    }

    /**
     * Every tile a rail panel can show: the main panel's tiles first (in stock order), then the rest of the
     * stock tiles, created on first use.
     */
    Map<String, NativeTile> tiles(Map<String, NativeTile> main) {
        Map<String, NativeTile> result = new LinkedHashMap<>(main);
        if (!findHost(main)) return result;
        for (String spec : stockSpecs()) {
            if (result.containsKey(spec)) continue;
            NativeTile tile = created.get(spec);
            if (tile == null && !failed.contains(spec)) tile = create(spec);
            if (tile != null) result.put(spec, tile);
        }
        // Tiles a rail panel picked earlier stay available after the main panel drops them.
        for (var entry : created.entrySet()) result.putIfAbsent(entry.getKey(), entry.getValue());
        return result;
    }

    /** Creates a stock tile for a spec a rail panel saved but the stock list no longer names. */
    NativeTile tile(String spec, Map<String, NativeTile> main) {
        NativeTile tile = main.get(spec);
        if (tile != null) return tile;
        tile = created.get(spec);
        if (tile != null || failed.contains(spec) || !findHost(main)) return tile;
        return create(spec);
    }

    private boolean findHost(Map<String, NativeTile> main) {
        if (createTile != null) return true;
        for (NativeTile tile : main.values()) {
            Object stock = tile.stockTile();
            if (stock == null) continue;
            try {
                Method getHost = method(stock.getClass(), "getHost");
                Object candidate = getHost != null ? getHost.invoke(stock) : null;
                if (candidate == null) {
                    candidate = ControlCentreModule.field(stock.getClass(), "mHost").get(stock);
                }
                Method create = candidate != null ? method(candidate.getClass(), "createTile", String.class) : null;
                if (create != null) {
                    host = candidate;
                    createTile = create;
                    Log.i(ControlCentreModule.TAG, "Rail tiles: stock host " + candidate.getClass().getName());
                    return true;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                if (!hostLogged) Log.w(ControlCentreModule.TAG, "Rail tiles: no stock tile host", error);
                hostLogged = true;
            }
        }
        if (!hostLogged && !main.isEmpty()) {
            hostLogged = true;
            Log.w(ControlCentreModule.TAG, "Rail tiles: no stock tile host, only main panel tiles are offered");
        }
        return false;
    }

    private NativeTile create(String spec) {
        try {
            Object stock = createTile.invoke(host, spec);
            if (stock == null) {
                failed.add(spec);
                return null;
            }
            Method setSpec = method(stock.getClass(), "setTileSpec", String.class);
            if (setSpec != null) setSpec.invoke(stock, spec);
            NativeTile tile = new NativeTile(api, spec, context, stock);
            created.put(spec, tile);
            return tile;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            failed.add(spec);
            Log.w(ControlCentreModule.TAG, "Rail tiles: unable to create " + spec, error);
            return null;
        }
    }

    private List<String> stockSpecs() {
        if (stockSpecs != null) return stockSpecs;
        Set<String> specs = new LinkedHashSet<>();
        for (String name : new String[]{"quick_settings_tiles_stock", "quick_settings_tiles_default",
                "quick_settings_tiles"}) {
            int id = context.getResources().getIdentifier(name, "string", "com.android.systemui");
            if (id == 0) continue;
            try {
                for (String spec : context.getResources().getString(id).split(",")) {
                    spec = spec.trim();
                    if (!spec.isEmpty() && !spec.equals("default")) specs.add(spec);
                }
            } catch (RuntimeException ignored) {
                // A missing list leaves the main panel's tiles.
            }
        }
        stockSpecs = new ArrayList<>(specs);
        Log.i(ControlCentreModule.TAG, "Rail tiles: " + stockSpecs.size() + " stock specs");
        return stockSpecs;
    }

    /** Stops and destroys the tiles this pool created. */
    void release() {
        for (NativeTile tile : created.values()) {
            Object stock = tile.stockTile();
            try {
                Method destroy = method(stock.getClass(), "destroy");
                if (destroy != null) destroy.invoke(stock);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                Log.w(ControlCentreModule.TAG, "Rail tiles: unable to destroy " + tile.id(), error);
            }
        }
        created.clear();
        failed.clear();
    }

    private static Method method(Class<?> owner, String name, Class<?>... parameters) {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name, parameters);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException next) {
                // Keep looking in the superclass.
            }
        }
        try {
            return owner.getMethod(name, parameters);
        } catch (NoSuchMethodException missing) {
            return null;
        }
    }
}
