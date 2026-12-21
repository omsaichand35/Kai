package companion;

import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Encodes Minecraft tool categories, harvest tiers, mining speeds, and bag selection
 * so Kai knows which tool mines which block and when a tool upgrade is required.
 */
final class Tooling {
    enum ToolKind {
        HAND("Hand"), PICKAXE("Pickaxe"), AXE("Axe"), SHOVEL("Shovel"), HOE("Hoe"), SHEARS("Shears");
        final String display;
        ToolKind(String display) { this.display = display; }
    }

    record ToolInfo(ToolKind kind, int minTier, Item minTool) {}

    private static final Map<Item, Integer> PICKAXE_TIERS = Map.of(
        Items.WOODEN_PICKAXE, 1, Items.GOLDEN_PICKAXE, 1,
        Items.STONE_PICKAXE, 2, Items.COPPER_PICKAXE, 2,
        Items.IRON_PICKAXE, 3,
        Items.DIAMOND_PICKAXE, 4, Items.NETHERITE_PICKAXE, 4
    );

    private static final Map<Item, Integer> AXE_TIERS = Map.of(
        Items.WOODEN_AXE, 1, Items.GOLDEN_AXE, 1,
        Items.STONE_AXE, 2, Items.COPPER_AXE, 2,
        Items.IRON_AXE, 3,
        Items.DIAMOND_AXE, 4, Items.NETHERITE_AXE, 4
    );

    private static final Map<Item, Integer> SHOVEL_TIERS = Map.of(
        Items.WOODEN_SHOVEL, 1, Items.GOLDEN_SHOVEL, 1,
        Items.STONE_SHOVEL, 2, Items.COPPER_SHOVEL, 2,
        Items.IRON_SHOVEL, 3,
        Items.DIAMOND_SHOVEL, 4, Items.NETHERITE_SHOVEL, 4
    );

    private static final Map<Item, Integer> HOE_TIERS = Map.of(
        Items.WOODEN_HOE, 1, Items.GOLDEN_HOE, 1,
        Items.STONE_HOE, 2, Items.COPPER_HOE, 2,
        Items.IRON_HOE, 3,
        Items.DIAMOND_HOE, 4, Items.NETHERITE_HOE, 4
    );

    static ToolKind toolKind(Item item) {
        if (PICKAXE_TIERS.containsKey(item)) return ToolKind.PICKAXE;
        if (AXE_TIERS.containsKey(item)) return ToolKind.AXE;
        if (SHOVEL_TIERS.containsKey(item)) return ToolKind.SHOVEL;
        if (HOE_TIERS.containsKey(item)) return ToolKind.HOE;
        if (item == Items.SHEARS) return ToolKind.SHEARS;
        return ToolKind.HAND;
    }

    static int toolTier(Item item) {
        Integer p = PICKAXE_TIERS.get(item);
        if (p != null) return p;
        p = AXE_TIERS.get(item);
        if (p != null) return p;
        p = SHOVEL_TIERS.get(item);
        if (p != null) return p;
        p = HOE_TIERS.get(item);
        if (p != null) return p;
        return item == Items.SHEARS ? 1 : 0;
    }

    static int pickaxeTier(Item item) {
        return PICKAXE_TIERS.getOrDefault(item, 0);
    }

