package companion;

import java.util.*;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.item.crafting.display.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Backward-chaining multi-stage goal planner over Minecraft's recipe graph.
 * Computes raw block gathering tasks and ordered craft/smelt steps (including
 * Crafting Tables, Furnaces, and fuel) while accounting for bag supplies and surpluses.
 */
final class Planner {
    enum Station { INVENTORY, CRAFTING_TABLE, FURNACE }

    record IngredientGroup(int count, Set<Item> options) {}

    record RecipeRule(Item output, int outputCount, Station station, List<IngredientGroup> inputs, boolean anyLog) {
        RecipeRule(Item output, int outputCount, Station station, List<IngredientGroup> inputs) {
            this(output, outputCount, station, inputs, false);
        }
    }

    record CraftStep(RecipeRule recipe, int times, Item output, int totalOutput) {}

    record GatherTask(String label, Set<Block> blocks, Item expectedDrop, int needed, boolean anyLog) {}

    record Plan(
        boolean possible,
        String failureReason,
        Item target,
        int targetCount,
        List<GatherTask> gatherTasks,
        List<CraftStep> steps,
        boolean needsTable,
        boolean needsFurnace
    ) {
        String describe() {
            if (!possible) return failureReason;
            var parts = new ArrayList<String>();
            if (target == null) {
                var seenNames = new LinkedHashSet<String>();
                for (var s : steps) {
                    String name = s.recipe().anyLog() ? "Planks" : s.output().getName(new ItemStack(s.output())).getString();
                    if (seenNames.add(name)) parts.add("craft " + name);
                }
                if (!gatherTasks.isEmpty()) {
                    var last = gatherTasks.getLast();
                    parts.add("mine " + last.needed() + " " + last.label());
                }
                return String.join(" -> ", parts);
            }
            for (var g : gatherTasks) {
                parts.add("gather " + g.needed() + " " + g.label());
            }
            var seenNames = new LinkedHashSet<String>();
            for (var s : steps) {
                String name = s.recipe().anyLog() ? "Planks" : s.output().getName(new ItemStack(s.output())).getString();
                if (seenNames.add(name)) parts.add("craft " + name);
            }
            return String.join(" -> ", parts);
        }
    }

    record RawSource(String label, Set<Block> blocks, int expectedPerBlock, boolean anyLog) {}

    private final Map<Item, List<RecipeRule>> byOutput = new HashMap<>();
    private final Map<Item, RawSource> rawSources = new HashMap<>();

    private Planner() {
        registerDefaultRawSources();
    }

    static Planner fromLevel(ServerLevel level) {
        Planner planner = new Planner();
        ContextMap ctx = SlotDisplayContext.fromLevel(level);
        for (RecipeHolder<?> holder : level.recipeAccess().getRecipes()) {
            Recipe<?> recipe = holder.value();
            if (recipe.isSpecial()) continue;
            if (recipe instanceof CraftingRecipe cr) {
                for (RecipeDisplay display : cr.display()) {
                    if (display instanceof ShapedCraftingRecipeDisplay sd) {
                        ItemStack out = sd.result().resolveForFirstStack(ctx);
                        if (out.isEmpty()) continue;
                        Station st = (sd.width() <= 2 && sd.height() <= 2) ? Station.INVENTORY : Station.CRAFTING_TABLE;
                        List<IngredientGroup> groups = groupIngredients(cr.placementInfo().ingredients());
                        if (!groups.isEmpty()) {
                            boolean anyLog = isSingleLogToPlanks(out.getItem(), groups);
                            planner.addRule(new RecipeRule(out.getItem(), out.getCount(), st, groups, anyLog));
                        }
                        break;
                    } else if (display instanceof ShapelessCraftingRecipeDisplay sld) {
                        ItemStack out = sld.result().resolveForFirstStack(ctx);
                        if (out.isEmpty()) continue;
                        List<Ingredient> ings = cr.placementInfo().ingredients();
                        Station st = ings.size() <= 4 ? Station.INVENTORY : Station.CRAFTING_TABLE;
                        List<IngredientGroup> groups = groupIngredients(ings);
                        if (!groups.isEmpty()) {
                            boolean anyLog = isSingleLogToPlanks(out.getItem(), groups);
                            planner.addRule(new RecipeRule(out.getItem(), out.getCount(), st, groups, anyLog));
                        }
                        break;
                    }
                }
            } else if (recipe instanceof AbstractCookingRecipe acr && acr.getType() == RecipeType.SMELTING) {
                for (RecipeDisplay display : acr.display()) {
                    if (display instanceof FurnaceRecipeDisplay fd) {
                        ItemStack out = fd.result().resolveForFirstStack(ctx);
                        if (out.isEmpty()) continue;
                        List<IngredientGroup> groups = groupIngredients(List.of(acr.input()));
                        if (!groups.isEmpty()) {
                            planner.addRule(new RecipeRule(out.getItem(), out.getCount(), Station.FURNACE, groups, false));
                        }
                        break;
                    }
                }
            }
        }
        return planner;
    }

