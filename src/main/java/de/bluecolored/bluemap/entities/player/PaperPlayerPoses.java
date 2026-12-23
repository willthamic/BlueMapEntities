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
package de.bluecolored.bluemap.entities.player;

import com.google.gson.JsonObject;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.core.logger.Logger;
import de.bluecolored.bluemap.core.map.BmMap;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Model;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.entities.renderer.HeldItems;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.MainHand;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What BlueMap's live player data leaves out but the models need: gliding, swimming or crawling, sneaking, riptide,
 * riding, whether an elytra is worn, the armor (item ids, leather dye) and the items in each hand. Paper only. Read on
 * the main thread twice a second and written to a small json file in the webroot when it changes. Each held item's
 * shape is baked once per server start into its own file next to it (held/<namespace>/<item>.json).
 */
final class PaperPlayerPoses {

    private static final String FILE = "assets/bluemap-entities/player-poses.json";
    private static final String HELD_FOLDER = "assets/bluemap-entities/held/";
    private static final long PERIOD_TICKS = 10;

    private static BukkitTask task;
    private static String lastJson;
    // items whose shape file was written (or couldn't be), main thread
    private static final Set<String> baked = new HashSet<>();
    private static final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "bluemap-entities-player-poses");
        thread.setDaemon(true);
        return thread;
    });

    private PaperPlayerPoses() {}

    static synchronized void start(BlueMapAPI api) {
        stop();
        Plugin bluemap = Bukkit.getPluginManager().getPlugin("BlueMap");
        if (bluemap == null) return;
        Path webRoot = api.getWebApp().getWebRoot();
        Function<Key, Model> models = models(api);
        HeldItems.preload();
        lastJson = null;
        baked.clear();
        task = Bukkit.getScheduler().runTaskTimer(bluemap, () -> collect(api, webRoot, models), PERIOD_TICKS, PERIOD_TICKS);
    }

    static synchronized void stop() {
        if (task != null) task.cancel();
        task = null;
    }

    // main thread
    private static void collect(BlueMapAPI api, Path webRoot, Function<Key, Model> models) {
        StringBuilder json = new StringBuilder("{");
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (hidden(api, player)) continue;

            String pose = switch (player.getPose()) {
                case FALL_FLYING -> "glide";
                case SWIMMING -> player.isInWater() ? "swim" : "crawl";
                case SNEAKING -> "sneak";
                case SPIN_ATTACK -> "riptide";
                default -> player.isRiptiding() ? "riptide" : null;
            };
            boolean riding = player.isInsideVehicle();
            PlayerInventory inventory = player.getInventory();
            ItemStack chest = inventory.getChestplate();
            boolean elytra = chest != null && chest.getType() == Material.ELYTRA;
            StringBuilder armor = new StringBuilder();
            armor(armor, "head", inventory.getHelmet());
            if (!elytra) armor(armor, "chest", chest);
            armor(armor, "legs", inventory.getLeggings());
            armor(armor, "feet", inventory.getBoots());
            String main = held(webRoot, models, inventory.getItemInMainHand());
            String off = held(webRoot, models, inventory.getItemInOffHand());
            boolean leftHanded = player.getMainHand() == MainHand.LEFT;
            String right = leftHanded ? off : main, left = leftHanded ? main : off;
            if (pose == null && !riding && !elytra && armor.isEmpty() && right == null && left == null) continue;

            if (json.length() > 1) json.append(',');
            json.append('"').append(player.getUniqueId()).append("\":{");
            boolean first = true;
            if (pose != null) {
                json.append("\"pose\":\"").append(pose).append('"');
                first = false;
            }
            if (riding) {
                json.append(first ? "" : ",").append("\"riding\":true");
                first = false;
            }
            if (elytra) {
                json.append(first ? "" : ",").append("\"elytra\":true");
                first = false;
            }
            if (!armor.isEmpty()) {
                json.append(first ? "" : ",").append("\"armor\":{").append(armor).append('}');
                first = false;
            }
            if (right != null) {
                json.append(first ? "" : ",").append("\"right\":\"").append(right).append('"');
                first = false;
            }
            if (left != null) json.append(first ? "" : ",").append("\"left\":\"").append(left).append('"');
            json.append('}');
        }
        String result = json.append('}').toString();
        if (result.equals(lastJson)) return;
        lastJson = result;
        writer.execute(() -> write(webRoot.resolve(FILE), result));
    }

    // "slot":"minecraft:iron_helmet" or, dyed, "slot":["minecraft:leather_helmet",rgb]
    private static void armor(StringBuilder json, String slot, ItemStack item) {
        if (item == null || item.getType().isAir()) return;
        if (!json.isEmpty()) json.append(',');
        json.append('"').append(slot).append("\":");
        String id = '"' + item.getType().getKey().toString() + '"';
        // getItemMeta copies the item's data, so only for items that can be dyed
        if (item.getType().name().startsWith("LEATHER_") && item.getItemMeta() instanceof LeatherArmorMeta leather
                && leather.isDyed())
            json.append('[').append(id).append(',').append(leather.getColor().asRGB()).append(']');
        else
            json.append(id);
    }

    /**
     * The item's id if the script can draw it. Its shape file is queued before the poses that first name it, on the
     * same writer thread, so the script never asks for a file that isn't there yet.
     */
    private static String held(Path webRoot, Function<Key, Model> models, ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        String id = item.getType().getKey().toString();
        if (!HeldItems.drawable(id)) return null;
        if (baked.add(id)) {
            Path file = webRoot.resolve(HELD_FOLDER + id.replace(':', '/') + ".json");
            writer.execute(() -> {
                JsonObject shape = HeldItems.bake(id, models);
                write(file, shape == null ? "null" : shape.toString());
            });
        }
        return id;
    }

    // model items need the resource pack the maps were rendered with, only reachable through BlueMap's core
    private static Function<Key, Model> models(BlueMapAPI api) {
        for (BlueMapMap map : api.getMaps()) {
            try {
                Object bmMap = map.getClass().getMethod("map").invoke(map);
                if (bmMap instanceof BmMap core) return core.getResourcePack().getModels()::get;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                Logger.global.logDebug("bluemap-entities: no resource pack for held items (" + ex + ")");
                return null;
            }
        }
        return null;
    }

    // like BlueMap's own live-player filter, so nothing goes out about players the map doesn't show
    private static boolean hidden(BlueMapAPI api, Player player) {
        if (!api.getWebApp().getPlayerVisibility(player.getUniqueId())) return true;
        if (player.getGameMode() == GameMode.SPECTATOR) return true;
        if (player.isInvisible() || player.hasPotionEffect(PotionEffectType.INVISIBILITY)) return true;
        for (MetadataValue value : player.getMetadata("vanished"))
            if (value.asBoolean()) return true;
        return false;
    }

    private static void write(Path file, String json) {
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            Logger.global.logWarning("bluemap-entities: could not write " + file.getFileName() + " (" + ex + ")");
        }
    }

}
