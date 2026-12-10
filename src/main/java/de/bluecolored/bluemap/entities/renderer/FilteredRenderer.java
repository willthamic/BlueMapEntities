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

import de.bluecolored.bluemap.core.map.hires.TileModelView;
import de.bluecolored.bluemap.core.map.hires.entity.EntityRenderer;
import de.bluecolored.bluemap.core.map.hires.entity.EntityRendererFactory;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.entitystate.Part;
import de.bluecolored.bluemap.core.world.Entity;
import de.bluecolored.bluemap.core.world.block.BlockNeighborhood;
import de.bluecolored.bluemap.entities.RenderFilter;

/**
 * Wraps every entity renderer the addon registers, so the bluemap-entities.conf categories and the
 * z-fight offset apply to all entities in one place.
 */
public class FilteredRenderer implements EntityRenderer {

    private final EntityRenderer delegate;

    public FilteredRenderer(EntityRenderer delegate) {
        this.delegate = delegate;
    }

    public static EntityRendererFactory wrap(EntityRendererFactory factory) {
        return (resourcePack, textureGallery, renderSettings) -> new FilteredRenderer(factory.create(resourcePack, textureGallery, renderSettings));
    }

    @Override
    public void render(Entity entity, BlockNeighborhood block, Part part, TileModelView tileModel) {
        if (!RenderFilter.shouldRender(entity)) return;

        long startTime = System.nanoTime();
        delegate.render(entity, block, part, tileModel);
        RenderFilter.recordRenderTime(System.nanoTime() - startTime);

        // mobs packed into the same spot (pens, farms) z-fight; nudge each one by a tiny offset derived from its uuid,
        // so it stays the same across re-renders. wall-mounted entities are left flush against their wall.
        if (entity.getUuid() != null && !RenderFilter.isStatic(entity.getId())) {
            int h = entity.getUuid().hashCode();
            tileModel.translate(((h & 0xFF) - 128) * 0.00002f, ((h >> 8 & 0xFF) - 128) * 0.00002f, ((h >> 16 & 0xFF) - 128) * 0.00002f);
        }
    }

}
