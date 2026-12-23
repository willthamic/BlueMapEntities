/*
 * This file is part of BlueMapEntities, licensed under the MIT License (MIT).
 *
 * Copyright (c) Blue <https://www.bluecolored.de>
 * Copyright (c) contributors
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package de.bluecolored.bluemap.entities.beacon;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;
import de.bluecolored.bluemap.core.logger.Logger;
import de.bluecolored.bluemap.entities.RenderFilter;
import de.bluecolored.bluemap.entities.WebFiles;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The beacons of each world, kept in a json asset of every map of that world. The web map loads it with the script
 * this class installs and draws the beams at every distance, since the hires tiles that would otherwise hold them
 * only load close to the camera.
 */
public final class BeaconBeamLayer {

    public static final String ASSET = "bluemap-entities-beacon-beams.json";
    private static final String SCRIPT_RESOURCE = "/web/beacon-beams.js";
    private static final String SCRIPT_PATH = "assets/bluemap-entities/beacon-beams.js";
    private static final long SAVE_DELAY_MILLIS = 2000;

    /** sections are {color (argb), height in blocks}, from the beacon upwards */
    public record Beacon(int x, int y, int z, List<int[]> sections) {

        long key() {
            return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF);
        }

        boolean sameAs(Beacon other) {
            if (x != other.x || y != other.y || z != other.z || sections.size() != other.sections.size()) return false;
            for (int i = 0; i < sections.size(); i++)
                if (!Arrays.equals(sections.get(i), other.sections.get(i))) return false;
            return true;
        }

    }

    private record Area(int minX, int minZ, int maxX, int maxZ, List<Beacon> beacons) {

        boolean contains(Beacon beacon) {
            return beacon.x >= minX && beacon.x <= maxX && beacon.z >= minZ && beacon.z <= maxZ;
        }

    }

    private static final class WorldBeacons {
        final Map<Long, Beacon> beacons = new HashMap<>();
        // areas rendered before the API was there to load the saved list
        final List<Area> pending = new ArrayList<>();
        boolean loaded;
    }

    private static final Object LOCK = new Object();
    private static final Map<String, WorldBeacons> worlds = new HashMap<>();
    private static final Set<String> dirty = new HashSet<>();
    private static final ScheduledExecutorService saver = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "bluemap-entities-beacon-beams");
        thread.setDaemon(true);
        return thread;
    });

    private BeaconBeamLayer() {}

    public static void init() {
        BlueMapAPI.onEnable(BeaconBeamLayer::onEnable);
        BlueMapAPI.onDisable(BeaconBeamLayer::onDisable);
    }

    /** Replaces every beacon the layer has in the area (inclusive bounds) with the given ones. */
    public static void replaceArea(String worldId, int minX, int minZ, int maxX, int maxZ, List<Beacon> beacons) {
        Area area = new Area(minX, minZ, maxX, maxZ, beacons);
        synchronized (LOCK) {
            WorldBeacons world = worlds.computeIfAbsent(worldId, id -> new WorldBeacons());
            if (!world.loaded) BlueMapAPI.getInstance().ifPresent(api -> load(api, worldId, world));
            if (!world.loaded) {
                world.pending.add(area);
                return;
            }
            if (apply(world, area)) markDirty(worldId);
        }
    }

    private static void onEnable(BlueMapAPI api) {
        if (!RenderFilter.isBeaconBeams() || !RenderFilter.isBeaconBeamsEverywhere()) return;
        installScript(api);

        synchronized (LOCK) {
            worlds.forEach((worldId, world) -> {
                if (!world.loaded) load(api, worldId, world);
            });
            for (String worldId : dirty)
                saver.schedule(() -> save(worldId), SAVE_DELAY_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    private static void onDisable(BlueMapAPI api) {
        Map<String, String> unsaved = new HashMap<>();
        synchronized (LOCK) {
            for (String worldId : dirty) {
                WorldBeacons world = worlds.get(worldId);
                if (world != null && world.loaded) unsaved.put(worldId, toJson(world.beacons.values()));
            }
            dirty.clear();
            // the maps may be different after a reload, so read the list again then
            worlds.clear();
        }
        unsaved.forEach((worldId, json) -> write(api, worldId, json));
    }

    private static void installScript(BlueMapAPI api) {
        try {
            byte[] script = WebFiles.resource(SCRIPT_RESOURCE);
            WebFiles.write(api.getWebApp().getWebRoot().resolve(SCRIPT_PATH), script);
            api.getWebApp().registerScript(SCRIPT_PATH + "?v=" + WebFiles.version(script));
        } catch (IOException | RuntimeException ex) {
            Logger.global.logError("bluemap-entities: failed to install the beacon beam script", ex);
        }
    }

    // under LOCK
    private static void load(BlueMapAPI api, String worldId, WorldBeacons world) {
        Optional<BlueMapWorld> apiWorld = api.getWorld(worldId);
        if (apiWorld.isPresent()) {
            for (BlueMapMap map : apiWorld.get().getMaps()) {
                try {
                    Optional<InputStream> asset = map.getAssetStorage().readAsset(ASSET);
                    if (asset.isEmpty()) continue;
                    try (InputStream in = asset.get()) {
                        for (Beacon beacon : fromJson(JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))))
                            world.beacons.put(beacon.key(), beacon);
                    }
                    break;
                } catch (IOException | RuntimeException ex) {
                    Logger.global.logWarning("bluemap-entities: could not read the beacon list of map '" + map.getId() + "' (" + ex + ")");
                }
            }
        }
        world.loaded = true;

        boolean changed = false;
        for (Area area : world.pending) changed |= apply(world, area);
        world.pending.clear();
        if (changed) markDirty(worldId);
    }

    // under LOCK
    private static boolean apply(WorldBeacons world, Area area) {
        Map<Long, Beacon> fresh = new HashMap<>();
        for (Beacon beacon : area.beacons) fresh.put(beacon.key(), beacon);

        boolean changed = world.beacons.values().removeIf(beacon -> area.contains(beacon) && !fresh.containsKey(beacon.key()));
        for (Beacon beacon : fresh.values()) {
            Beacon old = world.beacons.put(beacon.key(), beacon);
            if (old == null || !old.sameAs(beacon)) changed = true;
        }
        return changed;
    }

    // under LOCK
    private static void markDirty(String worldId) {
        if (dirty.add(worldId))
            saver.schedule(() -> save(worldId), SAVE_DELAY_MILLIS, TimeUnit.MILLISECONDS);
    }

    private static void save(String worldId) {
        Optional<BlueMapAPI> api = BlueMapAPI.getInstance();
        if (api.isEmpty()) return; // stays dirty, saved once the API is back

        String json;
        synchronized (LOCK) {
            if (!dirty.remove(worldId)) return;
            WorldBeacons world = worlds.get(worldId);
            if (world == null || !world.loaded) return;
            json = toJson(world.beacons.values());
        }
        write(api.get(), worldId, json);
    }

    private static void write(BlueMapAPI api, String worldId, String json) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        api.getWorld(worldId).ifPresent(world -> {
            for (BlueMapMap map : world.getMaps()) {
                try (OutputStream out = map.getAssetStorage().writeAsset(ASSET)) {
                    out.write(bytes);
                } catch (IOException ex) {
                    Logger.global.logError("bluemap-entities: failed to save the beacon list of map '" + map.getId() + "'", ex);
                }
            }
        });
    }

    // {"beacons": [{"x": 0, "y": 64, "z": 0, "sections": [[argb, height], ...]}, ...]}
    private static String toJson(Collection<Beacon> beacons) {
        JsonArray array = new JsonArray();
        for (Beacon beacon : beacons) {
            JsonObject object = new JsonObject();
            object.addProperty("x", beacon.x);
            object.addProperty("y", beacon.y);
            object.addProperty("z", beacon.z);
            JsonArray sections = new JsonArray();
            for (int[] section : beacon.sections) {
                JsonArray pair = new JsonArray();
                pair.add(section[0]);
                pair.add(section[1]);
                sections.add(pair);
            }
            object.add("sections", sections);
            array.add(object);
        }
        JsonObject root = new JsonObject();
        root.add("beacons", array);
        return root.toString();
    }

    private static List<Beacon> fromJson(JsonElement json) {
        List<Beacon> beacons = new ArrayList<>();
        for (JsonElement element : json.getAsJsonObject().getAsJsonArray("beacons")) {
            JsonObject object = element.getAsJsonObject();
            List<int[]> sections = new ArrayList<>();
            for (JsonElement section : object.getAsJsonArray("sections")) {
                JsonArray pair = section.getAsJsonArray();
                sections.add(new int[]{pair.get(0).getAsInt(), pair.get(1).getAsInt()});
            }
            beacons.add(new Beacon(object.get("x").getAsInt(), object.get("y").getAsInt(), object.get("z").getAsInt(), sections));
        }
        return beacons;
    }

}
