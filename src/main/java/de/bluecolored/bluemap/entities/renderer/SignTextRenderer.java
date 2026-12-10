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
import com.google.gson.JsonParser;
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
import de.bluecolored.bluemap.core.world.mca.blockentity.SignBlockEntity;
import de.bluecolored.bluemap.entities.RenderFilter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders the sign block-model and adds the sign-text on top, using glyph-quads
 * that are uv-mapped into the vanilla font-textures. All layout-transformations,
 * font-metrics and colors are extracted from the vanilla client.
 */
public class SignTextRenderer implements BlockRenderer {

    private static final Map<String, Float> WALL_YAW = Map.of("south", 0f, "west", -90f, "north", -180f, "east", -270f);
    private static final int OUTLINE_COLOR_GLOWING_BLACK = -988212; // AbstractSignRenderer.BLACK_TEXT_OUTLINE_COLOR

    private record Glyph(int tex, float u0, float v0, float u1, float v1, float width, float height, float top, float advance, float boldOffset) {}
    private record Segment(String text, int color, boolean hasColor, boolean bold) {}

    private static Map<Integer, Glyph> glyphs;
    private static Glyph missingGlyph;
    private static String[] glyphTextures;
    private static Map<String, float[]> transforms;
    private static Map<String, Integer> dyeTextColors;
    private static Map<String, Integer> namedTextColors;
    private static Map<Character, Integer> legacyColors;

    private final ResourceModelRenderer modelRenderer;
    private final TextureGallery textureGallery;
    private final int[] glyphTextureIds;

