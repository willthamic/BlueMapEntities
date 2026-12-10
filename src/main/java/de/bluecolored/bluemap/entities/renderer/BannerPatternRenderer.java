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
import de.bluecolored.bluemap.core.map.TextureGallery;
import de.bluecolored.bluemap.core.map.hires.RenderSettings;
import de.bluecolored.bluemap.core.map.hires.TileModelView;
import de.bluecolored.bluemap.core.map.hires.block.BlockRenderer;
import de.bluecolored.bluemap.core.map.hires.block.ResourceModelRenderer;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.ResourcePack;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.blockstate.Variant;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.util.math.Color;
import de.bluecolored.bluemap.core.world.LightData;
import de.bluecolored.bluemap.core.world.block.BlockNeighborhood;
import de.bluecolored.bluemap.core.world.mca.blockentity.BannerBlockEntity;
import de.bluecolored.bluemap.entities.RenderFilter;

import java.util.HashMap;
import java.util.List;
import de.bluecolored.bluemap.core.resources.ResourcePath;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Model;
import java.util.Map;

public class BannerPatternRenderer implements BlockRenderer {

    private static final float LAYER_OFFSET = 0.0005f;
    private static final String[] LEGACY_DYE_ORDER = {
            "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"
    };

    private record PatternFace(float[] p, float[] uv, float[] n) {}

    private static PatternFace[] standingFaces;
    private static PatternFace[] wallFaces;
    private static Map<String, String> patternTextures;
    private static Map<String, Integer> dyeColors;

    private final ResourceModelRenderer modelRenderer;
    private final TextureGallery textureGallery;
    private final Map<String, Integer> patternTextureIds = new HashMap<>();

