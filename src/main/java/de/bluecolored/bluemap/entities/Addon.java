package de.bluecolored.bluemap.entities;

import de.bluecolored.bluemap.core.map.hires.block.BlockRendererType;
import de.bluecolored.bluemap.core.map.hires.entity.EntityRendererType;
import de.bluecolored.bluemap.core.map.hires.entity.ResourceModelRenderer;
import de.bluecolored.bluemap.core.map.hires.RenderPassType;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.mca.blockentity.BlockEntityType;
import de.bluecolored.bluemap.core.world.mca.entity.EntityType;
import de.bluecolored.bluemap.core.world.mca.entity.MCAEntity;
import de.bluecolored.bluemap.entities.blockentity.BeaconBlockEntity;
import de.bluecolored.bluemap.entities.player.PlayerModels;
import de.bluecolored.bluemap.entities.beacon.BeaconBeamLayer;
import de.bluecolored.bluemap.entities.beacon.BeaconBeamPass;
import de.bluecolored.bluemap.entities.blockentity.ShelfBlockEntity;
import de.bluecolored.bluemap.entities.entity.*;
import de.bluecolored.bluemap.entities.renderer.*;

import java.util.logging.Logger;

@SuppressWarnings("unused")
public class Addon implements Runnable {

    public static Logger LOGGER = Logger.getLogger("BlueMap Entities Addon");

    /** all baby/adult models where "Age" is a number */
    private static final String[] AGE_TYPES = {
            "goat", "hoglin", "panda", "sniffer", "turtle", "strider",
            "zoglin", "polar_bear", "nautilus"
    };

    /** all baby/dault models where "IsBaby" is a bool */
    private static final String[] BABY_TYPES = { "piglin", "zombified_piglin" };

    /** paintings and other non-mob entities, toggled by "static-entities" in bluemap-entities.conf */
    private static final String[] STATIC_TYPES = {
            "painting", "item_frame", "glow_item_frame", "armor_stand", "end_crystal", "leash_knot", "cushion",
            "minecart", "chest_minecart", "command_block_minecart", "furnace_minecart", "hopper_minecart",
            "spawner_minecart", "tnt_minecart", "bamboo_raft", "bamboo_chest_raft",
            "acacia_boat", "birch_boat", "cherry_boat", "dark_oak_boat", "jungle_boat", "mangrove_boat",
            "oak_boat", "pale_oak_boat", "poplar_boat", "spruce_boat",
            "acacia_chest_boat", "birch_chest_boat", "cherry_chest_boat", "dark_oak_chest_boat", "jungle_chest_boat",
            "mangrove_chest_boat", "oak_chest_boat", "pale_oak_chest_boat", "poplar_chest_boat", "spruce_chest_boat"
    };

    /** monsters, toggled by "hostile-mobs"; every type in neither list counts as a passive mob */
    private static final String[] HOSTILE_TYPES = {
            "zombie", "husk", "drowned", "frostbite", "zombie_villager", "giant",
            "skeleton", "wither_skeleton", "stray", "bogged", "parched",
            "creeper", "spider", "cave_spider", "enderman", "endermite", "silverfish",
            "blaze", "breeze", "vex", "guardian", "elder_guardian", "phantom", "ghast", "shulker", "creaking",
            "slime", "magma_cube", "sulfur_cube", "hoglin", "zoglin", "piglin", "piglin_brute", "zombified_piglin",
            "pillager", "vindicator", "evoker", "evoker_fangs", "illusioner", "witch", "ravager",
            "warden", "wither", "ender_dragon", "zombie_nautilus"
    };

    /** entrypoint when loaded as non-native addon */
    public static void init() {
        new Addon().run();
    }

