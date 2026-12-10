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
import de.bluecolored.bluemap.core.resources.ResourcePath;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.ResourcePack;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.blockstate.Variant;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Model;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.util.math.Color;
import de.bluecolored.bluemap.core.world.LightData;
import de.bluecolored.bluemap.core.world.block.BlockNeighborhood;
import de.bluecolored.bluemap.entities.RenderFilter;
import de.bluecolored.bluemap.entities.blockentity.ShelfBlockEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ShelfItemRenderer extends CustomResourceModelRenderer implements BlockRenderer {

    // vanilla ShelfRenderer: slots 0.3125 apart, items 0.25 off the block center, scale 0.25, centered vertically or
    // stood on the bottom half with align_items_to_bottom. positions are in the shelf model's unrotated space
    // (facing=north), the variant's rotation then turns the items together with the shelf.
    private static final float SLOT_STEP = 0.3125f;
    private static final float ITEM_Z = 0.75f;
    private static final float ITEM_SCALE = 0.25f;

    private final ResourceModelRenderer modelRenderer;
    private final TextureGallery textureGallery;
    private final Map<String, Integer> spriteTextureIds = new HashMap<>();

    public ShelfItemRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        super(resourcePack, textureGallery, renderSettings);
        this.modelRenderer = new ResourceModelRenderer(resourcePack, textureGallery, renderSettings);
        this.textureGallery = textureGallery;
        ItemFrameRenderer.loadData();
    }

    @Override
    public void render(BlockNeighborhood block, Variant variant, TileModelView tileModel, Color blockColor) {
        modelRenderer.render(block, variant, tileModel, blockColor);

        if (!RenderFilter.isShelfItems()) return;
        if (!(block.getBlockEntity() instanceof ShelfBlockEntity shelf)) return;
        List<ShelfBlockEntity.Item> items = shelf.getItems();
        if (items == null || items.isEmpty()) return;

        LightData light = block.getLightData();
        int blockLight = light.getBlockLight();
        int sunLight = light.getSkyLight();
        boolean alignBottom = shelf.isAlignItemsToBottom();

        int start = tileModel.initialize().getStart();
        for (ShelfBlockEntity.Item item : items) {
            if (item.getId() == null || item.getSlot() < 0 || item.getSlot() > 2) continue;
            ItemFrameRenderer.ItemInfo info = ItemFrameRenderer.itemInfo(item.getId().getFormatted());
            if (info == null) continue;

            float cx = 0.5f - (item.getSlot() - 1) * SLOT_STEP;
            float half = ITEM_SCALE / 2f;
            float cy = alignBottom ? 0.25f + half : 0.5f;

            switch (info.kind()) {
                case "flat" -> {
                    TileModelView sprite = tileModel.initialize();
                    if (RenderFilter.isItemDepthFramesAndShelves())
                        ExtrudedSprite.placed(sprite, info, item.getComponents(),
                                textureGallery, spriteTextureIds, cx, cy, ITEM_Z, half,
                                0, blockLight, sunLight);
                    else
                        ItemFrameRenderer.layeredSprite(sprite, info, item.getComponents(),
                                textureGallery, spriteTextureIds, cx, cy, ITEM_Z, half,
                                0, blockLight, sunLight);
                }
                case "model" -> {
                    ResourcePath<Model> path = new ResourcePath<>(info.value());
                    Model resource = path.getResource(getModelProvider());
                    if (resource == null) continue;
                    TileModelView itemView = tileModel.initialize();
                    renderModel(block, resource, TintColorProvider.NO_TINT, itemView);
                    itemView.translate(-0.5f, -0.5f, -0.5f)
                            .scale(ITEM_SCALE, ITEM_SCALE, ITEM_SCALE)
                            .translate(cx, cy, ITEM_Z);
                }
                case "special" -> {
                    if (!"banner".equals(info.value())) continue;
                    TileModelView itemView = tileModel.initialize();
                    BannerPatternRenderer.renderItemBanner(this, textureGallery, block, itemView,
                            item.getId().getFormatted(),
                            item.getComponents() == null ? null
                                    : item.getComponents().get("minecraft:banner_patterns"),
                            blockLight, sunLight);
                    // ON_SHELF display transform is absent for banners -> natural scale x 0.25
                    float bh = ItemFrameRenderer.BANNER_HEIGHT * ITEM_SCALE;
                    float bcy = alignBottom ? 0.25f + bh / 2f : 0.5f;
                    itemView.translate(-0.5f, -ItemFrameRenderer.BANNER_HEIGHT / 2f, -0.5f)
                            .scale(ITEM_SCALE, ITEM_SCALE, ITEM_SCALE)
                            .translate(cx, bcy, ITEM_Z);
                }
                default -> { }
            }
        }

        tileModel.initialize(start);
        if (variant.isTransformed())
            tileModel.transform(variant.getTransformMatrix());
    }
}
