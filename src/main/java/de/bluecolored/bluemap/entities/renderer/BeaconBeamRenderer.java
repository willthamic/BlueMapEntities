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

import de.bluecolored.bluemap.core.map.TextureGallery;
import de.bluecolored.bluemap.core.map.hires.RenderSettings;
import de.bluecolored.bluemap.core.map.hires.TileModelView;
import de.bluecolored.bluemap.core.map.hires.block.BlockRenderer;
import de.bluecolored.bluemap.core.map.hires.block.ResourceModelRenderer;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.ResourcePack;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.blockstate.Variant;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.util.math.Color;
import de.bluecolored.bluemap.core.world.DimensionType;
import de.bluecolored.bluemap.core.world.block.BlockNeighborhood;
import de.bluecolored.bluemap.core.world.block.ExtendedBlock;
import de.bluecolored.bluemap.entities.RenderFilter;
import de.bluecolored.bluemap.entities.blockentity.BeaconBlockEntity;
import de.bluecolored.bluemap.entities.data.DyeColors;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Draws the beacon block, then its beam like vanilla's BeaconRenderer, standing still (animation time 0) and at the
 * width it has up close. The sections come from the same scan as BeaconBlockEntity.tick: starting at the beacon itself,
 * stained glass (and panes) colors the beam, any other block lets it through unless it blocks light completely.
 */
public class BeaconBeamRenderer implements BlockRenderer {

    private static final float SOLID_RADIUS = 0.2f;
    private static final float GLOW_RADIUS = 0.25f;
    // vanilla turns the solid beam by animationTime * 2.25 - 45 degrees
    private static final double SOLID_TURN = Math.toRadians(-45);

    // DyeColor order, matching DyeColors
    private static final String[] DYES = {
            "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"
    };
    private static final Map<Key, Integer> BEAM_COLORS = new HashMap<>();
    static {
        for (int i = 0; i < DYES.length; i++) {
            int color = DyeColors.argb(i);
            BEAM_COLORS.put(Key.minecraft(DYES[i] + "_stained_glass"), color);
            BEAM_COLORS.put(Key.minecraft(DYES[i] + "_stained_glass_pane"), color);
        }
        BEAM_COLORS.put(Key.minecraft("beacon"), DyeColors.argb(0));
    }
    private static final Key BEDROCK = Key.minecraft("bedrock");
    // blocks light completely but isn't drawn as a solid cube
    private static final Key TINTED_GLASS = Key.minecraft("tinted_glass");

    private final ResourceModelRenderer modelRenderer;
    private final int solidTexture, glowTexture;

