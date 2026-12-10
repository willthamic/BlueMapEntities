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
package de.bluecolored.bluemap.entities.renderer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.bluecolored.bluemap.core.map.TextureGallery;
import de.bluecolored.bluemap.core.map.hires.RenderSettings;
import de.bluecolored.bluemap.core.map.hires.TileModelView;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.ResourcePack;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Model;
import de.bluecolored.bluemap.core.resources.ResourcePath;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.block.BlockNeighborhood;
import de.bluecolored.bluemap.core.world.Entity;
import de.bluecolored.bluemap.core.world.LightData;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.entitystate.Part;
import de.bluecolored.bluemap.entities.RenderFilter;
import de.bluecolored.bluemap.entities.entity.ItemFrame;

import java.util.HashMap;
import java.util.Map;

public class ItemFrameRenderer extends CustomResourceModelRenderer {

    // vanilla ItemFrameRenderer: item plane sits 0.03125 in front of the backboard
    // (frame model is authored flush against z=16; board front face at z=15)
    private static final float ITEM_PLANE = 15f / 16f - 0.03125f;
    private static final float ITEM_SCALE = 0.5f;
    static final float BANNER_HEIGHT = 1.8333334f; // natural banner model height in blocks

    record ItemInfo(String kind, String value, String[] layers, Integer[] tints) {}

    private static Map<String, ItemInfo> items;

    static ItemInfo itemInfo(String id) {
        loadData();
        return items.get(id);
    }

    private final TextureGallery textureGallery;
    private final Map<String, Integer> spriteTextureIds = new HashMap<>();

