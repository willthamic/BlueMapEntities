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
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.plugin.PlayerIconFactory;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.bluecolored.bluemap.core.logger.Logger;
import de.bluecolored.bluemap.entities.RenderFilter;
import de.bluecolored.bluemap.entities.WebFiles;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Live players as 3D models in the webapp.
 *
 * BlueMap downloads every player's skin when they join, but only keeps the head it cuts out for the marker icon. This
 * wraps BlueMap's icon factory to also save the whole skin next to the head (playerskins/&lt;uuid&gt;.png in each
 * map's assets), and installs the script that draws the models from those skins.
 */
public final class PlayerModels {

    public static final String SKIN_FOLDER = "playerskins/";
    private static final String WEB_FOLDER = "assets/bluemap-entities/";
    private static final String SCRIPT_RESOURCE = "/web/player-models.js";
    // the player models the generator makes from vanilla's layers, for the script to build its meshes from
    private static final String MODEL_RESOURCE = "/assets/minecraft/models/entity/%s/main.json";
    private static final String ELYTRA_RESOURCE = "/web/elytra.png";
    private static final String ARMOR_DATA_RESOURCE = "/bluemap-entities-armor.json";
    // every armor material uses the same boxes, so one material's armor stand models give the shapes for all of them
    private static final String ARMOR_MODEL_RESOURCE = "/assets/bluemap-entities/models/armor_stand/armor/%s/iron/%s.json";
    private static final String[][] ARMOR_LIMBS = {
            {"head", "head"}, {"chest", "body"}, {"chest", "right_arm"}, {"chest", "left_arm"},
            {"legs", "body"}, {"legs", "right_leg"}, {"legs", "left_leg"}, {"feet", "right_leg"}, {"feet", "left_leg"},
    };

    // checked here, PaperPlayerPoses can't even be loaded without bukkit
    private static final boolean BUKKIT = classExists("org.bukkit.Bukkit");

    private PlayerModels() {}

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, PlayerModels.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    public static void init() {
        BlueMapAPI.onEnable(PlayerModels::onEnable);
        BlueMapAPI.onDisable(api -> {
            if (BUKKIT) PaperPlayerPoses.stop();
        });
    }

    private static void onEnable(BlueMapAPI api) {
        if (!RenderFilter.isPlayerModels()) return;
        installScript(api);

        PlayerIconFactory current = api.getPlugin().getPlayerMarkerIconFactory();
        // after a reload BlueMap may still have the wrapper from before
        if (!(current instanceof SkinSaver))
            api.getPlugin().setPlayerMarkerIconFactory(new SkinSaver(current));

        // without it (fabric, neoforge) the models walk but can't glide, swim, sneak or sit
        if (BUKKIT) PaperPlayerPoses.start(api);
    }

    private static void installScript(BlueMapAPI api) {
        try {
            Path folder = api.getWebApp().getWebRoot().resolve(WEB_FOLDER);
            byte[] classic = WebFiles.resource(MODEL_RESOURCE.formatted("player"));
            byte[] slim = WebFiles.resource(MODEL_RESOURCE.formatted("player_slim"));
            byte[] elytra = WebFiles.resource(ELYTRA_RESOURCE);
            byte[] armor = armorJson().getBytes(StandardCharsets.UTF_8);
            byte[] script = WebFiles.resource(SCRIPT_RESOURCE);
            WebFiles.write(folder.resolve("player.json"), classic);
            WebFiles.write(folder.resolve("player_slim.json"), slim);
            WebFiles.write(folder.resolve("elytra.png"), elytra);
            WebFiles.write(folder.resolve("player-armor.json"), armor);
            WebFiles.write(folder.resolve("player-models.js"), script);
            // the script passes its ?v= on to the files it loads
            String version = WebFiles.version(classic, slim, elytra, armor, script);
            api.getWebApp().registerScript(WEB_FOLDER + "player-models.js?v=" + version);
        } catch (IOException | RuntimeException ex) {
            Logger.global.logError("bluemap-entities: failed to install the player model script", ex);
        }
    }

    /**
     * The armor stands' armor data and shapes for the script: pivots, equipment layers per asset, item to asset, and
     * the elements of each slot's limbs (around the armor stand's armor pivots).
     */
    private static String armorJson() throws IOException {
        JsonObject data = readJson(ARMOR_DATA_RESOURCE).getAsJsonObject();
        JsonObject out = new JsonObject();
        out.add("pivots", data.get("armor_pivots"));
        out.add("assets", data.get("assets"));
        out.add("items", data.get("items"));
        JsonObject parts = new JsonObject();
        for (String[] slotLimb : ARMOR_LIMBS) {
            JsonArray elements = readJson(ARMOR_MODEL_RESOURCE.formatted(slotLimb[0], slotLimb[1]))
                    .getAsJsonObject().getAsJsonArray("elements");
            if (!parts.has(slotLimb[0])) parts.add(slotLimb[0], new JsonObject());
            parts.getAsJsonObject(slotLimb[0]).add(slotLimb[1], elements);
        }
        out.add("parts", parts);
        return out.toString();
    }

    private static com.google.gson.JsonElement readJson(String resource) throws IOException {
        try (InputStream in = PlayerModels.class.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("resource not found in addon jar: " + resource);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private record SkinSaver(PlayerIconFactory icons) implements PlayerIconFactory {

        @Override
        public BufferedImage apply(UUID playerUuid, BufferedImage playerSkin) {
            // BlueMap calls this on its own thread pool, so writing here doesn't hold anything up
            BlueMapAPI.getInstance().ifPresent(api -> {
                for (BlueMapMap map : api.getMaps()) {
                    try (OutputStream out = map.getAssetStorage().writeAsset(SKIN_FOLDER + playerUuid + ".png")) {
                        ImageIO.write(playerSkin, "png", out);
                    } catch (IOException | RuntimeException ex) {
                        Logger.global.logWarning("bluemap-entities: could not save the skin of " + playerUuid +
                                " for map '" + map.getId() + "' (" + ex + ")");
                    }
                }
            });
            return icons.apply(playerUuid, playerSkin);
        }

    }

}