    public BeaconBeamRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        this.modelRenderer = new ResourceModelRenderer(resourcePack, textureGallery, renderSettings);
        this.solidTexture = textureGallery.get(Key.parse("minecraft:entity/beacon/beacon_beam"));
        // the same texture at vanilla's glow alpha (32), since a face here can't carry its own alpha
        this.glowTexture = textureGallery.get(Key.parse("bluemap-entities:entity/beacon/beacon_beam_glow"));
    }

    @Override
    public void render(BlockNeighborhood block, Variant variant, TileModelView tileModel, Color blockColor) {
        modelRenderer.render(block, variant, tileModel, blockColor);

        // drawn by the web map instead, see BeaconBeamPass
        if (!RenderFilter.isBeaconBeams() || RenderFilter.isBeaconBeamsEverywhere()) return;
        if (!(block.getBlockEntity() instanceof BeaconBlockEntity beacon) || beacon.getLevels() <= 0) return;

        List<int[]> sections = sections(block);
        if (sections.isEmpty()) return;

        int start = tileModel.initialize().getStart();
        int y = 0;
        for (int[] section : sections) {
            int color = section[0], height = section[1];
            beam(tileModel, y, y + height, color);
            y += height;
        }
        tileModel.initialize(start);
    }

    /** {color, height} per section, height in blocks counted from the beacon; empty when something blocks the beam */
    public static List<int[]> sections(ExtendedBlock block) {
        DimensionType dimension = block.getDimensionType();
        int x = block.getX(), z = block.getZ();
        int top = dimension.getMinY() + dimension.getHeight() - 1;

        // own copy, so scanning far up doesn't move the cached neighbors the core renderer still uses. a fresh copy
        // thinks it is at 0,0,0 and would skip a first set to there, so move it somewhere else first
        ExtendedBlock probe = block.copy();
        probe.set(x + 1, block.getY(), z);

        List<int[]> sections = new ArrayList<>();
        int[] section = null;
        for (int y = block.getY(); y <= top; y++) {
            probe.set(x, y, z);
            Key id = probe.getBlockState().getId();
            Integer color = BEAM_COLORS.get(id);
            if (color != null) {
                if (sections.size() <= 1) {
                    section = new int[]{color, 1};
                    sections.add(section);
                } else if (color == section[0]) {
                    section[1]++;
                } else {
                    section = new int[]{average(section[0], color), 1};
                    sections.add(section);
                }
            } else if (section != null && !blocksBeam(probe, id)) {
                section[1]++;
            } else {
                return List.of();
            }
        }
        return sections;
    }

    // vanilla: light dampening 15, bedrock excepted. BlueMap doesn't know light dampening, a solid cube is the closest
    private static boolean blocksBeam(ExtendedBlock block, Key id) {
        if (id.equals(BEDROCK)) return false;
        return id.equals(TINTED_GLASS) || block.getProperties().isOccluding();
    }

    // ARGB.average: each channel halved separately
    private static int average(int a, int b) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8)
            out |= (((a >>> shift & 0xFF) + (b >>> shift & 0xFF)) / 2) << shift;
        return out;
    }

    private void beam(TileModelView tileModel, int y0, int y1, int color) {
        // solid beam: vanilla's corners (0, r), (r, 0), (-r, 0), (0, -r), turned about the block's vertical axis
        float[][] solid = {{0, SOLID_RADIUS}, {SOLID_RADIUS, 0}, {-SOLID_RADIUS, 0}, {0, -SOLID_RADIUS}};
        float cos = (float) Math.cos(SOLID_TURN), sin = (float) Math.sin(SOLID_TURN);
        for (float[] c : solid) {
            float cx = c[0], cz = c[1];
            c[0] = cx * cos + cz * sin;
            c[1] = -cx * sin + cz * cos;
        }
        sides(tileModel, solid, y0, y1, solidTexture, color, false);

        // vanilla draws the glow without culling, so the far side shows through it; the map culls back faces
        float g = GLOW_RADIUS;
        sides(tileModel, new float[][]{{-g, -g}, {g, -g}, {-g, g}, {g, g}}, y0, y1, glowTexture, color, true);
    }

    // vanilla renderPart's four faces of corners c1..c4: (c1, c2), (c4, c3), (c2, c4), (c3, c1)
    private static void sides(TileModelView tileModel, float[][] c, int y0, int y1, int texture, int color, boolean twoSided) {
        int[][] faces = {{0, 1}, {3, 2}, {1, 3}, {2, 0}};
        for (int[] f : faces) {
            side(tileModel, c[f[0]], c[f[1]], y0, y1, texture, color);
            if (twoSided) side(tileModel, c[f[1]], c[f[0]], y0, y1, texture, color);
        }
    }

    // vanilla renderQuad's vertex order. the texture only varies across the beam, so one stretched copy per section
    // looks like vanilla's repeats; the beam glows, so full light
    private static void side(TileModelView tileModel, float[] a, float[] b, int y0, int y1, int texture, int color) {
        float ax = 0.5f + a[0], az = 0.5f + a[1], bx = 0.5f + b[0], bz = 0.5f + b[1];
        Quads.add(tileModel,
                new float[][]{{ax, y1, az}, {ax, y0, az}, {bx, y0, bz}, {bx, y1, bz}},
                new float[][]{{1, 0}, {1, 1}, {0, 1}, {0, 0}},
                texture, color, 15, 15);
    }
}
