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
import de.bluecolored.bluemap.core.map.hires.TileModelView;
import de.bluecolored.bluemap.core.util.Key;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Flat item sprites with vanilla's one pixel of depth, as ItemModelGenerator builds them: the sprite on the front and back,
 * 1/16 apart, and a one-pixel side face at every edge between an opaque and a transparent pixel
 * (tools/sprite_edges_gen.py lists those edges). Built in vanilla's item space (0..1, front facing +z), the same space block
 * item models use.
 */
final class ExtrudedSprite {

    // ItemModelGenerator.MIN_Z / MAX_Z, in pixels
    private static final float MIN_Z = 7.5f, MAX_Z = 8.5f;
    // pulls the side faces' texture coordinates 0.1 pixel into their pixel, like vanilla, so they don't bleed into the next one
    private static final float UV_SHRINK = 0.1f;
    // stacked layers of a multi-layer sprite (potions, dyed items) grow by this per layer so they don't z-fight, in pixels
    static final float LAYER_OFFSET = 0.016f;

    private static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3;
    // vanilla SideDirection to the direction of the baked face
    private static final int[] FACE_DIRECTION = {Faces.UP, Faces.DOWN, Faces.EAST, Faces.WEST};

    private static Map<String, int[]> edges;

    private ExtrudedSprite() {}

    /** one quad: four corners in item space and their texture coordinates (0..1 across the sprite, v down) */
    record Quad(float[][] positions, float[][] uvs) {}

    /**
     * The quads of one sprite layer, in vanilla's order (front, back, then side faces). edges is the sprite's entry in
     * bluemap-entities-sprite-edges.json (null for no side faces), grow widens the layer's depth on both sides, in pixels.
     */
    static List<Quad> quads(int[] data, float grow) {
        List<Quad> quads = new ArrayList<>();
        float minZ = MIN_Z - grow, maxZ = MAX_Z + grow;

        // ItemModelGenerator.bakeExtrudedSprite
        quads.add(face(Faces.SOUTH, 0, 0, minZ, 16, 16, maxZ, 0, 0, 16, 16));
        quads.add(face(Faces.NORTH, 0, 0, minZ, 16, 16, maxZ, 16, 0, 0, 16));
        if (data == null) return quads;

        // ItemModelGenerator.bakeSideFaces
        float scaleX = 16f / data[0], scaleY = 16f / data[1];
        for (int i = 2; i < data.length; i++) {
            int side = data[i] >> 16, y = data[i] >> 8 & 0xFF, x = data[i] & 0xFF;
            float u0 = x + UV_SHRINK, u1 = x + 1 - UV_SHRINK;
            boolean horizontal = side == UP || side == DOWN;
            float v0 = horizontal ? y + UV_SHRINK : y + 1 - UV_SHRINK;
            float v1 = horizontal ? y + 1 - UV_SHRINK : y + UV_SHRINK;

            float x0 = x, y0 = y, x1 = x, y1 = y;
            switch (side) {
                case UP -> x1 += 1;
                case DOWN -> { x1 += 1; y0 += 1; y1 += 1; }
                case LEFT -> y1 += 1;
                default -> { x0 += 1; x1 += 1; y1 += 1; }
            }
            x0 *= scaleX; x1 *= scaleX;
            y0 = 16 - y0 * scaleY; y1 = 16 - y1 * scaleY;

            float[] uvs = {u0 * scaleX, v0 * scaleY, u1 * scaleX, v1 * scaleY};
            int direction = FACE_DIRECTION[side];
            quads.add(switch (side) {
                case UP -> face(direction, x0, y0, minZ, x1, y0, maxZ, uvs[0], uvs[1], uvs[2], uvs[3]);
                case DOWN -> face(direction, x0, y1, minZ, x1, y1, maxZ, uvs[0], uvs[1], uvs[2], uvs[3]);
                case LEFT -> face(direction, x0, y0, minZ, x0, y1, maxZ, uvs[0], uvs[1], uvs[2], uvs[3]);
                default -> face(direction, x1, y0, minZ, x1, y1, maxZ, uvs[0], uvs[1], uvs[2], uvs[3]);
            });
        }
        return quads;
    }

