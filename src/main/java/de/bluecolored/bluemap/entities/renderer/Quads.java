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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.bluecolored.bluemap.core.map.hires.TileModel;
import de.bluecolored.bluemap.core.map.hires.TileModelView;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Helpers for the renderers that build geometry by hand instead of from a model (sign text, banner patterns, item sprites). */
final class Quads {

    private Quads() {}

    /**
     * Adds the quad p0-p1-p2-p3 as the triangles (p0, p1, p2) and (p0, p2, p3) in a new range of the view.
     * The winding decides which side is visible. Hand-built quads are unshaded (no ambient occlusion).
     */
    static void add(TileModelView view, float[][] p, float[][] uv, int textureId, int argb, int blockLight, int sunLight) {
        view.initialize();
        view.add(2);
        TileModel model = view.getTileModel();
        int f = view.getStart();

        model.setPositions(f, p[0][0], p[0][1], p[0][2], p[1][0], p[1][1], p[1][2], p[2][0], p[2][1], p[2][2]);
        model.setPositions(f + 1, p[0][0], p[0][1], p[0][2], p[2][0], p[2][1], p[2][2], p[3][0], p[3][1], p[3][2]);
        model.setUvs(f, uv[0][0], uv[0][1], uv[1][0], uv[1][1], uv[2][0], uv[2][1]);
        model.setUvs(f + 1, uv[0][0], uv[0][1], uv[2][0], uv[2][1], uv[3][0], uv[3][1]);

        float r = (argb >> 16 & 0xFF) / 255f, g = (argb >> 8 & 0xFF) / 255f, b = (argb & 0xFF) / 255f;
        for (int i = f; i < f + 2; i++) {
            model.setMaterialIndex(i, textureId);
            model.setColor(i, r, g, b);
            model.setBlocklight(i, blockLight);
            model.setSunlight(i, sunLight);
            model.setAOs(i, 1f, 1f, 1f);
        }
    }

    /** Reads one of the addon's generated data files from the jar. */
    static JsonObject readJson(String path) {
        try (InputStream in = Quads.class.getResourceAsStream(path)) {
            if (in == null) throw new IOException("resource not found in addon jar: " + path);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

}
