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

import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.core.logger.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What BlueMap's live player data leaves out but the models need to be posed: gliding, swimming or crawling, sneaking,
 * riptide, riding, and whether an elytra is worn. Paper only. Read on the main thread twice a second and written to
 * a small json file in the webroot when it changes.
 */
final class PaperPlayerPoses {

    private static final String FILE = "assets/bluemap-entities/player-poses.json";
    private static final long PERIOD_TICKS = 10;

    private static BukkitTask task;
    private static String lastJson;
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
        Path file = api.getWebApp().getWebRoot().resolve(FILE);
        lastJson = null;
        task = Bukkit.getScheduler().runTaskTimer(bluemap, () -> collect(api, file), PERIOD_TICKS, PERIOD_TICKS);
    }

    static synchronized void stop() {
        if (task != null) task.cancel();
        task = null;
    }

    // main thread
    private static void collect(BlueMapAPI api, Path file) {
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
            ItemStack chest = player.getInventory().getChestplate();
            boolean elytra = chest != null && chest.getType() == Material.ELYTRA;
            if (pose == null && !riding && !elytra) continue;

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
            if (elytra) json.append(first ? "" : ",").append("\"elytra\":true");
            json.append('}');
        }
        String result = json.append('}').toString();
        if (result.equals(lastJson)) return;
        lastJson = result;
        writer.execute(() -> write(file, result));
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
            Logger.global.logWarning("bluemap-entities: could not write the player poses (" + ex + ")");
        }
    }

}
