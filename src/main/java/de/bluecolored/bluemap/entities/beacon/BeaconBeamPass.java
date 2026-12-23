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
package de.bluecolored.bluemap.entities.beacon;

import com.flowpowered.math.vector.Vector3i;
import de.bluecolored.bluemap.core.map.TextureGallery;
import de.bluecolored.bluemap.core.map.TileMetaConsumer;
import de.bluecolored.bluemap.core.map.hires.RenderPass;
import de.bluecolored.bluemap.core.map.hires.RenderSettings;
import de.bluecolored.bluemap.core.map.hires.TileModelView;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.ResourcePack;
import de.bluecolored.bluemap.core.world.World;
import de.bluecolored.bluemap.core.world.block.Block;
import de.bluecolored.bluemap.core.world.block.ExtendedBlock;
import de.bluecolored.bluemap.entities.RenderFilter;
import de.bluecolored.bluemap.entities.blockentity.BeaconBlockEntity;
import de.bluecolored.bluemap.entities.renderer.BeaconBeamRenderer;

import java.util.ArrayList;
import java.util.List;

/**
 * Adds nothing to the tile. Collects the beacons in the tile's area and hands them to {@link BeaconBeamLayer}, which
 * replaces whatever it had for that area, so a beacon that is gone drops out when its tile renders again.
 */
public class BeaconBeamPass implements RenderPass {

    private static final int CHUNK_SIZE = 16;

    private final ResourcePack resourcePack;
    private final RenderSettings renderSettings;

    public BeaconBeamPass(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        this.resourcePack = resourcePack;
        this.renderSettings = renderSettings;
    }

    @Override
    public void render(World world, Vector3i modelMin, Vector3i modelMax, Vector3i modelAnchor, TileModelView tileModel, TileMetaConsumer tileMetaConsumer) {
        if (!RenderFilter.isBeaconBeams() || !RenderFilter.isBeaconBeamsEverywhere()) return;

        int minX = modelMin.getX(), minZ = modelMin.getZ(), maxX = modelMax.getX(), maxZ = modelMax.getZ();

        List<BeaconBlockEntity> found = new ArrayList<>();
        for (int cx = Math.floorDiv(minX, CHUNK_SIZE); cx <= Math.floorDiv(maxX, CHUNK_SIZE); cx++) {
            for (int cz = Math.floorDiv(minZ, CHUNK_SIZE); cz <= Math.floorDiv(maxZ, CHUNK_SIZE); cz++) {
                world.getChunkAtBlock(cx * CHUNK_SIZE, cz * CHUNK_SIZE).iterateBlockEntities(blockEntity -> {
                    if (!(blockEntity instanceof BeaconBlockEntity beacon) || beacon.getLevels() <= 0) return;
                    int x = beacon.getX(), z = beacon.getZ();
                    if (x < minX || x > maxX || z < minZ || z > maxZ) return;
                    found.add(beacon);
                });
            }
        }

        List<BeaconBeamLayer.Beacon> beacons = new ArrayList<>(found.size());
        if (!found.isEmpty()) {
            ExtendedBlock block = new ExtendedBlock(new Block(world, 0, 0, 0), resourcePack, renderSettings, world.getDimensionType());
            for (BeaconBlockEntity beacon : found) {
                block.set(beacon.getX(), beacon.getY(), beacon.getZ());
                if (!block.isInsideRenderBounds()) continue;

                List<int[]> sections = BeaconBeamRenderer.sections(block);
                if (sections.isEmpty()) continue;
                beacons.add(new BeaconBeamLayer.Beacon(beacon.getX(), beacon.getY(), beacon.getZ(), sections));
            }
        }

        BeaconBeamLayer.replaceArea(world.getId(), minX, minZ, maxX, maxZ, beacons);
    }

}