    /**
     * All layers of a flat item, top layer drawn last like vanilla. Each layer is a little deeper than the one below so their
     * fronts don't z-fight, and a side face a lower layer shares with a higher one is left out.
     */
    static void layered(TileModelView view, ItemFrameRenderer.ItemInfo info, Map<?, ?> components,
                        TextureGallery gallery, Map<String, Integer> textureIds, int blockLight, int sunLight) {
        loadData();
        String[] layers = info.layers() != null ? info.layers() : new String[]{info.value()};
        Set<String> covered = new HashSet<>();
        for (int k = layers.length - 1; k >= 0; k--) {
            String layer = layers[k];
            int textureId = textureIds.computeIfAbsent(layer,
                    key -> gallery.get(new Key(key.substring(0, key.indexOf(':')), key.substring(key.indexOf(':') + 1))));
            int argb = 0xFFFFFFFF;
            if (info.tints() != null && k < info.tints().length && info.tints()[k] != null) {
                argb = info.tints()[k];
                Integer custom = ItemFrameRenderer.customColor(components);
                if (custom != null) argb = custom;
            }

            List<Quad> quads = quads(edges.get(layer), k * LAYER_OFFSET);
            for (int q = 0; q < quads.size(); q++) {
                Quad quad = quads.get(q);
                // side faces are keyed by their corners in the sprite plane, which the depth offset doesn't change
                if (q >= 2 && !covered.add(sideKey(quad))) continue;
                Quads.add(view, quad.positions(), quad.uvs(), textureId, argb, blockLight, sunLight);
            }
        }
    }

    /**
     * The same item placed like ItemFrameRenderer.spriteQuads places a flat sprite: centered on cx, cy, 2 * half across, front
     * facing -z, turned clockwise in 45 degree steps as seen from the front. The depth is centered on cz.
     */
    static void placed(TileModelView view, ItemFrameRenderer.ItemInfo info, Map<?, ?> components,
                       TextureGallery gallery, Map<String, Integer> textureIds,
                       float cx, float cy, float cz, float half, int rotation, int blockLight, int sunLight) {
        int start = view.initialize().getStart();
        layered(view, info, components, gallery, textureIds, blockLight, sunLight);
        view.initialize(start)
                .translate(-0.5f, -0.5f, -0.5f)
                .rotateYXZ(0f, 180f, 0f)
                .scale(2 * half, 2 * half, 2 * half)
                .rotateYXZ(0f, 0f, 45f * rotation)
                .translate(cx, cy, cz);
    }

    static String sideKey(Quad quad) {
        StringBuilder key = new StringBuilder();
        for (float[] p : quad.positions())
            key.append(Math.round(p[0] * 4096)).append(',').append(Math.round(p[1] * 4096)).append(';');
        return key.toString();
    }

    /**
     * vanilla FaceBakery for an unrotated face of the box from..to (pixels) with texture coordinates {u0, v0, u1, v1} (pixels):
     * FaceInfo's corner order for the direction, corner i taking (u0, v0), (u0, v1), (u1, v1), (u1, v0).
     */
    private static Quad face(int direction, float fromX, float fromY, float fromZ, float toX, float toY, float toZ,
                             float u0, float v0, float u1, float v1) {
        float[] from = {fromX, fromY, fromZ}, to = {toX, toY, toZ};
        boolean[][] corners = Faces.CORNERS[direction];
        float[][] positions = new float[4][];
        for (int i = 0; i < 4; i++) {
            positions[i] = new float[3];
            for (int axis = 0; axis < 3; axis++)
                positions[i][axis] = (corners[i][axis] ? to[axis] : from[axis]) / 16f;
        }
        float[][] uvs = {{u0 / 16f, v0 / 16f}, {u0 / 16f, v1 / 16f}, {u1 / 16f, v1 / 16f}, {u1 / 16f, v0 / 16f}};
        return new Quad(positions, uvs);
    }

    /** vanilla FaceInfo: per direction, which of each corner's x, y, z come from "to" (true) or "from" (false) */
    private static final class Faces {
        static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;
        static final boolean F = false, T = true;
        static final boolean[][][] CORNERS = {
                {{F, F, T}, {F, F, F}, {T, F, F}, {T, F, T}},
                {{F, T, F}, {F, T, T}, {T, T, T}, {T, T, F}},
                {{T, T, F}, {T, F, F}, {F, F, F}, {F, T, F}},
                {{F, T, T}, {F, F, T}, {T, F, T}, {T, T, T}},
                {{F, T, F}, {F, F, F}, {F, F, T}, {F, T, T}},
                {{T, T, T}, {T, F, T}, {T, F, F}, {T, T, F}},
        };
    }

    /** the sprite's entry in bluemap-entities-sprite-edges.json, null for no side faces */
    static int[] edges(String sprite) {
        loadData();
        return edges.get(sprite);
    }

    private static synchronized void loadData() {
        if (edges != null) return;
        JsonObject data = Quads.readJson("/bluemap-entities-sprite-edges.json");
        Map<String, int[]> result = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : data.entrySet()) {
            JsonArray a = e.getValue().getAsJsonArray();
            int[] values = new int[a.size()];
            for (int i = 0; i < values.length; i++) values[i] = a.get(i).getAsInt();
            result.put(e.getKey(), values);
        }
        edges = result;
    }

}