    public SignTextRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        this.modelRenderer = new ResourceModelRenderer(resourcePack, textureGallery, renderSettings);
        this.textureGallery = textureGallery;
        loadData();
        this.glyphTextureIds = new int[glyphTextures.length];
        for (int i = 0; i < glyphTextures.length; i++)
            glyphTextureIds[i] = textureGallery.get(Key.parse(glyphTextures[i]));
    }

    @Override
    public void render(BlockNeighborhood block, Variant variant, TileModelView tileModel, Color blockColor) {
        modelRenderer.render(block, variant, tileModel, blockColor);

        if (!RenderFilter.isSignText()) return;
        if (!(block.getBlockEntity() instanceof SignBlockEntity sign)) return;

        String id = block.getBlockState().getId().getValue();
        boolean hanging = id.contains("hanging_sign");
        String base = hanging ? "hanging_sign" : "sign";
        int lineHeight = hanging ? 9 : 10;

        // the text transforms are stored for rotation=0 and facing=south, every other orientation is the same
        // text turned about the block center (by 22.5 degrees per rotation step)
        Map<String, String> props = block.getBlockState().getProperties();
        boolean standing = props.containsKey("rotation");
        String orientation = standing ? "_standing" : "_wall";
        float yaw = standing ? -22.5f * Integer.parseInt(props.get("rotation")) : WALL_YAW.get(props.get("facing"));

        int start = tileModel.initialize().getStart();
        renderText(block, tileModel, sign.getFrontText(), transforms.get(base + orientation + "_front"), lineHeight);
        renderText(block, tileModel, sign.getBackText(), transforms.get(base + orientation + "_back"), lineHeight);
        tileModel.initialize(start)
                .translate(-0.5f, 0f, -0.5f)
                .rotateYXZ(0f, yaw, 0f)
                .translate(0.5f, 0f, 0.5f);
    }

    private void renderText(BlockNeighborhood block, TileModelView tileModel, SignBlockEntity.TextData text, float[] m, int lineHeight) {
        if (text == null || m == null) return;
        List<Object> messages = text.getMessages();
        if (messages == null || messages.isEmpty()) return;

        int baseColor = dyeTextColors.getOrDefault(text.getColor(), 0);
        boolean glowing = text.isHasGlowingText();
        int darkColor = glowing && baseColor == dyeTextColors.get("black")
                ? OUTLINE_COLOR_GLOWING_BLACK
                : scaleRGB(baseColor, 0.4f);
        int defaultColor = glowing || RenderFilter.isSignTextFullBrightness() ? baseColor : darkColor;

        LightData lightData = block.getLightData();
        int sunLight = lightData.getSkyLight();
        int blockLight = glowing ? 15 : lightData.getBlockLight();

        for (int line = 0; line < Math.min(4, messages.size()); line++) {
            List<Segment> segments = new ArrayList<>();
            extract(messages.get(line), defaultColor, false, segments);
            if (segments.isEmpty()) continue;

            float width = 0;
            for (Segment s : segments)
                for (int i = 0; i < s.text.length(); ) {
                    int cp = s.text.codePointAt(i);
                    i += Character.charCount(cp);
                    Glyph g = glyphs.getOrDefault(cp, missingGlyph);
                    width += g.advance + (s.bold ? g.boldOffset : 0);
                }
            if (width == 0) continue;

            float x = -width / 2f;
            float y = line * lineHeight - lineHeight * 2;

            for (Segment s : segments) {
                int color = s.hasColor ? s.color : defaultColor;
                for (int i = 0; i < s.text.length(); ) {
                    int cp = s.text.codePointAt(i);
                    i += Character.charCount(cp);
                    Glyph g = glyphs.getOrDefault(cp, missingGlyph);
                    if (g.tex >= 0) {
                        if (glowing) {
                            for (int ox = -1; ox <= 1; ox++)
                                for (int oy = -1; oy <= 1; oy++) {
                                    if (ox == 0 && oy == 0) continue;
                                    glyphQuad(tileModel, m, x + ox, y + oy, g, darkColor, blockLight, sunLight, 0f);
                                    if (s.bold) glyphQuad(tileModel, m, x + ox + g.boldOffset, y + oy, g, darkColor, blockLight, sunLight, 0f);
                                }
                        }
                        glyphQuad(tileModel, m, x, y, g, color, blockLight, sunLight, glowing ? 0.5f : 0f);
                        if (s.bold) glyphQuad(tileModel, m, x + g.boldOffset, y, g, color, blockLight, sunLight, glowing ? 0.5f : 0f);
                    }
                    x += g.advance + (s.bold ? g.boldOffset : 0);
                }
            }
        }
    }

    /** emits one glyph-quad, positions in text-pixel space transformed by the sign-text matrix */
    private void glyphQuad(TileModelView tileModel, float[] m, float x, float y, Glyph g, int argb, int blockLight, int sunLight, float z) {
        float x0 = x, x1 = x + g.width;
        float y0 = y + g.top, y1 = y + g.top + g.height;

        // corners: top-left, top-right, bottom-right, bottom-left (text-space is y-down)
        float[][] p = {
                apply(m, x0, y0, z),
                apply(m, x1, y0, z),
                apply(m, x1, y1, z),
                apply(m, x0, y1, z),
        };
        float[][] uv = {{g.u0, g.v0}, {g.u1, g.v0}, {g.u1, g.v1}, {g.u0, g.v1}};

        // wind the triangles so the faces point the way the text is facing
        float nx = (p[1][1] - p[0][1]) * (p[3][2] - p[0][2]) - (p[1][2] - p[0][2]) * (p[3][1] - p[0][1]);
        float ny = (p[1][2] - p[0][2]) * (p[3][0] - p[0][0]) - (p[1][0] - p[0][0]) * (p[3][2] - p[0][2]);
        float nz = (p[1][0] - p[0][0]) * (p[3][1] - p[0][1]) - (p[1][1] - p[0][1]) * (p[3][0] - p[0][0]);
        boolean forward = nx * m[2] + ny * m[6] + nz * m[10] >= 0;
        float[][] corners = forward ? p : new float[][]{p[0], p[3], p[2], p[1]};
        float[][] uvs = forward ? uv : new float[][]{uv[0], uv[3], uv[2], uv[1]};
        Quads.add(tileModel, corners, uvs, glyphTextureIds[g.tex], argb, blockLight, sunLight);
    }

    private static float[] apply(float[] m, float x, float y, float z) {
        return new float[]{
                m[0] * x + m[1] * y + m[2] * z + m[3],
                m[4] * x + m[5] * y + m[6] * z + m[7],
                m[8] * x + m[9] * y + m[10] * z + m[11],
        };
    }

    private static int scaleRGB(int argb, float f) {
        return ((int) ((argb >> 16 & 0xFF) * f) << 16) | ((int) ((argb >> 8 & 0xFF) * f) << 8) | (int) ((argb & 0xFF) * f);
    }

    // ------------------------------------------------------------ text extraction

    /** extracts styled text-runs from a sign-message (plain string, json-string or nbt text-component) */
    private static void extract(Object message, int color, boolean bold, List<Segment> out) {
        switch (message) {
            case null -> {}
            case String s -> {
                String trimmed = s.trim();
                if ((trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\""))) {
                    try {
                        extractJson(JsonParser.parseString(s), color, bold, out);
                        return;
                    } catch (Exception ignore) {
                        // not json, treat as plain text
                    }
                }
                extractLegacy(s, color, false, bold, out);
            }
            case Map<?, ?> map -> {
                int c = color;
                boolean hasColor = false;
                Object colorValue = map.get("color");
                if (colorValue instanceof String cs) {
                    Integer parsed = parseColor(cs);
                    if (parsed != null) { c = parsed; hasColor = true; }
                }
                boolean b = bold;
                Object boldValue = map.get("bold");
                if (boldValue instanceof Boolean bv) b = bv;
                else if (boldValue instanceof Number n) b = n.intValue() != 0;

                Object txt = map.get("text");
                if (txt instanceof String ts && !ts.isEmpty())
                    extractLegacy(ts, c, hasColor, b, out);
                if (map.get("extra") instanceof List<?> extra)
                    for (Object child : extra) extract(child, c, b, out);
            }
            case List<?> list -> {
                for (Object child : list) extract(child, color, bold, out);
            }
            default -> extractLegacy(String.valueOf(message), color, false, bold, out);
        }
    }

    private static void extractJson(JsonElement el, int color, boolean bold, List<Segment> out) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonPrimitive()) {
            extractLegacy(el.getAsString(), color, false, bold, out);
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) extractJson(child, color, bold, out);
        } else if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            int c = color;
            boolean hasColor = false;
            if (obj.has("color")) {
                Integer parsed = parseColor(obj.get("color").getAsString());
                if (parsed != null) { c = parsed; hasColor = true; }
            }
            boolean b = obj.has("bold") ? obj.get("bold").getAsBoolean() : bold;
            if (obj.has("text") && !obj.get("text").getAsString().isEmpty())
                extractLegacy(obj.get("text").getAsString(), c, hasColor, b, out);
            if (obj.has("extra"))
                extractJson(obj.get("extra"), c, b, out);
        }
    }

    /** splits a plain string on legacy formatting-codes into segments */
    private static void extractLegacy(String s, int color, boolean hasColor, boolean bold, List<Segment> out) {
        if (s.indexOf('\u00a7') < 0) {
            out.add(new Segment(s, color, hasColor, bold));
            return;
        }
        StringBuilder run = new StringBuilder();
        int c = color;
        boolean hc = hasColor, b = bold;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\u00a7' && i + 1 < s.length()) {
                if (!run.isEmpty()) {
                    out.add(new Segment(run.toString(), c, hc, b));
                    run.setLength(0);
                }
                char code = Character.toLowerCase(s.charAt(++i));
                Integer legacy = legacyColors.get(code);
                if (legacy != null) { c = legacy; hc = true; b = false; }
                else if (code == 'l') b = true;
                else if (code == 'r') { c = color; hc = hasColor; b = bold; }
                continue;
            }
            run.append(ch);
        }
        if (!run.isEmpty())
            out.add(new Segment(run.toString(), c, hc, b));
    }

    private static Integer parseColor(String value) {
        if (value.startsWith("#")) {
            try {
                return Integer.parseInt(value.substring(1), 16);
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return namedTextColors.get(value);
    }

    // ------------------------------------------------------------ data loading

    private static synchronized void loadData() {
        if (glyphs != null) return;

        JsonObject font = Quads.readJson("/bluemap-entities-font.json");
        JsonArray texArray = font.getAsJsonArray("textures");
        glyphTextures = new String[texArray.size()];
        for (int i = 0; i < texArray.size(); i++) glyphTextures[i] = texArray.get(i).getAsString();

        glyphs = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : font.getAsJsonObject("glyphs").entrySet())
            glyphs.put(e.getKey().codePointAt(0), parseGlyph(e.getValue().getAsJsonObject()));
        missingGlyph = font.has("missing")
                ? parseGlyph(font.getAsJsonObject("missing"))
                : new Glyph(-1, 0, 0, 0, 0, 0, 0, 0, 6, 1);

        JsonObject signs = Quads.readJson("/bluemap-entities-signs.json");
        transforms = new HashMap<>();
        dyeTextColors = new HashMap<>();
        namedTextColors = new HashMap<>();
        legacyColors = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : signs.entrySet()) {
            switch (e.getKey()) {
                case "dye_text_colors" -> {
                    for (Map.Entry<String, JsonElement> c : e.getValue().getAsJsonObject().entrySet())
                        dyeTextColors.put(c.getKey(), c.getValue().getAsInt());
                }
                case "text_colors" -> {
                    for (Map.Entry<String, JsonElement> c : e.getValue().getAsJsonObject().entrySet()) {
                        JsonArray pair = c.getValue().getAsJsonArray();
                        namedTextColors.put(c.getKey(), pair.get(1).getAsInt());
                        String code = pair.get(0).getAsString();
                        if (!code.isEmpty()) legacyColors.put(code.charAt(0), pair.get(1).getAsInt());
                    }
                }
                default -> {
                    JsonArray arr = e.getValue().getAsJsonArray();
                    float[] m = new float[16];
                    for (int i = 0; i < 16; i++) m[i] = arr.get(i).getAsFloat();
                    transforms.put(e.getKey(), m);
                }
            }
        }
    }

    private static Glyph parseGlyph(JsonObject o) {
        float boldOffset = o.has("boldOffset") ? o.get("boldOffset").getAsFloat() : 1;
        if (!o.has("tex"))
            return new Glyph(-1, 0, 0, 0, 0, 0, 0, 0, o.get("advance").getAsFloat(), boldOffset);
        float texW = o.get("texW").getAsFloat(), texH = o.get("texH").getAsFloat();
        float u = o.get("u").getAsFloat(), v = o.get("v").getAsFloat();
        float w = o.get("w").getAsFloat(), h = o.get("h").getAsFloat();
        float height = o.get("height").getAsFloat();
        float scale = height / h;
        return new Glyph(
                o.get("tex").getAsInt(),
                u / texW, v / texH, (u + w) / texW, (v + h) / texH,
                w * scale, height,
                7 - o.get("ascent").getAsFloat(),
                o.get("advance").getAsFloat(),
                boldOffset
        );
    }

}