    /**
     * Lightweight offline recipe set for unit testing when no RecipeManager is loaded.
     */
    static Planner forTests() {
        Planner p = new Planner();
        Set<Item> allLogs = Wood.RECIPES.keySet().stream().map(Block::asItem).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Item> allPlanks = Set.copyOf(Wood.RECIPES.values());

        for (var e : Wood.RECIPES.entrySet()) {
            p.addRule(new RecipeRule(e.getValue(), 4, Station.INVENTORY,
                List.of(new IngredientGroup(1, Set.of(e.getKey().asItem()))), true));
        }
        p.addRule(new RecipeRule(Items.STICK, 4, Station.INVENTORY,
            List.of(new IngredientGroup(2, allPlanks))));
        p.addRule(new RecipeRule(Items.CRAFTING_TABLE, 1, Station.INVENTORY,
            List.of(new IngredientGroup(4, allPlanks))));
        p.addRule(new RecipeRule(Items.CHEST, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(8, allPlanks))));
        p.addRule(new RecipeRule(Items.WOODEN_PICKAXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, allPlanks), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.WOODEN_AXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, allPlanks), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.WOODEN_SWORD, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(2, allPlanks), new IngredientGroup(1, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.WOODEN_SHOVEL, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(1, allPlanks), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.STONE_PICKAXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, Set.of(Items.COBBLESTONE)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.STONE_AXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, Set.of(Items.COBBLESTONE)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.STONE_SWORD, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(2, Set.of(Items.COBBLESTONE)), new IngredientGroup(1, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.STONE_SHOVEL, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(1, Set.of(Items.COBBLESTONE)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.COPPER_PICKAXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, Set.of(Items.COPPER_INGOT)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.COPPER_AXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, Set.of(Items.COPPER_INGOT)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.COPPER_SWORD, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(2, Set.of(Items.COPPER_INGOT)), new IngredientGroup(1, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.COPPER_SHOVEL, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(1, Set.of(Items.COPPER_INGOT)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.IRON_PICKAXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, Set.of(Items.IRON_INGOT)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.IRON_AXE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, Set.of(Items.IRON_INGOT)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.IRON_SWORD, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(2, Set.of(Items.IRON_INGOT)), new IngredientGroup(1, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.IRON_SHOVEL, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(1, Set.of(Items.IRON_INGOT)), new IngredientGroup(2, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.SHIELD, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(6, allPlanks), new IngredientGroup(1, Set.of(Items.IRON_INGOT)))));
        p.addRule(new RecipeRule(Items.BOW, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(3, Set.of(Items.STICK)), new IngredientGroup(3, Set.of(Items.STRING)))));
        p.addRule(new RecipeRule(Items.ARROW, 4, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(1, Set.of(Items.FLINT)), new IngredientGroup(1, Set.of(Items.STICK)),
                new IngredientGroup(1, Set.of(Items.FEATHER)))));
        p.addRule(new RecipeRule(Items.LEATHER_HELMET, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(5, Set.of(Items.LEATHER)))));
        p.addRule(new RecipeRule(Items.LEATHER_CHESTPLATE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(8, Set.of(Items.LEATHER)))));
        p.addRule(new RecipeRule(Items.LEATHER_LEGGINGS, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(7, Set.of(Items.LEATHER)))));
        p.addRule(new RecipeRule(Items.LEATHER_BOOTS, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(4, Set.of(Items.LEATHER)))));
        p.addRule(new RecipeRule(Items.COPPER_HELMET, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(5, Set.of(Items.COPPER_INGOT)))));
        p.addRule(new RecipeRule(Items.COPPER_CHESTPLATE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(8, Set.of(Items.COPPER_INGOT)))));
        p.addRule(new RecipeRule(Items.COPPER_LEGGINGS, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(7, Set.of(Items.COPPER_INGOT)))));
        p.addRule(new RecipeRule(Items.COPPER_BOOTS, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(4, Set.of(Items.COPPER_INGOT)))));
        p.addRule(new RecipeRule(Items.IRON_HELMET, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(5, Set.of(Items.IRON_INGOT)))));
        p.addRule(new RecipeRule(Items.IRON_CHESTPLATE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(8, Set.of(Items.IRON_INGOT)))));
        p.addRule(new RecipeRule(Items.IRON_LEGGINGS, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(7, Set.of(Items.IRON_INGOT)))));
        p.addRule(new RecipeRule(Items.IRON_BOOTS, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(4, Set.of(Items.IRON_INGOT)))));
        p.addRule(new RecipeRule(Items.FURNACE, 1, Station.CRAFTING_TABLE,
            List.of(new IngredientGroup(8, Set.of(Items.COBBLESTONE)))));
        p.addRule(new RecipeRule(Items.TORCH, 4, Station.INVENTORY,
            List.of(new IngredientGroup(1, Set.of(Items.COAL, Items.CHARCOAL)), new IngredientGroup(1, Set.of(Items.STICK)))));
        p.addRule(new RecipeRule(Items.IRON_INGOT, 1, Station.FURNACE,
            List.of(new IngredientGroup(1, Set.of(Items.RAW_IRON)))));
        p.addRule(new RecipeRule(Items.CHARCOAL, 1, Station.FURNACE,
            List.of(new IngredientGroup(1, allLogs))));
        p.addRule(new RecipeRule(Items.GLASS, 1, Station.FURNACE,
            List.of(new IngredientGroup(1, Set.of(Items.SAND, Items.RED_SAND)))));
        return p;
    }

    void addRule(RecipeRule rule) {
        byOutput.computeIfAbsent(rule.output(), k -> new ArrayList<>()).add(rule);
    }

    boolean hasRawSource(Item item) { return rawSources.containsKey(item); }

    Item resourceDrop(Set<Block> blocks) {
        // Ore queries name the source block, but Kai carries the mined drop.
        if(blocks.isEmpty() || blocks.size()>3 || !blocks.stream().allMatch(b->BuiltInRegistries.BLOCK.getKey(b).getPath().endsWith("_ore"))) return null;
        for(var e:rawSources.entrySet())
            if(!Collections.disjoint(blocks,e.getValue().blocks())) return e.getKey();
        return null;
    }

    boolean hasRecipe(Item item) {
        return byOutput.containsKey(item);
    }

    private void registerDefaultRawSources() {
        for (Block log : Wood.RECIPES.keySet()) {
            rawSources.put(log.asItem(), new RawSource("log(s)", Set.of(log), 1, true));
        }
        rawSources.put(Items.DIRT, new RawSource("dirt", Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK), 1, false));
        rawSources.put(Items.COBBLESTONE, new RawSource("cobblestone/stone", Set.of(Blocks.COBBLESTONE, Blocks.STONE), 1, false));
        rawSources.put(Items.SAND, new RawSource("sand", Set.of(Blocks.SAND), 1, false));
        rawSources.put(Items.RED_SAND, new RawSource("red sand", Set.of(Blocks.RED_SAND), 1, false));
        rawSources.put(Items.GRAVEL, new RawSource("gravel", Set.of(Blocks.GRAVEL), 1, false));
        rawSources.put(Items.CLAY_BALL, new RawSource("clay", Set.of(Blocks.CLAY), 4, false));
        rawSources.put(Items.COAL, new RawSource("coal ore", Set.of(Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE), 1, false));
        rawSources.put(Items.RAW_IRON, new RawSource("iron ore", Set.of(Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE), 1, false));
        rawSources.put(Items.RAW_COPPER, new RawSource("copper ore", Set.of(Blocks.COPPER_ORE, Blocks.DEEPSLATE_COPPER_ORE), 2, false));
        rawSources.put(Items.RAW_GOLD, new RawSource("gold ore", Set.of(Blocks.GOLD_ORE, Blocks.DEEPSLATE_GOLD_ORE), 1, false));
        rawSources.put(Items.REDSTONE, new RawSource("redstone ore", Set.of(Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE), 4, false));
        rawSources.put(Items.LAPIS_LAZULI, new RawSource("lapis ore", Set.of(Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE), 4, false));
        rawSources.put(Items.DIAMOND, new RawSource("diamond ore", Set.of(Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE), 1, false));
        rawSources.put(Items.EMERALD, new RawSource("emerald ore", Set.of(Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE), 1, false));
        rawSources.put(Items.QUARTZ, new RawSource("nether quartz ore", Set.of(Blocks.NETHER_QUARTZ_ORE), 1, false));
        rawSources.put(Items.NETHERRACK, new RawSource("netherrack", Set.of(Blocks.NETHERRACK), 1, false));
        rawSources.put(Items.SUGAR_CANE, new RawSource("sugar cane", Set.of(Blocks.SUGAR_CANE), 1, false));
        rawSources.put(Items.BAMBOO, new RawSource("bamboo", Set.of(Blocks.BAMBOO), 1, false));
        rawSources.put(Items.FLINT, new RawSource("gravel", Set.of(Blocks.GRAVEL), 1, false));
        rawSources.put(Items.OBSIDIAN, new RawSource("obsidian", Set.of(Blocks.OBSIDIAN), 1, false));
        rawSources.put(Items.ANCIENT_DEBRIS, new RawSource("ancient debris", Set.of(Blocks.ANCIENT_DEBRIS), 1, false));
        for (Block b : BuiltInRegistries.BLOCK) {
            String path = BuiltInRegistries.BLOCK.getKey(b).getPath();
            if (path.endsWith("_wool") || path.equals("moss_block") || path.equals("mud")
                    || path.equals("andesite") || path.equals("diorite") || path.equals("granite")
                    || path.equals("sandstone") || path.equals("red_sandstone") || path.equals("snow_block")) {
                rawSources.putIfAbsent(b.asItem(), new RawSource(b.getName().getString().toLowerCase(Locale.ROOT), Set.of(b), 1, false));
            }
        }
    }

    private static boolean isSingleLogToPlanks(Item out, List<IngredientGroup> groups) {
        return Wood.RECIPES.containsValue(out)
            && groups.size() == 1
            && groups.getFirst().count() == 1
            && groups.getFirst().options().stream().anyMatch(i -> i instanceof BlockItem bi && Wood.RECIPES.containsKey(bi.getBlock()));
    }

    private static List<IngredientGroup> groupIngredients(List<Ingredient> ings) {
        Map<Set<Item>, Integer> counts = new LinkedHashMap<>();
        for (Ingredient ing : ings) {
            if (ing.isEmpty()) continue;
            Set<Item> opts = ing.items().map(Holder::value).collect(Collectors.toCollection(LinkedHashSet::new));
            if (opts.isEmpty()) return List.of();
            counts.merge(opts, 1, Integer::sum);
        }
        List<IngredientGroup> groups = new ArrayList<>(counts.size());
        for (var e : counts.entrySet()) {
            groups.add(new IngredientGroup(e.getValue(), Set.copyOf(e.getKey())));
        }
        return groups;
    }

    private static final class SearchState {
        final Map<Item, Integer> bag;
        final Map<Item, Integer> gathers;
        final List<CraftStep> steps;
        boolean hasTable;
        boolean hasFurnace;
        int smeltOps;
        int flexibleLogs;

        SearchState(Map<Item, Integer> bag, Map<Item, Integer> gathers, List<CraftStep> steps,
                    boolean hasTable, boolean hasFurnace, int smeltOps, int flexibleLogs) {
            this.bag = new HashMap<>(bag);
            this.gathers = new LinkedHashMap<>(gathers);
            this.steps = new ArrayList<>(steps);
            this.hasTable = hasTable;
            this.hasFurnace = hasFurnace;
            this.smeltOps = smeltOps;
            this.flexibleLogs = flexibleLogs;
        }

        SearchState copy() {
            return new SearchState(bag, gathers, steps, hasTable, hasFurnace, smeltOps, flexibleLogs);
        }

        int totalGatherBlocks(Map<Item, RawSource> rawSources) {
            int sum = flexibleLogs;
            for (var e : gathers.entrySet()) {
                RawSource src = rawSources.get(e.getKey());
                int per = src == null ? 1 : src.expectedPerBlock();
                sum += (e.getValue() + per - 1) / per;
            }
            return sum;
        }
    }

    Plan solve(SimpleContainer inventory, Item target, int count) {
        return solve(inventory,target,count,false,false);
    }

    Plan solve(SimpleContainer inventory, Item target, int count, boolean nearbyTable, boolean nearbyFurnace) {
        if (target == null || target == Items.AIR || count <= 0) {
            return new Plan(false, "I don't know what item to craft.", target, count, List.of(), List.of(), false, false);
        }
        Map<Item, Integer> initial = new HashMap<>();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack s = inventory.getItem(i);
            if (!s.isEmpty()) initial.merge(s.getItem(), s.getCount(), Integer::sum);
        }
        boolean hasTable = nearbyTable || initial.getOrDefault(Items.CRAFTING_TABLE, 0) > 0;
        boolean hasFurnace = nearbyFurnace || initial.getOrDefault(Items.FURNACE, 0) > 0;

        SearchState root = new SearchState(initial, Map.of(), List.of(), hasTable, hasFurnace, 0, 0);
        SearchState solved = planItem(root, target, count, new HashSet<>(), 0, false);
        if (solved == null) {
            String name = target.getName(new ItemStack(target)).getString();
            return new Plan(false, "I couldn't find a craftable recipe path for " + name + ".", target, count, List.of(), List.of(), false, false);
        }

        // If smelting is required, allocate coal (and ensure at least a Wooden Pickaxe to mine it).
        if (solved.smeltOps > 0) {
            int coalNeeded = (solved.smeltOps + 7) / 8;
            int coalInBag = solved.bag.getOrDefault(Items.COAL, 0) + solved.bag.getOrDefault(Items.CHARCOAL, 0);
            int remainingCoal = Math.max(0, coalNeeded - coalInBag);
            if (remainingCoal > 0) {
                if (!ensureToolsFor(solved, Set.of(Blocks.COAL_ORE), new HashSet<>(), 0)) {
                    return new Plan(false, "I couldn't plan a pickaxe to mine coal for smelting.", target, count, List.of(), List.of(), false, false);
                }
                solved.gathers.merge(Items.COAL, remainingCoal, Integer::sum);
            }
        }

        List<GatherTask> tasks = buildGatherTasks(solved.gathers, solved.flexibleLogs);
        List<CraftStep> mergedSteps = coalesceSteps(solved.steps);
        return new Plan(true, "", target, count, tasks, mergedSteps,
            solved.steps.stream().anyMatch(s -> s.recipe().station() == Station.CRAFTING_TABLE),
            solved.steps.stream().anyMatch(s -> s.recipe().station() == Station.FURNACE));
    }

    /**
     * Plans crafting the required tool first if the bag lacks the tier needed to mine {@code blocks}.
     * Returns null when Kai already carries a capable tool (or hand works).
     */
    Plan solveForBlockGather(SimpleContainer inventory, String label, Set<Block> blocks, int count) {
        Item missingTool = Tooling.requiredToolForBlocks(inventory, blocks);
        if (missingTool == null) return null;

        Map<Item, Integer> initial = new HashMap<>();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack s = inventory.getItem(i);
            if (!s.isEmpty()) initial.merge(s.getItem(), s.getCount(), Integer::sum);
        }
        boolean hasTable = initial.getOrDefault(Items.CRAFTING_TABLE, 0) > 0;
        boolean hasFurnace = initial.getOrDefault(Items.FURNACE, 0) > 0;

        SearchState root = new SearchState(initial, Map.of(), List.of(), hasTable, hasFurnace, 0, 0);
        SearchState withTool = planItem(root, missingTool, 1, new HashSet<>(), 0, false);
        if (withTool == null) {
            String toolName = missingTool.getName(new ItemStack(missingTool)).getString();
            return new Plan(false, "I need a " + toolName + " to mine " + label + ".", null, count, List.of(), List.of(), false, false);
        }
        if (withTool.smeltOps > 0) {
            int coalNeeded = (withTool.smeltOps + 7) / 8;
            int coalInBag = withTool.bag.getOrDefault(Items.COAL, 0) + withTool.bag.getOrDefault(Items.CHARCOAL, 0);
            int remainingCoal = Math.max(0, coalNeeded - coalInBag);
            if (remainingCoal > 0) {
                ensureToolsFor(withTool, Set.of(Blocks.COAL_ORE), new HashSet<>(), 0);
                withTool.gathers.merge(Items.COAL, remainingCoal, Integer::sum);
            }
        }

        List<GatherTask> tasks = new ArrayList<>(buildGatherTasks(withTool.gathers, withTool.flexibleLogs));
        tasks.add(new GatherTask(label, Set.copyOf(blocks), Items.AIR, count, false));
        List<CraftStep> mergedSteps = coalesceSteps(withTool.steps);
        return new Plan(true, "", null, count, List.copyOf(tasks), mergedSteps,
            mergedSteps.stream().anyMatch(s -> s.recipe().station() == Station.CRAFTING_TABLE),
            mergedSteps.stream().anyMatch(s -> s.recipe().station() == Station.FURNACE));
    }

    private boolean ensureToolsFor(SearchState state, Set<Block> blocks, Set<Item> visiting, int depth) {
        int neededTier = 0;
        for (Block b : blocks) {
            neededTier = Math.max(neededTier, Tooling.inspect(b.defaultBlockState()).minTier());
        }
        if (neededTier <= 0) return true;
        int bagTier = 0;
        for (var e : state.bag.entrySet()) {
            if (e.getValue() > 0) bagTier = Math.max(bagTier, Tooling.pickaxeTier(e.getKey()));
        }
        if (bagTier >= neededTier) return true;

        Item tool = Tooling.minimumPickaxeForTier(neededTier);
        if (tool == null || visiting.contains(tool)) return false;
        SearchState upgraded = planItem(state.copy(), tool, 1, visiting, depth + 1, false);
        if (upgraded == null) return false;
        copyInto(upgraded, state);
        // Keep the crafted tool in the virtual bag for subsequent mining stages.
        state.bag.merge(tool, 1, Integer::sum);
        return true;
    }

    private SearchState planItem(SearchState state, Item target, int count, Set<Item> visiting, int depth, boolean flexibleWood) {
        if (depth > 16) return null;

        int have = state.bag.getOrDefault(target, 0);
        if (have >= count) {
            state.bag.put(target, have - count);
            return state;
        }

        int deficit = count - have;
        state.bag.remove(target);

        // Prefer raw gathering directly when target is a natural world resource (avoids silly unpacking).
        RawSource raw = rawSources.get(target);
        if (raw != null && target != Items.COBBLESTONE && target != Items.CHARCOAL) {
            if (!ensureToolsFor(state, raw.blocks(), visiting, depth)) return null;
            if (raw.anyLog() && flexibleWood) state.flexibleLogs += deficit;
            else state.gathers.merge(target, deficit, Integer::sum);
            return state;
        }
        if (target == Items.COBBLESTONE) {
            if (!ensureToolsFor(state, rawSources.get(Items.COBBLESTONE).blocks(), visiting, depth)) return null;
            state.gathers.merge(Items.COBBLESTONE, deficit, Integer::sum);
            return state;
        }

        if (!visiting.add(target)) return null;

        List<RecipeRule> rules = byOutput.getOrDefault(target, List.of());
        SearchState best = null;
        int bestCost = Integer.MAX_VALUE;

        // Prioritize log->plank, small stations, and simpler recipes first.
        List<RecipeRule> ordered = new ArrayList<>(rules);
        ordered.sort(Comparator.comparingInt((RecipeRule r) -> r.anyLog() ? 0 : 1)
            .thenComparingInt(r -> r.station().ordinal())
            .thenComparingInt(r -> r.inputs().size()));

        int tried = 0;
        for (RecipeRule rule : ordered) {
            if (tried >= 6) break;
            if (isLossyWoodRecipe(rule)) continue;
            tried++;

            SearchState branch = state.copy();
            if (!ensureStation(branch, rule.station(), visiting, depth + 1)) continue;

            int times = (deficit + rule.outputCount() - 1) / rule.outputCount();
            boolean ok = true;
            for (IngredientGroup group : rule.inputs()) {
                int need = group.count() * times;
                if (rule.anyLog() && flexibleWood) {
                    // Match executeStep, which can combine logs from several tree species.
                    for (Block log : Wood.RECIPES.keySet()) {
                        int held=branch.bag.getOrDefault(log.asItem(),0);
                        int take=Math.min(held,need);
                        if (take>0) branch.bag.put(log.asItem(),held-take);
                        need-=take;
                        if (need==0) break;
                    }
                    branch.flexibleLogs+=need;
                    continue;
                }
                branch = satisfyGroup(branch, group, need, visiting, depth + 1, flexibleWood);
                if (branch == null) {
                    ok = false;
                    break;
                }
            }
            if (!ok) continue;

            int produced = times * rule.outputCount();
            int leftover = produced - deficit;
            if (leftover > 0) branch.bag.merge(target, leftover, Integer::sum);
            if (rule.station() == Station.FURNACE) branch.smeltOps += times;
            RecipeRule stepRule = (rule.anyLog() && flexibleWood)
                ? new RecipeRule(rule.output(), rule.outputCount(), rule.station(), rule.inputs(), true)
                : new RecipeRule(rule.output(), rule.outputCount(), rule.station(), rule.inputs(), false);
            branch.steps.add(new CraftStep(stepRule, times, target, produced));

            int cost = branch.totalGatherBlocks(rawSources) * 100 + branch.steps.size();
            if (cost < bestCost) {
                bestCost = cost;
                best = branch;
            }
        }

        visiting.remove(target);
        if (best != null) return best;

        if (raw != null) {
            if (raw.anyLog() && flexibleWood) state.flexibleLogs += deficit;
            else state.gathers.merge(target, deficit, Integer::sum);
            return state;
        }
        return null;
    }

    private static boolean isLossyWoodRecipe(RecipeRule rule) {
        if (rule.inputs().size() != 1) return false;
        Set<Item> opts = rule.inputs().getFirst().options();
        if (opts.size() != 1) return false;
        String inPath = BuiltInRegistries.ITEM.getKey(opts.iterator().next()).getPath();
        String outPath = BuiltInRegistries.ITEM.getKey(rule.output()).getPath();
        // Avoid crafting 4 logs -> 3 wood blocks -> 12 planks, or 1 ingot -> 9 nuggets -> 1 ingot loops.
        return (outPath.endsWith("_planks") && (inPath.endsWith("_wood") || inPath.endsWith("_hyphae") || inPath.startsWith("stripped_")))
            || (inPath.endsWith("_block") && rule.outputCount() == 9)
            || (inPath.endsWith("_nugget") && rule.inputs().getFirst().count() == 9);
    }

    private boolean ensureStation(SearchState state, Station station, Set<Item> visiting, int depth) {
        if (station == Station.INVENTORY) return true;
        if (station == Station.CRAFTING_TABLE) {
            if (state.hasTable) return true;
            SearchState next = planItem(state, Items.CRAFTING_TABLE, 1, visiting, depth, true);
            if (next == null) return false;
            copyInto(next, state);
            state.hasTable = true;
            return true;
        }
        if (station == Station.FURNACE) {
            if (state.hasFurnace) return true;
            SearchState next = planItem(state, Items.FURNACE, 1, visiting, depth, false);
            if (next == null) return false;
            copyInto(next, state);
            state.hasFurnace = true;
            return true;
        }
        return false;
    }

    private static void copyInto(SearchState from, SearchState to) {
        if (from == to) return;
        to.bag.clear();
        to.bag.putAll(from.bag);
        to.gathers.clear();
        to.gathers.putAll(from.gathers);
        to.steps.clear();
        to.steps.addAll(from.steps);
        to.hasTable = from.hasTable;
        to.hasFurnace = from.hasFurnace;
        to.smeltOps = from.smeltOps;
        to.flexibleLogs = from.flexibleLogs;
    }

    private SearchState satisfyGroup(SearchState state, IngredientGroup group, int need, Set<Item> visiting, int depth, boolean parentFlexible) {
        int remaining = need;
        // 1) Consume any matching items already present in virtual bag (most abundant first).
        List<Item> present = new ArrayList<>();
        for (Item opt : group.options()) {
            if (state.bag.getOrDefault(opt, 0) > 0) present.add(opt);
        }
        present.sort((a, b) -> Integer.compare(state.bag.getOrDefault(b, 0), state.bag.getOrDefault(a, 0)));
        for (Item opt : present) {
            if (remaining <= 0) break;
            int have = state.bag.getOrDefault(opt, 0);
            int take = Math.min(have, remaining);
            if (have == take) state.bag.remove(opt); else state.bag.put(opt, have - take);
            remaining -= take;
        }
        if (remaining <= 0) return state;

        // 2) Order options by priority (preferred vanilla defaults like oak_planks / coal first, avoiding dead paths).
        boolean multiPlank = parentFlexible || group.options().stream().filter(Wood.RECIPES::containsValue).count() >= 4;
        List<Item> candidates = new ArrayList<>(group.options());
        candidates.sort(Comparator.comparingInt(item -> optionPriority(state, item)));

        int limit = Math.min(3, candidates.size());
        SearchState best = null;
        int bestCost = Integer.MAX_VALUE;
        for (int i = 0; i < limit; i++) {
            Item candidate = candidates.get(i);
            boolean candidateWood = Wood.RECIPES.containsValue(candidate)
                || (candidate instanceof BlockItem bi && Wood.RECIPES.containsKey(bi.getBlock()));
            SearchState branch = planItem(state.copy(), candidate, remaining, visiting, depth, multiPlank && candidateWood);
            if (branch == null) continue;
            int cost = branch.totalGatherBlocks(rawSources) * 100 + branch.steps.size();
            if (cost < bestCost) {
                bestCost = cost;
                best = branch;
            }
        }
        return best;
    }

    private int optionPriority(SearchState state, Item item) {
        String path = BuiltInRegistries.ITEM.getKey(item).getPath();
        if (item == Items.OAK_PLANKS) return 0;
        if (item == Items.OAK_LOG) return 0;
        if (item == Items.COBBLESTONE) return 0;
        if (item == Items.COAL) return 0;
        if (rawSources.containsKey(item)) return 1;
        if (Wood.RECIPES.containsValue(item)) {
            for (var e : Wood.RECIPES.entrySet()) {
                if (e.getValue() == item && state.bag.getOrDefault(e.getKey().asItem(), 0) > 0) return -1;
            }
            return 2;
        }
        return path.startsWith("oak_") ? 3 : 5;
    }

    private List<GatherTask> buildGatherTasks(Map<Item, Integer> gathers, int flexibleLogs) {
        Map<Item, Integer> other = new LinkedHashMap<>(gathers);
        int flex = flexibleLogs;
        if (flex > 0) {
            for (Block log : Wood.RECIPES.keySet()) {
                if (other.containsKey(log.asItem())) {
                    other.merge(log.asItem(), flex, Integer::sum);
                    flex = 0;
                    break;
                }
            }
        }
        List<GatherTask> list = new ArrayList<>();
        if (flex > 0) {
            list.add(new GatherTask("log(s)", Wood.RECIPES.keySet(), Items.OAK_LOG, flex, true));
        }
        for (var e : other.entrySet()) {
            RawSource src = rawSources.get(e.getKey());
            if (src == null) continue;
            int blocksNeeded = (e.getValue() + src.expectedPerBlock() - 1) / src.expectedPerBlock();
            list.add(new GatherTask(src.label(), src.blocks(), e.getKey(), blocksNeeded, false));
        }
        return list;
    }

    private static List<CraftStep> coalesceSteps(List<CraftStep> steps) {
        List<CraftStep> out = new ArrayList<>();
        for (CraftStep s : steps) {
            if (!out.isEmpty()) {
                CraftStep prev = out.getLast();
                if (prev.recipe().equals(s.recipe()) && prev.output() == s.output()) {
                    out.set(out.size() - 1, new CraftStep(prev.recipe(), prev.times() + s.times(),
                        prev.output(), prev.totalOutput() + s.totalOutput()));
                    continue;
                }
            }
            out.add(s);
        }
        return List.copyOf(out);
    }

    /**
     * Checks if the next pending step in {@code steps} can be executed with the current {@code bag},
     * and applies it transactionally if all ingredients (and stations, if required) are present.
     */
    static boolean executeStep(SimpleContainer bag, CraftStep step, boolean hasTableInWorld, boolean hasFurnaceInWorld) {
        RecipeRule rule = step.recipe();
        if (rule.station() == Station.CRAFTING_TABLE && !hasTableInWorld && countItem(bag, Items.CRAFTING_TABLE) <= 0) {
            return false;
        }
        if (rule.station() == Station.FURNACE && !hasFurnaceInWorld && countItem(bag, Items.FURNACE) <= 0) {
            return false;
        }
        if (rule.anyLog()) {
            var staged = copyBag(bag);
            int logsRemaining = step.times();
            List<Item> producedPlanks = new ArrayList<>();
            for (int i = 0; i < staged.getContainerSize() && logsRemaining > 0; i++) {
                ItemStack s = staged.getItem(i);
                if (s.isEmpty() || !(s.getItem() instanceof BlockItem bi)) continue;
                Item plank = Wood.RECIPES.get(bi.getBlock());
                if (plank == null) continue;
                int take = Math.min(s.getCount(), logsRemaining);
                staged.removeItem(i, take);
                logsRemaining -= take;
                for (int k = 0; k < take; k++) producedPlanks.add(plank);
            }
            if (logsRemaining > 0) return false;
            Map<Item, Integer> grouped = new LinkedHashMap<>();
            for (Item p : producedPlanks) grouped.merge(p, 4, Integer::sum);
            for (var e : grouped.entrySet()) {
                if (!staged.addItem(new ItemStack(e.getKey(), e.getValue())).isEmpty()) return false;
            }
            copyBagInto(staged, bag);
            return true;
        }

        var staged = copyBag(bag);
        for (IngredientGroup g : rule.inputs()) {
            int need = g.count() * step.times();
            for (int i = 0; i < staged.getContainerSize() && need > 0; i++) {
                ItemStack s = staged.getItem(i);
                if (s.isEmpty() || !g.options().contains(s.getItem())) continue;
                int take = Math.min(s.getCount(), need);
                staged.removeItem(i, take);
                need -= take;
            }
            if (need > 0) return false;
        }
        if (rule.station() == Station.FURNACE) {
            int fuelUnitsNeeded = step.times();
            int fuelProvided = 0;
            // Only burn coal/charcoal so planks or logs reserved for recipes aren't consumed before coal is gathered.
            for (int i = 0; i < staged.getContainerSize() && fuelProvided < fuelUnitsNeeded; i++) {
                ItemStack s = staged.getItem(i);
                if (s.isEmpty()) continue;
                if (s.getItem() == Items.COAL || s.getItem() == Items.CHARCOAL) {
                    int n = Math.min(s.getCount(), (fuelUnitsNeeded - fuelProvided + 7) / 8);
                    staged.removeItem(i, n);
                    fuelProvided += n * 8;
                }
            }
            if (fuelProvided < fuelUnitsNeeded) return false;
        }

        int leftToAdd = step.totalOutput();
        int maxStack = step.output().getDefaultMaxStackSize();
        while (leftToAdd > 0) {
            int chunk = Math.min(leftToAdd, maxStack);
            if (!staged.addItem(new ItemStack(step.output(), chunk)).isEmpty()) return false;
            leftToAdd -= chunk;
        }
        copyBagInto(staged, bag);
        return true;
    }

    static boolean canCraftNow(SimpleContainer bag, CraftStep step, boolean hasTableInWorld, boolean hasFurnaceInWorld) {
        return executeStep(copyBag(bag), step, hasTableInWorld, hasFurnaceInWorld);
    }

    private static int countItem(SimpleContainer bag, Item item) {
        return bag.countItem(item);
    }

    private static SimpleContainer copyBag(SimpleContainer src) {
        var copy = new SimpleContainer(src.getContainerSize());
        for (int i = 0; i < src.getContainerSize(); i++) copy.setItem(i, src.getItem(i).copy());
        return copy;
    }

    private static void copyBagInto(SimpleContainer from, SimpleContainer to) {
        for (int i = 0; i < to.getContainerSize(); i++) to.setItem(i, from.getItem(i));
    }
}