    public BannerPatternRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        this.modelRenderer = new ResourceModelRenderer(resourcePack, textureGallery, renderSettings);
        this.textureGallery = textureGallery;
        loadData();
    }

    @Override
    public void render(BlockNeighborhood block, Variant variant, TileModelView tileModel, Color blockColor) {
        modelRenderer.render(block, variant, tileModel, blockColor);

        if (!RenderFilter.isBannerPatterns()) return;
        if (!(block.getBlockEntity() instanceof BannerBlockEntity banner)) return;

        List<BannerBlockEntity.Pattern> patterns = banner.getPatterns();
        if (patterns == null || patterns.isEmpty()) return;

        // pattern layers are built for the unrotated model, the variant's rotation then turns them with the banner
        PatternFace[] faces = block.getBlockState().getProperties().containsKey("rotation") ? standingFaces : wallFaces;

        LightData lightData = block.getLightData();
        int sunLight = lightData.getSkyLight();
        int blockLight = lightData.getBlockLight();

        int start = tileModel.initialize().getStart();
        for (int layer = 0; layer < patterns.size(); layer++) {
            BannerBlockEntity.Pattern pattern = patterns.get(layer);
            String texture = patternTexture(pattern.getPattern());
            Integer color = dyeColor(pattern.getColor());
            if (texture == null || color == null) continue;
            int textureId = patternTextureIds.computeIfAbsent(texture,
                    t -> textureGallery.get(Key.parse(t)));
            float offset = LAYER_OFFSET * (layer + 1);
            for (PatternFace face : faces)
                patternQuad(tileModel, face, offset, textureId, color, blockLight, sunLight);
        }

        tileModel.initialize(start);
        if (variant.isTransformed())
            tileModel.transform(variant.getTransformMatrix());
    }


    /** Renders a banner item (frame/shelf display): the standing banner model with its
     * pattern layers, normalized to ~unit height around the block center. */
    static void renderItemBanner(CustomResourceModelRenderer host, TextureGallery gallery,
                                 BlockNeighborhood block, TileModelView view, String itemId,
                                 Object patternsComponent, int blockLight, int sunLight) {
        loadData();
        String color = itemId.substring(itemId.indexOf(':') + 1);
        color = color.substring(0, color.length() - "_banner".length());
        Integer base = dyeColors.get(color);
        if (base == null) return;
        int baseArgb = base;

        ResourcePath<Model> path = new ResourcePath<>(Key.MINECRAFT_NAMESPACE, "block/banner_rot_0");
        Model resource = path.getResource(host.getModelProvider());
        if (resource == null) return;

        int start = view.initialize().getStart();
        host.renderModel(block, resource, (index, target) -> {
            if (index == 0) target.set(
                    (baseArgb >> 16 & 0xFF) / 255f,
                    (baseArgb >> 8 & 0xFF) / 255f,
                    (baseArgb & 0xFF) / 255f, 1f, true);
            else target.set(1f, 1f, 1f, 1f, true);
        }, view);

        if (patternsComponent instanceof List<?> patterns) {
            for (int layer = 0; layer < patterns.size(); layer++) {
                if (!(patterns.get(layer) instanceof Map<?, ?> entry)) continue;
                String texture = patternTexture(entry.get("pattern"));
                Integer c = dyeColor(entry.get("color"));
                if (texture == null || c == null) continue;
                int textureId = gallery.get(Key.parse(texture));
                float offset = LAYER_OFFSET * (layer + 1);
                for (PatternFace face : standingFaces)
                    patternQuad(view, face, offset, textureId, c, blockLight, sunLight);
            }
        }

        // leave at natural scale (~1.833 blocks tall); callers apply display-context scaling
        view.initialize(start);
        view.translate(-0.5f, 0f, -0.5f)
                .rotateYXZ(0f, 180f, 0f) // banner_rot_0 faces south; item space faces north
                .translate(0.5f, 0f, 0.5f);
    }

    static String patternTexture(Object pattern) {
        String key;
        switch (pattern) {
            case String s -> key = s.indexOf(':') >= 0 ? s : "minecraft:" + s;
            case Map<?, ?> map when map.get("asset_id") instanceof String assetId -> {
                int i = assetId.indexOf(':');
                String ns = i >= 0 ? assetId.substring(0, i) : "minecraft";
                String path = i >= 0 ? assetId.substring(i + 1) : assetId;
                String mapped = patternTextures.get(ns + ":" + path);
                return mapped != null ? mapped : ns + ":entity/banner/" + path;
            }
            case null, default -> { return null; }
        }
        return patternTextures.get(key);
    }

    static Integer dyeColorByIndex(int index) {
        loadData();
        if (index < 0 || index >= LEGACY_DYE_ORDER.length) return null;
        return dyeColors.get(LEGACY_DYE_ORDER[index]);
    }

    static Integer dyeColor(Object color) {
        return switch (color) {
            case String s -> dyeColors.get(s);
            case Number n when n.intValue() >= 0 && n.intValue() < LEGACY_DYE_ORDER.length ->
                    dyeColors.get(LEGACY_DYE_ORDER[n.intValue()]);
            case null, default -> null;
        };
    }

    static void patternQuad(TileModelView tileModel, PatternFace face, float offset,
                             int textureId, int argb, int blockLight, int sunLight) {
        float[] p = face.p, uv = face.uv, n = face.n;
        float ox = n[0] * offset, oy = n[1] * offset, oz = n[2] * offset;
        float[][] corners = new float[4][];
        float[][] uvs = new float[4][];
        for (int i = 0; i < 4; i++) {
            corners[i] = new float[]{p[i * 3] + ox, p[i * 3 + 1] + oy, p[i * 3 + 2] + oz};
            uvs[i] = new float[]{uv[i * 2], uv[i * 2 + 1]};
        }
        Quads.add(tileModel, corners, uvs, textureId, argb, blockLight, sunLight);
    }

    private static synchronized void loadData() {
        if (standingFaces != null) return;

        JsonObject data = Quads.readJson("/bluemap-entities-banners.json");
        JsonObject orientations = data.getAsJsonObject("orientations");
        standingFaces = faces(orientations.getAsJsonArray("standing"));
        wallFaces = faces(orientations.getAsJsonArray("wall"));

        patternTextures = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : data.getAsJsonObject("patterns").entrySet())
            patternTextures.put(e.getKey(), e.getValue().getAsString());

        dyeColors = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : data.getAsJsonObject("dye_colors").entrySet())
            dyeColors.put(e.getKey(), e.getValue().getAsInt());
    }

    private static PatternFace[] faces(JsonArray arr) {
        PatternFace[] faces = new PatternFace[arr.size()];
        for (int i = 0; i < faces.length; i++) {
            JsonObject o = arr.get(i).getAsJsonObject();
            faces[i] = new PatternFace(floats(o.getAsJsonArray("p")), floats(o.getAsJsonArray("uv")), floats(o.getAsJsonArray("n")));
        }
        return faces;
    }

    private static float[] floats(JsonArray arr) {
        float[] f = new float[arr.size()];
        for (int i = 0; i < f.length; i++) f[i] = arr.get(i).getAsFloat();
        return f;
    }

}
