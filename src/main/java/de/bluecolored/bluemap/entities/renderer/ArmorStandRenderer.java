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
import de.bluecolored.bluemap.core.resources.ResourcePath;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.ResourcePack;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.entitystate.Part;
import de.bluecolored.bluemap.core.resources.pack.resourcepack.model.Model;
import de.bluecolored.bluemap.core.world.Entity;
import de.bluecolored.bluemap.core.world.LightData;
import de.bluecolored.bluemap.core.world.block.BlockNeighborhood;
import de.bluecolored.bluemap.entities.RenderFilter;
import de.bluecolored.bluemap.entities.data.EquipmentData;
import de.bluecolored.bluemap.entities.data.ItemStack;
import de.bluecolored.bluemap.entities.entity.ArmorStand;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Armor stands with their pose, worn armor and held items, following vanilla's ArmorStandModel / ArmorStandArmorModel: every limb is
 * its own model (tools/armor_gen.py) turned about its pivot by the limb's pose. Items in the hands and on the head follow vanilla's
 * ItemInHandLayer and CustomHeadLayer with the item model's display transforms (tools/itemdata_gen.py).
 * Small armor stands use the same limb models with vanilla's small-stand pivots and scales (half size, three quarter size head).
 * The minecraft:scale attribute scales the whole result.
 */
public class ArmorStandRenderer extends CustomResourceModelRenderer {

    // vanilla ArmorStand.DEFAULT_*_POSE, used for limbs the saved Pose leaves out
    private static final float[] DEFAULT_HEAD = {0f, 0f, 0f}, DEFAULT_BODY = {0f, 0f, 0f},
            DEFAULT_LEFT_ARM = {-10f, 0f, -10f}, DEFAULT_RIGHT_ARM = {-15f, 0f, 10f},
            DEFAULT_LEFT_LEG = {-1f, 0f, -1f}, DEFAULT_RIGHT_LEG = {1f, 0f, 1f};

    // vanilla EntityTypes.ARMOR_STAND eye height; small stands are scaled by half, markers have no size, and the scale attribute
    // scales it like the rest of the entity
    private static final float EYE_HEIGHT = 1.7775f;

    private static List<String> standParts;
    // pivots in BlueMap model pixels, {x, y, z, scale}; the limb models are authored at the normal stand's pivots
    private static Map<String, float[]> standPivots, armorPivots, smallStandPivots, smallArmorPivots;
    private static Map<String, List<String>> armorParts;
    private static Map<String, List<ArmorLayer>> layersByAssetAndType;
    private static Map<String, String> itemAssets;

    private static List<float[]> heldTransforms;
    private static Map<String, HeldItem> handItems, headItems;

    private record ArmorLayer(String texture, boolean dyeable, int undyedColor) {}

    /** an item's model in a display context, and the index of its display transform per hand (or on the head) */
    private record HeldItem(ItemFrameRenderer.ItemInfo info, int right, int left) {}

    // Minecraft's entity model space (y down, x mirrored, 1.5 blocks between feet and model origin) into BlueMap's, row-major
    private static final float[] TO_BLUEMAP = {
            -1f, 0f, 0f, 0f,
            0f, -1f, 0f, 1.5f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
    };

    private final TextureGallery textureGallery;
    private final Map<String, Integer> spriteTextureIds = new HashMap<>();

