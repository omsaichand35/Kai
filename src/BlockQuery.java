package companion;

import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Resolves free-form block queries (names, registry IDs, tags, or material groups)
 * into fast {@link Block} and {@link BlockState} predicates.
 */
final class BlockQuery {
    final String label;
    final Set<Block> blocks;
    final boolean exposedOnly;
    private final TagKey<Block> tag;

    private BlockQuery(String label, Set<Block> blocks, boolean exposedOnly, TagKey<Block> tag) {
        this.label = label;
        this.blocks = Set.copyOf(blocks);
        this.exposedOnly = exposedOnly;
        this.tag = tag;
    }

    boolean matches(Block block) {
        return blocks.contains(block);
    }

    boolean matchesState(BlockState state) {
        if (blocks.contains(state.getBlock())) return true;
        return tag != null && state.is(tag);
    }

    Predicate<BlockState> statePredicate() {
        return this::matchesState;
    }

    boolean isEmpty() {
        return blocks.isEmpty() && tag == null;
    }

    static BlockQuery ofBlocks(String label, Collection<Block> blocks, boolean exposedOnly) {
        return new BlockQuery(label, Set.copyOf(blocks), exposedOnly, null);
    }

    static BlockQuery parse(String raw) {
        if (raw == null || raw.isBlank()) return new BlockQuery("", Set.of(), false, null);
        String text = raw.toLowerCase(Locale.ROOT).trim().replaceAll("[,!?]+", " ").replaceAll("\\s+", " ");
        boolean exposedOnly = false;
        if (text.startsWith("exposed ")) {
            exposedOnly = true;
            text = text.substring("exposed ".length()).trim();
        } else if (text.startsWith("surface ")) {
            exposedOnly = true;
            text = text.substring("surface ".length()).trim();
        }
        text = text.replaceFirst("^(?:some|any|nearest|closest|nearby|a|an|the)\\s+", "").trim();
        if (text.isEmpty()) return new BlockQuery("", Set.of(), exposedOnly, null);

        if (text.startsWith("#")) {
            String tagName = text.substring(1).trim().replace(' ', '_');
            Identifier id = Identifier.tryParse(tagName.contains(":") ? tagName : "minecraft:" + tagName);
            if (id != null) {
                TagKey<Block> tagKey = TagKey.create(BuiltInRegistries.BLOCK.key(), id);
                Set<Block> tagBlocks = new LinkedHashSet<>();
                for (var holder : BuiltInRegistries.BLOCK.getTagOrEmpty(tagKey)) tagBlocks.add(holder.value());
                return new BlockQuery("#" + id.getPath(), tagBlocks, exposedOnly, tagKey);
            }
        }

        String normalized = text.replace(' ', '_');
        Set<Block> family = resolveFamily(text, normalized);
        if (!family.isEmpty()) {
            return new BlockQuery(pretty(text), family, exposedOnly, null);
        }

        Block exact = findExactBlock(text, normalized);
        if (exact != null) {
            return new BlockQuery(exact.getName().getString(), Set.of(exact), exposedOnly, null);
        }

        String singular = singularize(text);
        if (!singular.equals(text)) {
            String singularNorm = singular.replace(' ', '_');
            Set<Block> singularFamily = resolveFamily(singular, singularNorm);
            if (!singularFamily.isEmpty()) {
                return new BlockQuery(pretty(singular), singularFamily, exposedOnly, null);
            }
            Block singularExact = findExactBlock(singular, singularNorm);
            if (singularExact != null) {
                return new BlockQuery(singularExact.getName().getString(), Set.of(singularExact), exposedOnly, null);
            }
        }

        Set<Block> fuzzy = findByTokens(text);
        if (!fuzzy.isEmpty()) {
            String label = fuzzy.size() == 1 ? fuzzy.iterator().next().getName().getString() : pretty(text);
            return new BlockQuery(label, fuzzy, exposedOnly, null);
        }

        return new BlockQuery(text, Set.of(), exposedOnly, null);
    }

