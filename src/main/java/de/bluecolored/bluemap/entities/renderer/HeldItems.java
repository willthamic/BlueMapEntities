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
package de.bluecolored.bluemap.entities.renderer;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.bluecolored.bluemap.core.resources.ResourcePath;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Element;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Face;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Model;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.texture.Texture;
import de.bluecolored.bluemap.core.util.Direction;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.util.math.MatrixM4f;
import de.bluecolored.bluemap.core.util.math.VectorM3f;
import com.flowpowered.math.vector.Vector3f;
import com.flowpowered.math.vector.Vector4f;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Items in a player's hands for the web map's 3D players: the same item data and shapes the armor stands use, baked
 * into quads in vanilla's item space (blocks, 0..1) with the texture each one uses, plus the item's display transform
 * for each hand. The script places them on the arms like vanilla's ItemInHandLayer.
 */
public final class HeldItems {

    private static List<float[]> transforms;
    private static Map<String, JsonObject> items;

    private HeldItems() {}

    /** reads the item data now, so the first held item doesn't do it on the server's main thread */
    public static void preload() {
        loadData();
    }

    private static synchronized void loadData() {
        if (items != null) return;
        JsonObject held = Quads.readJson("/bluemap-entities-held.json");
        transforms = new java.util.ArrayList<>();
        for (JsonElement t : held.getAsJsonArray("transforms")) {
            JsonArray a = t.getAsJsonArray();
            float[] values = new float[9];
            for (int i = 0; i < 9; i++) values[i] = a.get(i).getAsFloat();
            transforms.add(values);
        }
        Map<String, JsonObject> hand = new java.util.HashMap<>();
        for (Map.Entry<String, JsonElement> e : held.getAsJsonObject("items").entrySet()) {
            JsonObject o = e.getValue().getAsJsonObject();
            if (!o.has("hand")) continue;
            String kind = o.getAsJsonObject("hand").get("kind").getAsString();
            if (kind.equals("flat") || kind.equals("model")) hand.put(e.getKey(), o.getAsJsonObject("hand"));
        }
        items = hand;
    }

    /** whether the item can be drawn in a hand (flat sprites and model items; not shields, banners and the like) */
    public static boolean drawable(String itemId) {
        loadData();
        return items.containsKey(itemId);
    }

    /**
     * {right: transform, left: transform, layers: [{texture, color?, quads: [[12 positions, 8 uvs], ...]}]}, or null.
     * Model items need the models of the resource pack the maps were rendered with; without them (null) they're left out.
     */
    public static @Nullable JsonObject bake(String itemId, @Nullable Function<Key, Model> models) {
        loadData();
        JsonObject hand = items.get(itemId);
        if (hand == null) return null;
        ItemFrameRenderer.ItemInfo info = ItemFrameRenderer.parseItemInfo(hand);

        JsonArray layers = info.kind().equals("flat") ? flat(info) : model(info, models);
        if (layers == null || layers.isEmpty()) return null;
        JsonObject result = new JsonObject();
        result.add("right", array(transforms.get(hand.get("right").getAsInt())));
        result.add("left", array(transforms.get(hand.get("left").getAsInt())));
        result.add("layers", layers);
        return result;
    }

    // like ExtrudedSprite.layered: top layer last, each a bit deeper, side faces a higher layer has left out
    private static JsonArray flat(ItemFrameRenderer.ItemInfo info) {
        String[] sprites = info.layers() != null ? info.layers() : new String[]{info.value()};
        Set<String> covered = new HashSet<>();
        JsonArray layers = new JsonArray();
        for (int k = sprites.length - 1; k >= 0; k--) {
            JsonObject layer = new JsonObject();
            layer.addProperty("texture", sprites[k]);
            if (info.tints() != null && k < info.tints().length && info.tints()[k] != null)
                layer.addProperty("color", info.tints()[k]);
            JsonArray quads = new JsonArray();
            List<ExtrudedSprite.Quad> sprite = ExtrudedSprite.quads(ExtrudedSprite.edges(sprites[k]), k * ExtrudedSprite.LAYER_OFFSET);
            for (int q = 0; q < sprite.size(); q++) {
                ExtrudedSprite.Quad quad = sprite.get(q);
                if (q >= 2 && !covered.add(ExtrudedSprite.sideKey(quad))) continue;
                float[] values = new float[20];
                for (int i = 0; i < 4; i++) {
                    System.arraycopy(quad.positions()[i], 0, values, i * 3, 3);
                    System.arraycopy(quad.uvs()[i], 0, values, 12 + i * 2, 2);
                }
                quads.add(array(values));
            }
            layer.add("quads", quads);
            layers.add(layer);
        }
        return layers;
    }