    public ArmorStandRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        super(resourcePack, textureGallery, renderSettings);
        this.textureGallery = textureGallery;
        loadData();
    }

    @Override
    public void render(Entity entity, BlockNeighborhood block, Part part, TileModelView tileModel) {
        if (!(entity instanceof ArmorStand stand)) return;

        LightData light = light(stand, block);
        setLightOverride(light);
        try {
            renderStand(stand, block, light, tileModel);
        } finally {
            setLightOverride(null);
        }

        // apply part transform
        if (part.isTransformed())
            tileModel.transform(part.getTransformMatrix());

        // vanilla LivingEntityRenderer scales by the scale attribute about the feet, before the yaw turn (both commute)
        float scale = stand.getScale();
        if (scale != 1f)
            tileModel.scale(scale, scale, scale);
    }

    /**
     * Vanilla lights an entity at its eye position, not at its feet, so a stand sunk into a block still shows lit. When the eye
     * block is dark too (a stand buried in a wall with only its item sticking out), the brightest block next to it is used, so
     * what pokes out isn't drawn black.
     */
    private static LightData light(ArmorStand stand, BlockNeighborhood block) {
        double y = stand.getPos().getY();
        float eyeHeight = stand.isMarker() ? 0f : (stand.isSmall() ? EYE_HEIGHT / 2f : EYE_HEIGHT) * stand.getScale();
        int eyeDy = (int) Math.floor(y + eyeHeight) - (int) Math.floor(y);

        LightData eye = block.getNeighborBlock(0, eyeDy, 0).getLightData();
        int sky = eye.getSkyLight(), blockLight = eye.getBlockLight();
        if (sky == 0 && blockLight == 0) {
            int[][] sides = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
            for (int[] side : sides) {
                LightData neighbor = block.getNeighborBlock(side[0], eyeDy + side[1], side[2]).getLightData();
                sky = Math.max(sky, neighbor.getSkyLight());
                blockLight = Math.max(blockLight, neighbor.getBlockLight());
            }
        }
        return new LightData(sky, blockLight);
    }

    private void renderStand(ArmorStand stand, BlockNeighborhood block, LightData light, TileModelView tileModel) {
        Map<String, float[]> pivots = stand.isSmall() ? smallStandPivots : standPivots;
        int start = tileModel.initialize().getStart();
        if (!stand.isInvisible()) {
            for (String limb : standParts) {
                if (!stand.isShowArms() && limb.endsWith("_arm")) continue;
                if (stand.isNoBasePlate() && limb.equals("base_plate")) continue;
                if (stand.isSmall() && limb.equals("head")) {
                    renderSmallHead(stand, block, pivots.get(limb), tileModel);
                    continue;
                }
                renderLimb(stand, block, "armor_stand/stand/" + limb, TintColorProvider.NO_TINT, standPivots.get(limb), pivots.get(limb), standRotation(stand, limb), tileModel);
            }
        }

        EquipmentData equipment = stand.getEquipment();
        if (equipment != null) {
            // like vanilla, a head item that isn't worn as armor is drawn as an item on the head
            if (!renderArmor(stand, block, "head", equipment.getHead(), tileModel))
                renderHeadItem(stand, block, light, equipment.getHead(), tileModel);
            renderArmor(stand, block, "chest", equipment.getChest(), tileModel);
            renderArmor(stand, block, "legs", equipment.getLegs(), tileModel);
            renderArmor(stand, block, "feet", equipment.getFeet(), tileModel);

            // armor stands hold their main hand item in the right hand, also with arms hidden
            renderHandItem(stand, block, light, equipment.getMainhand(), false, tileModel);
            renderHandItem(stand, block, light, equipment.getOffhand(), true, tileModel);
        }
        tileModel.initialize(start);
    }

    /** @return whether the item is worn as armor */
    private boolean renderArmor(ArmorStand stand, BlockNeighborhood block, String slot, ItemStack item, TileModelView tileModel) {
        if (item == null || item.getId() == null) return false;
        String asset = equippableAsset(item);
        if (asset == null) return false;
        List<ArmorLayer> layers = layersByAssetAndType.get(asset + (slot.equals("legs") ? "|humanoid_leggings" : "|humanoid"));
        if (layers == null) return false;

        for (ArmorLayer layer : layers) {
            TintColorProvider tint = TintColorProvider.NO_TINT;
            if (layer.dyeable()) {
                int color = dyedColor(item, layer.undyedColor());
                tint = (index, target) -> target.set(color, true);
            }
            for (String limb : armorParts.get(slot))
                renderLimb(stand, block, "armor_stand/armor/" + slot + "/" + layer.texture() + "/" + limb, tint,
                        armorPivots.get(limb), (stand.isSmall() ? smallArmorPivots : armorPivots).get(limb), limbPose(stand, limb), tileModel);
        }
        return true;
    }

    private void renderHandItem(ArmorStand stand, BlockNeighborhood block, LightData light, ItemStack item, boolean left, TileModelView tileModel) {
        if (item == null || item.getId() == null) return;
        HeldItem held = handItems.get(item.getId().getFormatted());
        if (held == null) return;
        String arm = left ? "left_arm" : "right_arm";
        float[] pivot = (stand.isSmall() ? smallStandPivots : standPivots).get(arm);
        float[] matrix = handMatrix(pivot, limbPose(stand, arm), left, heldTransforms.get(left ? held.left() : held.right()));
        renderItem(block, light, held.info(), item, matrix, tileModel);
    }

    private void renderHeadItem(ArmorStand stand, BlockNeighborhood block, LightData light, ItemStack item, TileModelView tileModel) {
        if (item == null || item.getId() == null) return;
        HeldItem held = headItems.get(item.getId().getFormatted());
        if (held == null) return;
        float[] pivot = (stand.isSmall() ? smallStandPivots : standPivots).get("head");
        float[] matrix = headMatrix(pivot, limbPose(stand, "head"), heldTransforms.get(held.right()));
        renderItem(block, light, held.info(), item, matrix, tileModel);
    }

    /** draws an item model (authored in 0..1 item space, like vanilla's) and moves it into place with the given matrix */
    private void renderItem(BlockNeighborhood block, LightData light, ItemFrameRenderer.ItemInfo info, ItemStack item, float[] matrix, TileModelView tileModel) {
        int start = tileModel.initialize().getStart();
        switch (info.kind()) {
            case "flat" -> {
                if (RenderFilter.isItemDepthArmorStands()) {
                    // built in vanilla's item space already
                    ExtrudedSprite.layered(tileModel, info, item.getComponents(), textureGallery, spriteTextureIds,
                            light.getBlockLight(), light.getSkyLight());
                } else {
                    ItemFrameRenderer.layeredSprite(tileModel, info, item.getComponents(), textureGallery, spriteTextureIds,
                            0.5f, 0.5f, 0.5f, 0.5f, 0, light.getBlockLight(), light.getSkyLight());
                    // the sprite is built facing -z with its top-left texel at +x, vanilla's flat item faces +z with it at -x
                    tileModel.initialize(start)
                            .translate(-0.5f, 0f, -0.5f)
                            .rotateYXZ(0f, 180f, 0f)
                            .translate(0.5f, 0f, 0.5f);
                }
            }
            case "model" -> {
                Model resource = new ResourcePath<Model>(info.value()).getResource(getModelProvider());
                if (resource == null) return;
                renderModel(block, resource, TintColorProvider.NO_TINT, tileModel);
            }
            default -> {
                return;
            }
        }
        tileModel.initialize(start).transform(
                matrix[0], matrix[1], matrix[2], matrix[3],
                matrix[4], matrix[5], matrix[6], matrix[7],
                matrix[8], matrix[9], matrix[10], matrix[11],
                matrix[12], matrix[13], matrix[14], matrix[15]);
    }

    /**
     * Item space into BlueMap's entity space for an item in a hand: vanilla's arm transform (ModelPart.translateAndRotate),
     * ItemInHandLayer.submitArmWithItem and ItemTransform.apply. Pivot {x, y, z, scale} in BlueMap model pixels, pose in degrees.
     */
    static float[] handMatrix(float[] pivot, float[] pose, boolean left, float[] transform) {
        return multiply(TO_BLUEMAP,
                limbMatrix(pivot, pose),
                rotationX(-90f), rotationY(180f),
                translation((left ? -1f : 1f) / 16f, 2f / 16f, -10f / 16f),
                itemTransform(transform, left));
    }

    /** Item space into BlueMap's entity space for an item on the head: the head transform, then CustomHeadLayer.translateToHead. */
    static float[] headMatrix(float[] pivot, float[] pose, float[] transform) {
        return multiply(TO_BLUEMAP,
                limbMatrix(pivot, pose),
                translation(0f, -0.25f, 0f),
                rotationY(180f),
                scaling(0.625f, -0.625f, -0.625f),
                itemTransform(transform, false));
    }

    // vanilla ModelPart.translateAndRotate in Minecraft's model space: pivot / 16, rotationZYX, then the part's scale
    private static float[] limbMatrix(float[] pivot, float[] pose) {
        return multiply(translation(-pivot[0] / 16f, (24f - pivot[1]) / 16f, pivot[2] / 16f),
                rotationZ(pose[2]), rotationY(pose[1]), rotationX(pose[0]),
                scaling(pivot[3], pivot[3], pivot[3]));
    }

    // vanilla ItemTransform.apply: {rotation xyz, translation xyz in blocks, scale xyz}, mirrored for the left hand
    private static float[] itemTransform(float[] t, boolean left) {
        float side = left ? -1f : 1f;
        return multiply(translation(side * t[3], t[4], t[5]),
                rotationX(t[0]), rotationY(side * t[1]), rotationZ(side * t[2]),
                scaling(t[6], t[7], t[8]),
                translation(-0.5f, -0.5f, -0.5f));
    }

    private static float[] multiply(float[]... matrices) {
        float[] result = matrices[0];
        for (int m = 1; m < matrices.length; m++) {
            float[] a = result, b = matrices[m], c = new float[16];
            for (int row = 0; row < 4; row++)
                for (int col = 0; col < 4; col++)
                    for (int k = 0; k < 4; k++)
                        c[row * 4 + col] += a[row * 4 + k] * b[k * 4 + col];
            result = c;
        }
        return result;
    }

    private static float[] translation(float x, float y, float z) {
        return new float[]{1f, 0f, 0f, x, 0f, 1f, 0f, y, 0f, 0f, 1f, z, 0f, 0f, 0f, 1f};
    }

    private static float[] scaling(float x, float y, float z) {
        return new float[]{x, 0f, 0f, 0f, 0f, y, 0f, 0f, 0f, 0f, z, 0f, 0f, 0f, 0f, 1f};
    }

    private static float[] rotationX(float degrees) {
        float c = (float) Math.cos(Math.toRadians(degrees)), s = (float) Math.sin(Math.toRadians(degrees));
        return new float[]{1f, 0f, 0f, 0f, 0f, c, -s, 0f, 0f, s, c, 0f, 0f, 0f, 0f, 1f};
    }

    private static float[] rotationY(float degrees) {
        float c = (float) Math.cos(Math.toRadians(degrees)), s = (float) Math.sin(Math.toRadians(degrees));
        return new float[]{c, 0f, s, 0f, 0f, 1f, 0f, 0f, -s, 0f, c, 0f, 0f, 0f, 0f, 1f};
    }

    private static float[] rotationZ(float degrees) {
        float c = (float) Math.cos(Math.toRadians(degrees)), s = (float) Math.sin(Math.toRadians(degrees));
        return new float[]{c, -s, 0f, 0f, s, c, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f};
    }

    /**
     * Vanilla 26.4's ArmorStandModelTransformer thins the small stand's head stick to 2/3 in x and z (CubeDefinition.growByFactor,
     * about the cube's center, which sits on the pivot's x and z) before the usual small-stand pivot and scale.
     */
    private void renderSmallHead(ArmorStand stand, BlockNeighborhood block, float[] pivot, TileModelView tileModel) {
        float[] restPivot = standPivots.get("head");
        TileModelView limb = tileModel.initialize();
        super.render(stand, block, new ResourcePath<>("bluemap-entities", "armor_stand/stand/head"), TintColorProvider.NO_TINT, limb);
        limb.translate(-restPivot[0] / 16f, 0f, -restPivot[2] / 16f)
                .scale(2f / 3f, 1f, 2f / 3f)
                .translate(restPivot[0] / 16f, 0f, restPivot[2] / 16f);
        pose(limb, restPivot, pivot, standRotation(stand, "head"));
    }

    private void renderLimb(Entity entity, BlockNeighborhood block, String model, TintColorProvider tint,
                            float[] restPivot, float[] pivot, float[] rotation, TileModelView tileModel) {
        TileModelView limb = tileModel.initialize();
        super.render(entity, block, new ResourcePath<>("bluemap-entities", model), tint, limb);
        pose(limb, restPivot, pivot, rotation);
    }

    /**
     * Turns a limb rendered at rest about its pivot (model pixels) like vanilla's ModelPart: rotationZYX(z, y, x), so x first, after the
     * part's scale. A small stand's limb moves from its rest pivot (where the model is authored) to the small pivot.
     * Minecraft models live in a y-down, x-mirrored space, which flips the sign of the x and y rotations here.
     */
    static void pose(TileModelView limb, float[] restPivot, float[] pivot, float[] rotation) {
        if (rotation[0] == 0 && rotation[1] == 0 && rotation[2] == 0 && pivot[3] == 1f
                && pivot[0] == restPivot[0] && pivot[1] == restPivot[1] && pivot[2] == restPivot[2]) return;
        limb.translate(-restPivot[0] / 16f, -restPivot[1] / 16f, -restPivot[2] / 16f)
                .scale(pivot[3], pivot[3], pivot[3])
                .rotateYXZ(-rotation[0], 0f, 0f)
                .rotateYXZ(0f, -rotation[1], 0f)
                .rotateYXZ(0f, 0f, rotation[2])
                .translate(pivot[0] / 16f, pivot[1] / 16f, pivot[2] / 16f);
    }

    private static float[] standRotation(ArmorStand stand, String limb) {
        return switch (limb) {
            // vanilla keeps the base plate aligned to the world: it cancels the entity's yaw
            case "base_plate" -> new float[]{0f, -stand.getRotation().getX(), 0f};
            case "left_body_stick", "right_body_stick", "shoulder_stick" -> limbPose(stand, "body");
            default -> limbPose(stand, limb);
        };
    }

    private static float[] limbPose(ArmorStand stand, String limb) {
        ArmorStand.Pose pose = stand.getPose();
        float[] saved = switch (limb) {
            case "head" -> pose == null ? null : pose.getHead();
            case "body" -> pose == null ? null : pose.getBody();
            case "left_arm" -> pose == null ? null : pose.getLeftArm();
            case "right_arm" -> pose == null ? null : pose.getRightArm();
            case "left_leg" -> pose == null ? null : pose.getLeftLeg();
            case "right_leg" -> pose == null ? null : pose.getRightLeg();
            default -> throw new IllegalArgumentException("not an armor stand limb: " + limb);
        };
        if (saved != null) return saved;
        return switch (limb) {
            case "head" -> DEFAULT_HEAD;
            case "body" -> DEFAULT_BODY;
            case "left_arm" -> DEFAULT_LEFT_ARM;
            case "right_arm" -> DEFAULT_RIGHT_ARM;
            case "left_leg" -> DEFAULT_LEFT_LEG;
            default -> DEFAULT_RIGHT_LEG;
        };
    }

    /** the item's equippable asset, from its components if it has one, else vanilla's default for the item */
    private static String equippableAsset(ItemStack item) {
        if (item.getComponents() != null && item.getComponents().get("minecraft:equippable") instanceof Map<?, ?> equippable) {
            Object asset = equippable.get("asset_id");
            return asset == null ? null : asset.toString();
        }
        return itemAssets.get(item.getId().getFormatted());
    }

    private static int dyedColor(ItemStack item, int undyed) {
        Object dyed = item.getComponents() == null ? null : item.getComponents().get("minecraft:dyed_color");
        if (dyed instanceof Number n) return 0xFF000000 | n.intValue();
        if (dyed instanceof Map<?, ?> m && m.get("rgb") instanceof Number n) return 0xFF000000 | n.intValue();
        return undyed;
    }

    private static synchronized void loadData() {
        if (standParts != null) return;
        JsonObject data = Quads.readJson("/bluemap-entities-armor.json");

        standPivots = pivots(data.getAsJsonObject("stand_pivots"));
        armorPivots = pivots(data.getAsJsonObject("armor_pivots"));
        smallStandPivots = pivots(data.getAsJsonObject("small_stand_pivots"));
        smallArmorPivots = pivots(data.getAsJsonObject("small_armor_pivots"));
        armorParts = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : data.getAsJsonObject("armor_parts").entrySet())
            armorParts.put(e.getKey(), strings(e.getValue().getAsJsonArray()));

        layersByAssetAndType = new HashMap<>();
        for (Map.Entry<String, JsonElement> asset : data.getAsJsonObject("assets").entrySet()) {
            for (Map.Entry<String, JsonElement> type : asset.getValue().getAsJsonObject().entrySet()) {
                List<ArmorLayer> layers = new ArrayList<>();
                for (JsonElement l : type.getValue().getAsJsonArray()) {
                    JsonObject o = l.getAsJsonObject();
                    boolean dyeable = o.get("dyeable").getAsBoolean();
                    layers.add(new ArmorLayer(o.get("texture").getAsString(), dyeable, dyeable ? o.get("undyed_color").getAsInt() : 0));
                }
                layersByAssetAndType.put(asset.getKey() + "|" + type.getKey(), layers);
            }
        }

        itemAssets = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : data.getAsJsonObject("items").entrySet())
            itemAssets.put(e.getKey(), e.getValue().getAsString());

        // held items share the frame renderer's sprite colors (potions, dyes)
        ItemFrameRenderer.loadData();
        JsonObject held = Quads.readJson("/bluemap-entities-held.json");
        heldTransforms = new ArrayList<>();
        for (JsonElement t : held.getAsJsonArray("transforms")) {
            JsonArray a = t.getAsJsonArray();
            float[] values = new float[9];
            for (int i = 0; i < 9; i++) values[i] = a.get(i).getAsFloat();
            heldTransforms.add(values);
        }
        handItems = new HashMap<>();
        headItems = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : held.getAsJsonObject("items").entrySet()) {
            JsonObject o = e.getValue().getAsJsonObject();
            if (o.has("hand")) {
                JsonObject hand = o.getAsJsonObject("hand");
                handItems.put(e.getKey(), new HeldItem(ItemFrameRenderer.parseItemInfo(hand), hand.get("right").getAsInt(), hand.get("left").getAsInt()));
            }
            if (o.has("head")) {
                JsonObject head = o.getAsJsonObject("head");
                int transform = head.get("transform").getAsInt();
                headItems.put(e.getKey(), new HeldItem(ItemFrameRenderer.parseItemInfo(head), transform, transform));
            }
        }

        standParts = strings(data.getAsJsonArray("stand_parts"));
    }

    private static Map<String, float[]> pivots(JsonObject o) {
        Map<String, float[]> result = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            JsonArray a = e.getValue().getAsJsonArray();
            float scale = a.size() > 3 ? a.get(3).getAsFloat() : 1f;
            result.put(e.getKey(), new float[]{a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat(), scale});
        }
        return result;
    }

    private static List<String> strings(JsonArray a) {
        List<String> result = new ArrayList<>();
        for (JsonElement e : a) result.add(e.getAsString());
        return result;
    }

}