    public ItemFrameRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        super(resourcePack, textureGallery, renderSettings);
        this.textureGallery = textureGallery;
        loadData();
    }

    @Override
    public void render(Entity entity, BlockNeighborhood block, Part part, TileModelView tileModel) {
        if (!(entity instanceof ItemFrame frame)) return;

        int start = tileModel.getStart();

        if (!frame.isInvisible()) {
            boolean glow = Key.minecraft("glow_item_frame").equals(entity.getId());
            ResourcePath<Model> frameModel = new ResourcePath<>(Key.MINECRAFT_NAMESPACE,
                    glow ? "block/glow_item_frame" : "block/item_frame");
            Model resource = frameModel.getResource(getModelProvider());
            if (resource != null)
                super.render(entity, block, resource, TintColorProvider.NO_TINT, tileModel.initialize());
        }

        renderItem(frame, block, tileModel);

        // the content is authored in a block on a south wall, facing north. frame entities sit 0.46875 from the
        // block center toward their support, so move the board onto the entity position. BlueMap then turns it by
        // 180 - yaw, which matches vanilla for wall frames.
        tileModel.initialize(start);
        tileModel.translate(-0.5f, -0.5f, -0.5f - 0.46875f);

        // floor and ceiling frames: vanilla applies the pitch after the yaw, BlueMap applies no pitch at all.
        // yaw is 0 for these, so rotating by -pitch before BlueMap's 180 degree turn lands in the same place.
        float pitch = entity.getRotation().getY();
        if (pitch != 0)
            tileModel.rotateYXZ(-pitch, 0f, 0f);

        if (part.isTransformed())
            tileModel.transform(part.getTransformMatrix());
    }

    private void renderItem(ItemFrame frame, BlockNeighborhood block, TileModelView tileModel) {
        if (frame.getItem() == null || frame.getItem().getId() == null) return;
        ItemInfo info = items.get(frame.getItem().getId().getFormatted());
        if (info == null) return;

        boolean glow = Key.minecraft("glow_item_frame").equals(frame.getId());
        // vanilla turns maps in 90 degree steps, everything else in 45 degree steps
        int rotation = "minecraft:filled_map".equals(frame.getItem().getId().getFormatted())
                ? frame.getItemRotation() % 4 * 2
                : frame.getItemRotation();
        LightData light = block.getLightData();
        int blockLight = glow ? 15 : light.getBlockLight();
        int sunLight = light.getSkyLight();

        switch (info.kind) {
            case "flat" -> {
                if (RenderFilter.isItemDepthFramesAndShelves())
                    ExtrudedSprite.placed(tileModel, info, frame.getItem().getComponents(),
                            textureGallery, spriteTextureIds, 0.5f, 0.5f, ITEM_PLANE, ITEM_SCALE / 2f,
                            rotation, blockLight, sunLight);
                else
                    layeredSprite(tileModel, info, frame.getItem().getComponents(),
                            textureGallery, spriteTextureIds, 0.5f, 0.5f, ITEM_PLANE, ITEM_SCALE / 2f,
                            rotation, blockLight, sunLight);
            }
            case "model" -> {
                ResourcePath<Model> path = new ResourcePath<>(info.value);
                Model resource = path.getResource(getModelProvider());
                if (resource == null) return;
                TileModelView item = tileModel.initialize();
                super.render(frame, block, resource, TintColorProvider.NO_TINT, item);
                float scale = info.value.startsWith("minecraft:block/") || info.value.contains(":block/")
                        ? ITEM_SCALE * 0.5f : ITEM_SCALE;
                item.translate(-0.5f, -0.5f, -0.5f)
                        .scale(scale, scale, scale)
                        .rotateYXZ(0f, 0f, 45f * rotation)
                        .translate(0.5f, 0.5f, ITEM_PLANE);
            }
            case "special" -> {
                if (!"banner".equals(info.value)) return;
                TileModelView item = tileModel.initialize();
                BannerPatternRenderer.renderItemBanner(this, textureGallery, block, item,
                        frame.getItem().getId().getFormatted(),
                        frame.getItem().getComponents() == null ? null
                                : frame.getItem().getComponents().get("minecraft:banner_patterns"),
                        blockLight, sunLight);
                float bs = ITEM_SCALE * 0.5f; // vanilla: display.fixed scale 0.5
                item.translate(-0.5f, -BANNER_HEIGHT / 2f, -0.5f)
                        .scale(bs, bs, bs)
                        .rotateYXZ(0f, 0f, 45f * rotation)
                        .translate(0.5f, 0.5f, ITEM_PLANE);
            }
            default -> { /* skip: builtin/entity item models without geometry */ }
        }
    }

    static void spriteQuads(TileModelView tileModel, float cx, float cy, float cz, float half,
                            int rotation, int textureId, int argb, int blockLight, int sunLight) {
        // corners in-plane around the center, turned clockwise in 45 degree steps as seen from the front (-z)
        double a = Math.toRadians(45.0 * rotation);
        float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
        float[][] base = {{half, -half}, {-half, -half}, {-half, half}, {half, half}};
        float[][] front = new float[4][];
        float[][] back = new float[4][];
        for (int i = 0; i < 4; i++) {
            float x = cx + base[i][0] * cos - base[i][1] * sin;
            float y = cy + base[i][0] * sin + base[i][1] * cos;
            front[i] = new float[]{x, y, cz};
            back[i] = new float[]{x, y, cz + 0.001f};
        }

        // front faces -z, corner and uv order per ResourceModelRenderer's NORTH face (starts at max-x)
        Quads.add(tileModel, front, new float[][]{{0, 1}, {1, 1}, {1, 0}, {0, 0}}, textureId, argb, blockLight, sunLight);
        Quads.add(tileModel, new float[][]{back[1], back[0], back[3], back[2]}, new float[][]{{1, 1}, {0, 1}, {0, 0}, {1, 0}}, textureId, argb, blockLight, sunLight);
    }

    static void layeredSprite(TileModelView view, ItemInfo info, java.util.Map<?, ?> components,
                              TextureGallery gallery, Map<String, Integer> texCache,
                              float cx, float cy, float cz, float half, int rotation,
                              int blockLight, int sunLight) {
        String[] layers = info.layers != null ? info.layers : new String[]{info.value};
        for (int k = 0; k < layers.length; k++) {
            int tex = texCache.computeIfAbsent(layers[k],
                    key -> gallery.get(new Key(key.substring(0, key.indexOf(':')), key.substring(key.indexOf(':') + 1))));
            int argb = 0xFFFFFFFF;
            if (info.tints != null && k < info.tints.length && info.tints[k] != null) {
                argb = info.tints[k];
                Integer custom = customColor(components);
                if (custom != null) argb = custom;
            }
            spriteQuads(view, cx, cy, cz - k * 0.002f, half, rotation, tex, argb, blockLight, sunLight);
        }
    }

    static Integer customColor(java.util.Map<?, ?> components) {
        if (components == null) return null;
        Object dc = components.get("minecraft:dyed_color");
        if (dc instanceof Number n) return 0xFF000000 | n.intValue();
        if (dc instanceof java.util.Map<?, ?> m && m.get("rgb") instanceof Number n) return 0xFF000000 | n.intValue();
        Object pc = components.get("minecraft:potion_contents");
        if (pc instanceof String id) {
            Integer c = potionColors.get(normalizeId(id));
            return c != null ? c : basePotionColor;
        }
        if (pc instanceof java.util.Map<?, ?> m) {
            if (m.get("custom_color") instanceof Number n) return 0xFF000000 | n.intValue();
            // weighted blend of custom effects, then base potion, per vanilla getColorOptional
            long r = 0, g = 0, b = 0, w = 0;
            if (m.get("potion") instanceof String pid) {
                Integer c = potionColors.get(normalizeId(pid));
                if (c != null) { r += (c >> 16 & 0xFF); g += (c >> 8 & 0xFF); b += (c & 0xFF); w += 1; }
            }
            if (m.get("custom_effects") instanceof java.util.List<?> effects) {
                for (Object eff : effects) {
                    if (!(eff instanceof java.util.Map<?, ?> em)) continue;
                    Object eid = em.get("id");
                    if (!(eid instanceof String es)) continue;
                    Integer c = effectColors.get(normalizeId(es));
                    if (c == null) continue;
                    int amp = em.get("amplifier") instanceof Number an ? an.intValue() : 0;
                    int weight = amp + 1;
                    r += (long) (c >> 16 & 0xFF) * weight;
                    g += (long) (c >> 8 & 0xFF) * weight;
                    b += (long) (c & 0xFF) * weight;
                    w += weight;
                }
            }
            if (w > 0) return 0xFF000000 | ((int) (r / w) << 16) | ((int) (g / w) << 8) | (int) (b / w);
            return basePotionColor;
        }
        return null;
    }

    private static String normalizeId(String id) {
        return id.indexOf(':') >= 0 ? id : "minecraft:" + id;
    }

    private static Map<String, Integer> potionColors;
    private static Map<String, Integer> effectColors;
    private static int basePotionColor = 0xFF385DC6;

    static synchronized void loadData() {
        if (items != null) return;
        JsonObject pot = Quads.readJson("/bluemap-entities-potions.json");
        potionColors = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : pot.getAsJsonObject("potion_colors").entrySet())
            potionColors.put(e.getKey(), 0xFF000000 | e.getValue().getAsInt());
        effectColors = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : pot.getAsJsonObject("effect_colors").entrySet())
            effectColors.put(e.getKey(), 0xFF000000 | e.getValue().getAsInt());
        basePotionColor = 0xFF000000 | pot.get("base_potion_color").getAsInt();

        JsonObject data = Quads.readJson("/bluemap-entities-items.json");
        items = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : data.entrySet())
            items.put(e.getKey(), parseItemInfo(e.getValue().getAsJsonObject()));
    }

    /** one entry of the item data files written by tools/itemdata_gen.py */
    static ItemInfo parseItemInfo(JsonObject o) {
        String[] layers = null;
        Integer[] tints = null;
        if (o.has("layers")) {
            var arr = o.getAsJsonArray("layers");
            layers = new String[arr.size()];
            for (int i = 0; i < layers.length; i++) layers[i] = arr.get(i).getAsString();
        }
        if (o.has("tints")) {
            var arr = o.getAsJsonArray("tints");
            tints = new Integer[arr.size()];
            for (int i = 0; i < tints.length; i++)
                tints[i] = arr.get(i).isJsonNull() ? null : arr.get(i).getAsInt();
        }
        return new ItemInfo(o.get("kind").getAsString(), o.has("value") ? o.get("value").getAsString() : null, layers, tints);
    }
}
