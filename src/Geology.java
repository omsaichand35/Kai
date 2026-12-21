package companion;

import java.util.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Encodes Minecraft ore generation depths, optimal branch-mining Y-targets,
 * and geology hints so Kai and NIM understand vertical terrain and deep mining.
 */
final class Geology {
    record OreProfile(String label, int optimalY, int minY, int maxY, String dimension, boolean branchMineable, String advice) {}

    private static final OreProfile COAL = new OreProfile(
        "Coal Ore", 48, 0, 320, "minecraft:overworld", true,
        "Spawns heavily from Y=0 to mountain peaks (common around Y=48 and surface hillsides); rarely below Y=0.");
    private static final OreProfile COPPER = new OreProfile(
        "Copper Ore", 48, -16, 112, "minecraft:overworld", true,
        "Best around Y=48 (especially dripstone caves) between Y=-16 and Y=112.");
    private static final OreProfile IRON = new OreProfile(
        "Iron Ore", 16, -64, 320, "minecraft:overworld", true,
        "Strong underground band around Y=16 (also spawns high in tall mountains above Y=80).");
    private static final OreProfile GOLD = new OreProfile(
        "Gold Ore", -16, -64, 32, "minecraft:overworld", true,
        "Overworld gold peaks around Y=-16 (Deepslate Gold below Y=0; Badlands go higher).");
    private static final OreProfile REDSTONE = new OreProfile(
        "Redstone Ore", -58, -64, 15, "minecraft:overworld", true,
        "Concentrates deep in deepslate around Y=-58 to Y=-54.");
    private static final OreProfile LAPIS = new OreProfile(
        "Lapis Lazuli Ore", 0, -64, 64, "minecraft:overworld", true,
        "Most frequent around Y=0 between Deepslate and upper stone.");
    private static final OreProfile DIAMOND = new OreProfile(
        "Diamond Ore", -58, -64, 16, "minecraft:overworld", true,
        "Peaks deep in deepslate near bedrock around Y=-58 to Y=-53 (requires Iron Pickaxe+).");
    private static final OreProfile EMERALD = new OreProfile(
        "Emerald Ore", 128, -16, 320, "minecraft:overworld", false,
        "Only generates in mountainous biomes (higher peaks like Y=128+ give the best odds).");
    private static final OreProfile NETHER_GOLD = new OreProfile(
        "Nether Gold Ore", 15, 10, 117, "minecraft:the_nether", true,
        "Spawns throughout Netherrack from Y=10 to Y=117.");
    private static final OreProfile QUARTZ = new OreProfile(
        "Nether Quartz Ore", 64, 10, 117, "minecraft:the_nether", true,
        "Spawns widely throughout the Nether from Y=10 to Y=117.");
    private static final OreProfile ANCIENT_DEBRIS = new OreProfile(
        "Ancient Debris", 15, 8, 119, "minecraft:the_nether", true,
        "Peaks at Y=15 in the Nether (requires Diamond Pickaxe+).");

    static final String OVERWORLD_TARGETS = "coal:48,copper:48,iron:16,lapis:0,gold:-16,redstone:-58,diamond:-58,emerald:128(mountains)";
    static final String NETHER_TARGETS = "ancient_debris:15,quartz:64,nether_gold:15";

    static String targetsSummary(String dimension) {
        return "minecraft:the_nether".equals(dimension) ? NETHER_TARGETS : OVERWORLD_TARGETS;
    }

    static OreProfile profileFor(Block block) {
        if (block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE) return COAL;
        if (block == Blocks.COPPER_ORE || block == Blocks.DEEPSLATE_COPPER_ORE) return COPPER;
        if (block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE) return IRON;
        if (block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE) return GOLD;
        if (block == Blocks.REDSTONE_ORE || block == Blocks.DEEPSLATE_REDSTONE_ORE) return REDSTONE;
        if (block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE) return LAPIS;
        if (block == Blocks.DIAMOND_ORE || block == Blocks.DEEPSLATE_DIAMOND_ORE) return DIAMOND;
        if (block == Blocks.EMERALD_ORE || block == Blocks.DEEPSLATE_EMERALD_ORE) return EMERALD;
        if (block == Blocks.NETHER_GOLD_ORE) return NETHER_GOLD;
        if (block == Blocks.NETHER_QUARTZ_ORE) return QUARTZ;
        if (block == Blocks.ANCIENT_DEBRIS) return ANCIENT_DEBRIS;
        return null;
    }

    static OreProfile profileFor(Collection<Block> blocks, String dimension) {
        if (blocks == null || blocks.isEmpty()) return null;
        OreProfile fallback = null;
        for (Block b : blocks) {
            OreProfile p = profileFor(b);
            if (p == null) continue;
            if (dimension == null || p.dimension().equals(dimension)) return p;
            if (fallback == null) fallback = p;
        }
        return fallback;
    }

    static boolean supportsBranchMining(BlockQuery query, String dimension) {
        if (query == null || query.isEmpty() || query.exposedOnly) return false;
        OreProfile p = profileFor(query.blocks, dimension);
        return p != null && p.branchMineable() && (dimension == null || p.dimension().equals(dimension));
    }

    static int clampTargetY(OreProfile profile, int minBuildY, int maxBuildY) {
        int safeLow = minBuildY + 6;
        int safeHigh = maxBuildY - 6;
        return Math.max(safeLow, Math.min(safeHigh, profile.optimalY()));
    }

    static String answerDepthQuestion(String text) {
        if (text == null) return null;
        String lower = text.toLowerCase(Locale.ROOT);
        if (!(lower.contains("y level") || lower.contains("y-level") || lower.contains("how deep")
                || lower.contains("what depth") || lower.contains("what height")
                || lower.contains("spawn") || lower.contains("best y") || lower.contains("best level"))) {
            return null;
        }
        if (lower.contains("diamond")) return DIAMOND.label() + ": best around Y=" + DIAMOND.optimalY() + ". " + DIAMOND.advice();
        if (lower.contains("iron")) return IRON.label() + ": best around Y=" + IRON.optimalY() + ". " + IRON.advice();
        if (lower.contains("coal")) return COAL.label() + ": best around Y=" + COAL.optimalY() + ". " + COAL.advice();
        if (lower.contains("gold")) return GOLD.label() + ": best around Y=" + GOLD.optimalY() + ". " + GOLD.advice();
        if (lower.contains("copper")) return COPPER.label() + ": best around Y=" + COPPER.optimalY() + ". " + COPPER.advice();
        if (lower.contains("redstone")) return REDSTONE.label() + ": best around Y=" + REDSTONE.optimalY() + ". " + REDSTONE.advice();
        if (lower.contains("lapis")) return LAPIS.label() + ": best around Y=" + LAPIS.optimalY() + ". " + LAPIS.advice();
        if (lower.contains("emerald")) return EMERALD.label() + ": " + EMERALD.advice();
        if (lower.contains("debris") || lower.contains("netherite")) return ANCIENT_DEBRIS.label() + ": best around Y=" + ANCIENT_DEBRIS.optimalY() + ". " + ANCIENT_DEBRIS.advice();
        if (lower.contains("quartz")) return QUARTZ.label() + ": " + QUARTZ.advice();
        return null;
    }
}