    // BlueMap's ResourceModelRenderer for an item model's elements, untinted like the armor stands' items
    private static @Nullable JsonArray model(ItemFrameRenderer.ItemInfo info, @Nullable Function<Key, Model> models) {
        if (models == null) return null;
        Model model = new ResourcePath<Model>(info.value()).getResource(models);
        if (model == null || model.getElements() == null) return null;

        Map<String, JsonArray> byTexture = new LinkedHashMap<>();
        for (Element element : model.getElements()) {
            if (element == null) continue;
            Vector3f from = element.getFrom(), to = element.getTo();
            float[][] c = new float[8][];
            for (int i = 0; i < 8; i++) {
                c[i] = new float[]{
                        (i & 2) == 0 ? from.getX() : to.getX(),
                        (i & 4) == 0 ? from.getY() : to.getY(),
                        (i & 1) == 0 ? from.getZ() : to.getZ()};
            }
            MatrixM4f rotation = element.getRotation().getMatrix();
            face(model, element, Direction.DOWN, rotation, byTexture, c[0], c[2], c[3], c[1]);
            face(model, element, Direction.UP, rotation, byTexture, c[5], c[7], c[6], c[4]);
            face(model, element, Direction.NORTH, rotation, byTexture, c[2], c[0], c[4], c[6]);
            face(model, element, Direction.SOUTH, rotation, byTexture, c[1], c[3], c[7], c[5]);
            face(model, element, Direction.WEST, rotation, byTexture, c[0], c[1], c[5], c[4]);
            face(model, element, Direction.EAST, rotation, byTexture, c[3], c[2], c[6], c[7]);
        }

        JsonArray layers = new JsonArray();
        byTexture.forEach((texture, quads) -> {
            JsonObject layer = new JsonObject();
            layer.addProperty("texture", texture);
            layer.add("quads", quads);
            layers.add(layer);
        });
        return layers;
    }

    private static void face(Model model, Element element, Direction direction, MatrixM4f rotation,
                             Map<String, JsonArray> byTexture, float[]... corners) {
        Face face = element.getFaces().get(direction);
        if (face == null) return;
        ResourcePath<Texture> texture = face.getTexture().getTexturePath(model.getTextures()::get);
        if (texture == null) return;

        float[] values = new float[20];
        VectorM3f corner = new VectorM3f(0, 0, 0);
        for (int i = 0; i < 4; i++) {
            corner.set(corners[i][0], corners[i][1], corners[i][2]).transform(rotation);
            values[i * 3] = corner.x / 16f;
            values[i * 3 + 1] = corner.y / 16f;
            values[i * 3 + 2] = corner.z / 16f;
        }
        Vector4f uv = face.getUv();
        float[][] raw = {
                {uv.getX() / 16f, uv.getW() / 16f}, {uv.getZ() / 16f, uv.getW() / 16f},
                {uv.getZ() / 16f, uv.getY() / 16f}, {uv.getX() / 16f, uv.getY() / 16f}};
        int steps = Math.floorMod(Math.floorDiv(face.getRotation(), 90), 4);
        for (int i = 0; i < 4; i++) {
            values[12 + i * 2] = raw[(steps + i) % 4][0];
            values[12 + i * 2 + 1] = raw[(steps + i) % 4][1];
        }
        byTexture.computeIfAbsent(texture.getFormatted(), key -> new JsonArray()).add(array(values));
    }

    private static JsonArray array(float[] values) {
        JsonArray array = new JsonArray();
        for (float value : values) array.add(Math.round(value * 10000) / 10000.0);
        return array;
    }

}
