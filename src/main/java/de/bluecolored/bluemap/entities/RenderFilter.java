/*
 * This file is part of BlueMap, licensed under the MIT License (MIT).
 *
 * Copyright (c) Blue (Lukas Rieger) <https://bluecolored.de>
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
package de.bluecolored.bluemap.entities;

import de.bluecolored.bluemap.core.logger.Logger;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.Entity;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

public final class RenderFilter {

    public enum Category { STATIC, PASSIVE, HOSTILE }

    private static final String CONFIG_FILE = "bluemap-entities.conf";
    private static final long LOG_INTERVAL_NANOS = 60L * 1000 * 1000 * 1000;

    private static boolean staticEntities = true;
    private static boolean passiveMobs = true;
    private static boolean hostileMobs = false;
    private static boolean namedMobs = true;
    private static boolean signText = true;
    private static boolean signTextFullBrightness = false;
    private static boolean shelfItems = true;
    private static boolean bannerPatterns = true;
    private static boolean beaconBeams = true;
    private static boolean itemDepthArmorStands = true;
    private static boolean itemDepthFramesAndShelves = false;
    private static boolean playerModels = true;

    private static final Map<Key, Category> CATEGORIES = new HashMap<>();

    private static final LongAdder RENDER_NANOS = new LongAdder();
    private static final LongAdder RENDER_COUNT = new LongAdder();
    private static final AtomicLong LAST_LOG = new AtomicLong(System.nanoTime());

    private RenderFilter() {}

    public static void register(Key entityType, Category category) {
        CATEGORIES.put(entityType, category);
    }

    public static boolean isStatic(Key entityType) {
        return CATEGORIES.get(entityType) == Category.STATIC;
    }

    public static boolean isSignText() {
        return signText;
    }

    public static boolean isSignTextFullBrightness() {
        return signTextFullBrightness;
    }

    public static boolean isShelfItems() {
        return shelfItems;
    }

    public static boolean isBeaconBeams() {
        return beaconBeams;
    }

    /** draw flat items held by armor stands with vanilla's one pixel of depth */
    public static boolean isItemDepthArmorStands() {
        return itemDepthArmorStands;
    }

    /** the same for items in item frames and on shelves, off by default: there the depth barely shows and adds the most faces */
    public static boolean isItemDepthFramesAndShelves() {
        return itemDepthFramesAndShelves;
    }

    /** draw live players as 3D models with their skins in the webapp, instead of only the head icon */
    public static boolean isPlayerModels() {
        return playerModels;
    }

    public static boolean isBannerPatterns() {
        return bannerPatterns;
    }

    public static boolean shouldRender(Entity entity) {
        if (namedMobs && entity.getCustomName() != null) return true;
        return switch (CATEGORIES.getOrDefault(entity.getId(), Category.PASSIVE)) {
            case STATIC -> staticEntities;
            case PASSIVE -> passiveMobs;
            case HOSTILE -> hostileMobs;
        };
    }

    /**
     * Records time spent building entity-models in this addon and periodically
     * logs a summary. Note that this only covers the model-building itself,
     * loading the entity-data from the world-files happens in bluemap-core and
     * is not included.
     */
    public static void recordRenderTime(long nanos) {
        RENDER_NANOS.add(nanos);
        RENDER_COUNT.increment();

        long now = System.nanoTime();
        long last = LAST_LOG.get();
        if (now - last > LOG_INTERVAL_NANOS && LAST_LOG.compareAndSet(last, now)) {
            Logger.global.logInfo("bluemap-entities: rendered %d entities so far, %.1f ms total addon render-time"
                    .formatted(RENDER_COUNT.sum(), RENDER_NANOS.sum() / 1e6));
        }
    }

    public static void loadConfig() {
        Path configFile = findConfigFile();
        if (configFile == null) return;

        if (!Files.exists(configFile)) {
            writeDefaultConfig(configFile);
            return;
        }

        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(configFile)) {
            props.load(in);
        } catch (IOException ex) {
            Logger.global.logWarning("bluemap-entities: failed to read " + configFile + ", using defaults (" + ex + ")");
            return;
        }

        staticEntities = parse(props, "static-entities", staticEntities);
        passiveMobs = parse(props, "passive-mobs", passiveMobs);
        hostileMobs = parse(props, "hostile-mobs", hostileMobs);
        namedMobs = parse(props, "named-mobs", namedMobs);
        signText = parse(props, "sign-text", signText);
        signTextFullBrightness = parse(props, "sign-text-full-brightness", signTextFullBrightness);
        shelfItems = parse(props, "shelf-items", shelfItems);
        bannerPatterns = parse(props, "banner-patterns", bannerPatterns);
        beaconBeams = parse(props, "beacon-beams", beaconBeams);
        itemDepthArmorStands = parse(props, "item-depth-armor-stands", itemDepthArmorStands);
        itemDepthFramesAndShelves = parse(props, "item-depth-frames-and-shelves", itemDepthFramesAndShelves);
        playerModels = parse(props, "player-models", playerModels);
        Logger.global.logInfo("bluemap-entities: config loaded (static-entities=%s, passive-mobs=%s, hostile-mobs=%s, named-mobs=%s)"
                .formatted(staticEntities, passiveMobs, hostileMobs, namedMobs));
    }

    private static boolean parse(Properties props, String key, boolean def) {
        String value = props.getProperty(key);
        return value == null ? def : Boolean.parseBoolean(value.trim());
    }

    private static Path findConfigFile() {
        try {
            Path jar = Path.of(RenderFilter.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return jar.getParent().resolve(CONFIG_FILE);
        } catch (URISyntaxException | NullPointerException | UnsupportedOperationException ex) {
            Logger.global.logWarning("bluemap-entities: could not locate addon-jar, using default config (" + ex + ")");
            return null;
        }
    }

    private static void writeDefaultConfig(Path configFile) {
        try (OutputStream out = Files.newOutputStream(configFile)) {
            out.write("""
                    # bluemap-entities configuration
                    # Which entity-categories should be rendered on the map?

                    # paintings and other non-mob entities
                    static-entities=true

                    # animals, villagers, golems, fish, ...
                    passive-mobs=true

                    # monsters
                    hostile-mobs=false

                    # always render mobs that have a custom name, even if their category is disabled
                    named-mobs=true

                    # render the text on signs
                    sign-text=true

                    # render sign-text at the full dye-color instead of the darkened
                    # color the game uses for non-glowing text (better readability on the map)
                    sign-text-full-brightness=false

                    # render the patterns on banners
                    banner-patterns=true

                    # render the items displayed on shelves
                    shelf-items=true

                    # render the beams of active beacons
                    beacon-beams=true

                    # give flat items (swords, sticks, ...) held by armor stands their one pixel of depth, like in game
                    item-depth-armor-stands=true

                    # the same for items in item frames and on shelves; seen from the front the depth barely shows,
                    # and walls full of frames get a lot of extra faces
                    item-depth-frames-and-shelves=false

                    # draw online players as 3D models with their skins in the web map (up close; the head icon stays
                    # when zoomed out). Skins are saved when a player joins, so players need to rejoin once.
                    player-models=true
                    """.getBytes());
        } catch (IOException ex) {
            Logger.global.logWarning("bluemap-entities: failed to write default config to " + configFile + " (" + ex + ")");
        }
    }

}