    static int maxPickaxeTier(SimpleContainer bag) {
        int best = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty()) best = Math.max(best, pickaxeTier(s.getItem()));
        }
        return best;
    }

    static Item minimumPickaxeForTier(int tier) {
        return switch (tier) {
            case 1 -> Items.WOODEN_PICKAXE;
            case 2 -> Items.STONE_PICKAXE;
            case 3 -> Items.IRON_PICKAXE;
            case 4 -> Items.DIAMOND_PICKAXE;
            default -> null;
        };
    }

    static ToolInfo inspect(BlockState state) {
        Block block = state.getBlock();
        String path = BuiltInRegistries.BLOCK.getKey(block).getPath();

        // Check bound Minecraft tags first (authoritative when running on a ServerLevel).
        ToolKind kind = ToolKind.HAND;
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) kind = ToolKind.PICKAXE;
        else if (state.is(BlockTags.MINEABLE_WITH_AXE)) kind = ToolKind.AXE;
        else if (state.is(BlockTags.MINEABLE_WITH_SHOVEL)) kind = ToolKind.SHOVEL;
        else if (state.is(BlockTags.MINEABLE_WITH_HOE)) kind = ToolKind.HOE;

        int tier = 0;
        if (state.is(BlockTags.NEEDS_DIAMOND_TOOL)) tier = 4;
        else if (state.is(BlockTags.NEEDS_IRON_TOOL)) tier = 3;
        else if (state.is(BlockTags.NEEDS_STONE_TOOL)) tier = 2;
        else if (state.requiresCorrectToolForDrops() && kind == ToolKind.PICKAXE) tier = 1;

        // Offline / fallback classification when BlockTags are unbound (e.g. in unit tests).
        if (kind == ToolKind.HAND) kind = inferKind(block, path);
        if (tier == 0) tier = inferMinTier(block, path, state.requiresCorrectToolForDrops());

        if (kind == ToolKind.HAND && tier > 0) kind = ToolKind.PICKAXE;
        Item minTool = tier > 0 ? minimumPickaxeForTier(tier)
            : (kind == ToolKind.SHEARS ? Items.SHEARS : null);
        return new ToolInfo(kind, tier, minTool);
    }

    private static ToolKind inferKind(Block block, String path) {
        if (block == Blocks.COBWEB || path.endsWith("_wool")) return ToolKind.SHEARS;
        if (Wood.RECIPES.containsKey(block) || Wood.RECIPES.containsValue(block.asItem())
                || path.endsWith("_log") || path.endsWith("_stem") || path.endsWith("_wood")
                || path.endsWith("_planks") || path.endsWith("_fence") || path.endsWith("_door")
                || path.endsWith("_trapdoor") || path.equals("chest") || path.equals("trapped_chest")
                || path.equals("barrel") || path.equals("crafting_table") || path.equals("bookshelf")
                || block == Blocks.PUMPKIN || block == Blocks.MELON || block == Blocks.BAMBOO) {
            return ToolKind.AXE;
        }
        if (block == Blocks.DIRT || block == Blocks.GRASS_BLOCK || block == Blocks.COARSE_DIRT
                || block == Blocks.ROOTED_DIRT || block == Blocks.PODZOL || block == Blocks.MYCELIUM
                || block == Blocks.MUD || block == Blocks.SAND || block == Blocks.RED_SAND
                || block == Blocks.GRAVEL || block == Blocks.CLAY || block == Blocks.SOUL_SAND
                || block == Blocks.SOUL_SOIL || block == Blocks.SNOW_BLOCK || block == Blocks.SNOW
                || path.endsWith("_concrete_powder")) {
            return ToolKind.SHOVEL;
        }
        if (path.endsWith("_leaves") || block == Blocks.HAY_BLOCK || block == Blocks.MOSS_BLOCK
                || block == Blocks.SPONGE || block == Blocks.WET_SPONGE || block == Blocks.SCULK
                || block == Blocks.TARGET || block == Blocks.NETHER_WART_BLOCK || block == Blocks.WARPED_WART_BLOCK) {
            return ToolKind.HOE;
        }
        if (path.endsWith("_ore") || path.contains("stone") || path.contains("deepslate")
                || path.contains("granite") || path.contains("diorite") || path.contains("andesite")
                || path.contains("tuff") || path.contains("basalt") || path.contains("brick")
                || path.contains("terracotta") || path.contains("concrete") || path.contains("prismarine")
                || path.contains("obsidian") || path.contains("quartz") || path.contains("copper")
                || path.contains("iron") || path.contains("gold") || path.contains("diamond")
                || path.contains("emerald") || path.contains("lapis") || path.contains("coal")
                || block == Blocks.NETHERRACK || block == Blocks.ANCIENT_DEBRIS || block == Blocks.FURNACE
                || block == Blocks.BLAST_FURNACE || block == Blocks.SMOKER || block == Blocks.ANVIL
                || block == Blocks.ICE || block == Blocks.PACKED_ICE || block == Blocks.BLUE_ICE) {
            return ToolKind.PICKAXE;
        }
        return ToolKind.HAND;
    }

    private static int inferMinTier(Block block, String path, boolean requiresTool) {
        if (block == Blocks.OBSIDIAN || block == Blocks.CRYING_OBSIDIAN
                || block == Blocks.ANCIENT_DEBRIS || block == Blocks.RESPAWN_ANCHOR
                || block == Blocks.NETHERITE_BLOCK) {
            return 4;
        }
        if (block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE || block == Blocks.RAW_GOLD_BLOCK || block == Blocks.GOLD_BLOCK
                || block == Blocks.REDSTONE_ORE || block == Blocks.DEEPSLATE_REDSTONE_ORE
                || block == Blocks.EMERALD_ORE || block == Blocks.DEEPSLATE_EMERALD_ORE || block == Blocks.EMERALD_BLOCK
                || block == Blocks.DIAMOND_ORE || block == Blocks.DEEPSLATE_DIAMOND_ORE || block == Blocks.DIAMOND_BLOCK) {
            return 3;
        }
        if (block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE || block == Blocks.RAW_IRON_BLOCK || block == Blocks.IRON_BLOCK
                || block == Blocks.COPPER_ORE || block == Blocks.DEEPSLATE_COPPER_ORE || block == Blocks.RAW_COPPER_BLOCK
                || path.contains("copper_block") || block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE || block == Blocks.LAPIS_BLOCK) {
            return 2;
        }
        if (requiresTool || block == Blocks.STONE || block == Blocks.COBBLESTONE || block == Blocks.MOSSY_COBBLESTONE
                || block == Blocks.DEEPSLATE || block == Blocks.COBBLED_DEEPSLATE
                || block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE
                || block == Blocks.NETHER_GOLD_ORE || block == Blocks.NETHER_QUARTZ_ORE
                || block == Blocks.NETHERRACK || block == Blocks.ANDESITE || block == Blocks.GRANITE
                || block == Blocks.DIORITE || block == Blocks.TUFF || block == Blocks.BASALT
                || block == Blocks.BLACKSTONE || block == Blocks.SANDSTONE || block == Blocks.RED_SANDSTONE
                || block == Blocks.FURNACE || block == Blocks.BLAST_FURNACE || block == Blocks.SMOKER
                || path.endsWith("_terracotta") || path.endsWith("_concrete") || path.endsWith("bricks")) {
            return 1;
        }
        return 0;
    }

    static boolean canHarvest(Item tool, BlockState state) {
        ToolInfo info = inspect(state);
        if (info.minTier() == 0) return true;
        return pickaxeTier(tool) >= info.minTier();
    }

    /**
     * Picks the best tool slot from {@code bag} for mining {@code state}, or -1 for bare hand.
     */
    static int bestSlot(SimpleContainer bag, BlockState state) {
        ToolInfo info = inspect(state);
        int bestSlot = -1;
        int bestScore = 0;

        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack stack = bag.getItem(i);
            if (stack.isEmpty()) continue;
            Item item = stack.getItem();
            ToolKind k = toolKind(item);
            if (k == ToolKind.HAND) continue;

            boolean harvests = canHarvest(item, state);
            if (!harvests && info.minTier() > 0) continue;

            int score = 0;
            if (harvests) score += 1000;
            if (k == info.kind()) {
                score += 500 + toolTier(item) * 20;
                if (item == Items.GOLDEN_PICKAXE || item == Items.GOLDEN_AXE
                        || item == Items.GOLDEN_SHOVEL || item == Items.GOLDEN_HOE) {
                    score += 35; // Gold mines faster within its tier.
                }
            } else if (info.minTier() > 0 && k == ToolKind.PICKAXE) {
                score += 400 + toolTier(item) * 20;
            } else {
                // Avoid wasting an unrelated tool's durability when bare hand works equally well.
                continue;
            }
            score+=Math.round(100*miningSpeed(stack,state));
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    static Item requiredToolForBlocks(SimpleContainer bag, Collection<Block> blocks) {
        int highestTier = 0;
        for (Block b : blocks) {
            highestTier = Math.max(highestTier, inspect(b.defaultBlockState()).minTier());
        }
        if (highestTier <= 0) return null;
        if (maxPickaxeTier(bag) >= highestTier) return null;
        return minimumPickaxeForTier(highestTier);
    }

    static float miningSpeed(ItemStack tool,BlockState state) {
        float speed=tool.isEmpty()?1:tool.getDestroySpeed(state);
        if(speed>1) {
            for(var e:tool.getEnchantments().entrySet()) {
                if(e.getKey().is(net.minecraft.world.item.enchantment.Enchantments.EFFICIENCY)) {
                    float n=e.getIntValue();
                    speed+=n*n+1;
                }
            }
        }
        return speed;
    }

    // Base player break time on land. The slow frame still owns the final drop and permission checks.
    static int breakSteps(ItemStack tool,BlockState state,float hardness) {
        float speed=Math.max(.01f,miningSpeed(tool,state));
        return Math.max(1,(int)Math.ceil(hardness*(canHarvest(tool.getItem(),state)?30:100)/speed));
    }

    static void mined(SimpleContainer bag,int slot,net.minecraft.world.entity.npc.villager.Villager kai,
                      BlockState state,net.minecraft.core.BlockPos pos) {
        if(slot<0 || !(kai.level() instanceof net.minecraft.server.level.ServerLevel level)) return;
        var stack=bag.getItem(slot);
        if(stack.isEmpty()) return;
        HandVisual.show(kai,stack.getItem());
        var tool=stack.get(net.minecraft.core.component.DataComponents.TOOL);
        if(tool==null || tool.damagePerBlock()<=0 || state.getDestroySpeed(level,pos)==0) return;
        stack.hurtAndBreak(tool.damagePerBlock(),level,null,
            item->kai.onEquippedItemBroken(item,net.minecraft.world.entity.EquipmentSlot.MAINHAND));
        if(stack.isEmpty()) bag.setItem(slot,ItemStack.EMPTY);
        else bag.setChanged();
    }

    static String summarizeBagTools(SimpleContainer bag) {
        var found = new LinkedHashSet<String>();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && toolKind(s.getItem()) != ToolKind.HAND) {
                found.add(s.getItem().getName(s).getString());
            }
        }
        return found.isEmpty() ? "none" : String.join(", ", found);
    }

    static String describe(Block block) {
        ToolInfo info = inspect(block.defaultBlockState());
        String blockName = block.getName().getString();
        if (info.minTier() > 0) {
            String minName = info.minTool().getName(new ItemStack(info.minTool())).getString();
            return blockName + " requires at least a " + minName + " to drop items (hand breaks it with no drops).";
        }
        if (info.kind() == ToolKind.SHEARS) {
            return blockName + " works best with Shears" + (block == Blocks.COBWEB ? " or a Sword." : " to collect the block directly.");
        }
        if (info.kind() == ToolKind.HAND) {
            return blockName + " can be broken by hand.";
        }
        return blockName + " can be mined by hand, and a " + info.kind().display + " mines it faster.";
    }
}