    @Override
    public void run() {
        RenderFilter.loadConfig();
        for (String type : STATIC_TYPES)
            RenderFilter.register(Key.minecraft(type), RenderFilter.Category.STATIC);
        for (String type : HOSTILE_TYPES)
            RenderFilter.register(Key.minecraft(type), RenderFilter.Category.HOSTILE);

        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("llama"), Llama.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("trader_llama"), TraderLlama.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("bee"), Bee.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("cat"), Cat.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("ocelot"), Ocelot.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("chicken"), AgeVariantEntity.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("fox"), Fox.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("pig"), Pig.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("tropical_fish"), TropicalFish.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("zombie"), Zombie.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("husk"), Zombie.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("drowned"), Zombie.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("frostbite"), Zombie.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("cow"), AgeVariantEntity.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("sheep"), Sheep.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("skeleton"), Skeleton.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("wither_skeleton"), WitherSkeleton.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("stray"), Stray.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("bogged"), Bogged.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("parched"), Parched.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("dolphin"), AgeEntity.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("squid"), Squid.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("glow_squid"), GlowSquid.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("horse"), Horse.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("zombie_horse"), ZombieHorse.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("skeleton_horse"), SkeletonHorse.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("donkey"), Donkey.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("mule"), Mule.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("armadillo"), Armadillo.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("snow_golem"), SnowGolem.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("axolotl"), Axolotl.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("camel"), Camel.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("camel_husk"), CamelHusk.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("copper_golem"), CopperGolem.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("frog"), AgeVariantEntity.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("ghast"), MCAEntity.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("happy_ghast"), HappyGhast.class));
        for (String type : AGE_TYPES)
            EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft(type), AgeEntity.class));
        for (String type : BABY_TYPES)
            EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft(type), BabyEntity.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("mooshroom"), Mooshroom.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("zombie_nautilus"), AgeVariantEntity.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("rabbit"), Rabbit.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("parrot"), Parrot.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("wolf"), Wolf.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("salmon"), Salmon.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("armor_stand"), ArmorStand.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("pufferfish"), Pufferfish.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("slime"), CubeMob.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("magma_cube"), CubeMob.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("villager"), Villager.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("zombie_villager"), ZombieVillager.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("cushion"), Cushion.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("painting"), Painting.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("item_frame"), ItemFrame.class));
        EntityType.REGISTRY.register(new EntityType.Impl(Key.minecraft("glow_item_frame"), ItemFrame.class));


        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("llama"), FilteredRenderer.wrap(LlamaRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("trader_llama"), FilteredRenderer.wrap(LlamaRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("bee"), FilteredRenderer.wrap(BeeRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("cat"), FilteredRenderer.wrap(CatRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("ocelot"), FilteredRenderer.wrap(OcelotRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("chicken"), FilteredRenderer.wrap(ChickenRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("fox"), FilteredRenderer.wrap(FoxRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("pig"), FilteredRenderer.wrap(PigRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("tropical_fish"), FilteredRenderer.wrap(TropicalFishRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("zombie"), FilteredRenderer.wrap(ZombieRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("husk"), FilteredRenderer.wrap(HuskRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("drowned"), FilteredRenderer.wrap(DrownedRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("frostbite"), FilteredRenderer.wrap(FrostbiteRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("cow"), FilteredRenderer.wrap(CowRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("sheep"), FilteredRenderer.wrap(SheepRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("skeleton"), FilteredRenderer.wrap(SkeletonRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("wither_skeleton"), FilteredRenderer.wrap(SkeletonRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("stray"), FilteredRenderer.wrap(SkeletonRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("bogged"), FilteredRenderer.wrap(SkeletonRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("parched"), FilteredRenderer.wrap(SkeletonRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("dolphin"), FilteredRenderer.wrap(DolphinRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("squid"), FilteredRenderer.wrap(SquidRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("glow_squid"), FilteredRenderer.wrap(SquidRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("horse"), FilteredRenderer.wrap(HorseRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("zombie_horse"), FilteredRenderer.wrap(HostileHorseRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("skeleton_horse"), FilteredRenderer.wrap(HostileHorseRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("donkey"), FilteredRenderer.wrap(ChestedHorseRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("mule"), FilteredRenderer.wrap(ChestedHorseRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("armadillo"), FilteredRenderer.wrap(ArmadilloRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("snow_golem"), FilteredRenderer.wrap(SnowGolemRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("axolotl"), FilteredRenderer.wrap(AxolotlRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("camel"), FilteredRenderer.wrap(CamelRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("camel_husk"), FilteredRenderer.wrap(CamelRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("copper_golem"), FilteredRenderer.wrap(CopperGolemRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("frog"), FilteredRenderer.wrap(FrogRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("ghast"), FilteredRenderer.wrap(GhastRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("happy_ghast"), FilteredRenderer.wrap(GhastRenderer::new)));
        for (String type : AGE_TYPES)
            EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft(type), FilteredRenderer.wrap(AgeRenderer::new)));
        for (String type : BABY_TYPES)
            EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft(type), FilteredRenderer.wrap(BabyRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("mooshroom"), FilteredRenderer.wrap(VariantRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("zombie_nautilus"), FilteredRenderer.wrap(VariantRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("rabbit"), FilteredRenderer.wrap(VariantRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("parrot"), FilteredRenderer.wrap(VariantRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("wolf"), FilteredRenderer.wrap(WolfRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("salmon"), FilteredRenderer.wrap(SalmonRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("armor_stand"), FilteredRenderer.wrap(ArmorStandRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("pufferfish"), FilteredRenderer.wrap(PufferfishRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("slime"), FilteredRenderer.wrap(CubeRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("magma_cube"), FilteredRenderer.wrap(CubeRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("villager"), FilteredRenderer.wrap(VillagerRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("zombie_villager"), FilteredRenderer.wrap(VillagerRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("cushion"), FilteredRenderer.wrap(CushionRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(Key.minecraft("painting"), FilteredRenderer.wrap(PaintingRenderer::new)));
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(new Key("bluemap-entities", "item_frame"), FilteredRenderer.wrap(ItemFrameRenderer::new)));

        // entitystate parts without a renderer of their own point here, so the filter applies to them too
        EntityRendererType.REGISTRY.register(new EntityRendererType.Impl(new Key("bluemap-entities", "fixed"), FilteredRenderer.wrap(ResourceModelRenderer::new)));

        BlockRendererType.REGISTRY.register(new BlockRendererType.Impl(new Key("bluemap-entities", "sign"), SignTextRenderer::new));
        BlockRendererType.REGISTRY.register(new BlockRendererType.Impl(new Key("bluemap-entities", "banner"), BannerPatternRenderer::new));
        BlockRendererType.REGISTRY.register(new BlockRendererType.Impl(new Key("bluemap-entities", "shelf"), ShelfItemRenderer::new));
        BlockEntityType.REGISTRY.register(new BlockEntityType.Impl(Key.minecraft("shelf"), ShelfBlockEntity.class));
        BlockRendererType.REGISTRY.register(new BlockRendererType.Impl(new Key("bluemap-entities", "beacon"), BeaconBeamRenderer::new));
        BlockEntityType.REGISTRY.register(new BlockEntityType.Impl(Key.minecraft("beacon"), BeaconBlockEntity.class));

        RenderPassType.REGISTRY.register(new RenderPassType.Impl(new Key("bluemap-entities", "beacon_beams"), BeaconBeamPass::new));
        BeaconBeamLayer.init();
        PlayerModels.init();
    }

}