    private static Block findExactBlock(String text, String normalized) {
        Identifier id = Identifier.tryParse(normalized.contains(":") ? normalized : "minecraft:" + normalized);
        if (id != null && BuiltInRegistries.BLOCK.containsKey(id)) {
            return BuiltInRegistries.BLOCK.getValue(id);
        }
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block.getName().getString().toLowerCase(Locale.ROOT).equals(text)) {
                return block;
            }
        }
        return null;
    }

    private static Set<Block> resolveFamily(String text, String normalized) {
        Set<Block> matches = new LinkedHashSet<>();
        switch (normalized) {
            case "wood", "log", "logs", "tree", "trees", "timber" -> {
                for (Block b : BuiltInRegistries.BLOCK) {
                    String path = BuiltInRegistries.BLOCK.getKey(b).getPath();
                    if ((path.endsWith("_log") || path.endsWith("_stem")) && !path.startsWith("stripped_")
                            && b != Blocks.MUSHROOM_STEM && b != Blocks.ATTACHED_PUMPKIN_STEM
                            && b != Blocks.ATTACHED_MELON_STEM && b != Blocks.PUMPKIN_STEM
                            && b != Blocks.MELON_STEM && b != Blocks.BIG_DRIPLEAF_STEM) {
                        matches.add(b);
                    }
                }
            }
            case "plank", "planks", "wooden_planks" -> collectSuffix(matches, "_planks");
            case "leaf", "leaves" -> collectSuffix(matches, "_leaves");
            case "ore", "ores" -> {
                collectSuffix(matches, "_ore");
                matches.add(Blocks.ANCIENT_DEBRIS);
            }
            case "iron", "iron_ore" -> addExisting(matches, "iron_ore", "deepslate_iron_ore");
            case "coal", "coal_ore" -> addExisting(matches, "coal_ore", "deepslate_coal_ore");
            case "copper", "copper_ore" -> addExisting(matches, "copper_ore", "deepslate_copper_ore");
            case "gold", "gold_ore" -> addExisting(matches, "gold_ore", "deepslate_gold_ore", "nether_gold_ore");
            case "diamond", "diamonds", "diamond_ore" -> addExisting(matches, "diamond_ore", "deepslate_diamond_ore");
            case "emerald", "emeralds", "emerald_ore" -> addExisting(matches, "emerald_ore", "deepslate_emerald_ore");
            case "lapis", "lapis_ore", "lapis_lazuli" -> addExisting(matches, "lapis_ore", "deepslate_lapis_ore");
            case "redstone", "redstone_ore" -> addExisting(matches, "redstone_ore", "deepslate_redstone_ore");
            case "quartz", "quartz_ore" -> addExisting(matches, "nether_quartz_ore");
            case "ancient_debris", "netherite" -> matches.add(Blocks.ANCIENT_DEBRIS);
            case "soil", "earth", "any_dirt" ->
                matches.addAll(List.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT, Blocks.PODZOL, Blocks.MUD));
            case "chest", "chests", "loot" -> {
                matches.add(Blocks.CHEST);
                matches.add(Blocks.TRAPPED_CHEST);
                matches.add(Blocks.BARREL);
            }
            case "storage" -> {
                matches.add(Blocks.CHEST);
                matches.add(Blocks.TRAPPED_CHEST);
                matches.add(Blocks.BARREL);
                matches.add(Blocks.ENDER_CHEST);
                collectSuffix(matches, "_shulker_box");
                collectSuffix(matches, "_copper_chest");
                matches.add(Blocks.COPPER_CHEST);
            }
            case "furnace", "furnaces" -> matches.addAll(List.of(Blocks.FURNACE, Blocks.BLAST_FURNACE, Blocks.SMOKER));
            case "table", "workbench", "crafting_table" -> matches.add(Blocks.CRAFTING_TABLE);
            case "bed", "beds" -> collectSuffix(matches, "_bed");
            case "flower", "flowers" -> {
                for (Block b : BuiltInRegistries.BLOCK) {
                    String path = BuiltInRegistries.BLOCK.getKey(b).getPath();
                    if (path.endsWith("_tulip") || List.of("dandelion", "poppy", "blue_orchid", "allium", "azure_bluet",
                            "oxeye_daisy", "cornflower", "lily_of_the_valley", "sunflower", "lilac", "rose_bush", "peony",
                            "torchflower", "open_eyeblossom", "closed_eyeblossom", "wildflowers", "pink_petals").contains(path)) {
                        matches.add(b);
                    }
                }
            }
            default -> {
                if (text.endsWith(" ore")) {
                    String base = text.substring(0, text.length() - 4).trim().replace(' ', '_');
                    addExisting(matches, base + "_ore", "deepslate_" + base + "_ore", "nether_" + base + "_ore");
                } else if (text.endsWith(" tree") || text.endsWith(" trees")
                        || (!rawColon(text) && text.endsWith(" wood"))) {
                    String base = text.replaceFirst("\\s+(?:trees?|wood)$", "").trim().replace(' ', '_');
                    if (!base.isEmpty()) addExisting(matches, base + "_log", base + "_stem");
                }
            }
        }
        return matches;
    }

    private static void collectSuffix(Set<Block> target, String suffix) {
        for (Block b : BuiltInRegistries.BLOCK) {
            if (BuiltInRegistries.BLOCK.getKey(b).getPath().endsWith(suffix)) {
                target.add(b);
            }
        }
    }

    private static void addExisting(Set<Block> target, String... paths) {
        for (String path : paths) {
            Identifier id = Identifier.withDefaultNamespace(path);
            if (BuiltInRegistries.BLOCK.containsKey(id)) {
                target.add(BuiltInRegistries.BLOCK.getValue(id));
            }
        }
    }

    private static Set<Block> findByTokens(String text) {
        String[] rawTokens = text.split("\\s+");
        List<String> tokens = new ArrayList<>();
        for (String tok : rawTokens) {
            if (!tok.isEmpty()) tokens.add(singularize(tok));
        }
        if (tokens.isEmpty()) return Set.of();

        boolean allowAir = tokens.contains("air");
        Set<Block> out = new LinkedHashSet<>();
        for (Block b : BuiltInRegistries.BLOCK) {
            if (!allowAir && (b == Blocks.AIR || b == Blocks.CAVE_AIR || b == Blocks.VOID_AIR)) continue;
            String path = BuiltInRegistries.BLOCK.getKey(b).getPath();
            String name = b.getName().getString().toLowerCase(Locale.ROOT);
            boolean allMatch = true;
            for (String tok : tokens) {
                if (!path.contains(tok) && !name.contains(tok)) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) {
                out.add(b);
                if (out.size() >= 24) break;
            }
        }
        return out;
    }

    private static String singularize(String s) {
        if (s.length() > 3 && s.endsWith("es") && !s.endsWith("leaves") && !s.endsWith("vines") && !s.endsWith("tiles")) {
            if (s.endsWith("ches") || s.endsWith("shes") || s.endsWith("sses") || s.endsWith("xes")) {
                return s.substring(0, s.length() - 2);
            }
        }
        if (s.length() > 3 && s.endsWith("s") && !s.endsWith("ss") && !s.endsWith("us")
                && !s.endsWith("grass") && !s.endsWith("moss") && !s.endsWith("glass")
                && !s.endsWith("planks") && !s.endsWith("leaves") && !s.endsWith("bricks")
                && !s.endsWith("stairs") && !s.endsWith("debris") && !s.endsWith("lapis")
                && !s.endsWith("cactus") && !s.endsWith("quartz")) {
            return s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static boolean rawColon(String text) {
        return text.indexOf(':') >= 0;
    }

    private static String pretty(String s) {
        return s.replace('_', ' ');
    }
}
