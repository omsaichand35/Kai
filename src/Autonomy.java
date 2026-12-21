package companion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Unified autonomous planner that coordinates NIM / offline multi-step prep decisions
 * with Expedition (gathering & multi-stage crafting), ProactiveGear, Homestead, and HomeChest.
 */
final class Autonomy {
    Mind mind;
    final Mind playerMind,life;
    private volatile int cycle;
    private long retryMain;
    private final DecisionLoop.Selector selector=new DecisionLoop.Selector(Nim::decide,Nim::boltVote,DecisionLoop::millis);
    private int startedThinking;
    private int recoveringSince=-1;
    private String recovery="";
    private boolean recovering() {return recoveringSince>=0;}
    boolean betweenSteps(int now) {
        return !recovering() && mind.active && !mind.waiting && mind.running.isEmpty() && !mind.ready(now);
    }
    private boolean free(){return mind==life;}
    private final Map<String, BlockPos> destinations = new LinkedHashMap<>();
    private final Skills.Helper check = new Skills.Helper();
    private final ArrayDeque<String> offlineQueue = new ArrayDeque<>();
    private boolean offlineMode;
    private CompletableFuture<DecisionLoop.Pick> pending;
    private Expedition activeTrip;
    private Order tripOrder;
    private Builder.Job activeBuild;
    private boolean goalDriven;
    private Order stockGoal;
    // Only literal, measurable inventory goals. Broader requests remain with the planner.
    static Order measurableGoal(String text) {
        if (text==null || !text.strip().toLowerCase(Locale.ROOT).matches("(?:get|collect|gather|craft|make|smelt|cook) .+")) return null;
        Order o=Order.parse(text);
        if(o==null || o.product().equals("explore")) return null;
        if(o.product().equals("sticks")) return new Order("craft",4,"minecraft:stick");
        if(o.product().equals("planks") && o.amount()==1 && o.blockQuery()==null) return new Order("planks",4);
        return o;
    }
    private int consecutiveFailures;
    private int tripBeforeCount;
    private boolean depositStarted;
    private int surplusBeforeStore;
    private int stepStartTick;
    private int cookLastActivityTick;
    private UUID supply;
    private int supplyTaken;

    void pickedUp(UUID id,int count) {
        if (id.equals(supply)) supplyTaken+=count;
    }
    private int ticket, timeout;
    private String dimension = "";
    private BlockPos origin;
    private final Set<BlockPos> visited = new HashSet<>();

    Autonomy(Path root) throws IOException {
        mind=playerMind=new Mind(root);
        life=new Mind(root,"kai-life.json");
    }

    boolean isOfflineMode() { return offlineMode; }

    void start(String focus, int now, Villager v) throws IOException {
        start(focus, now, v, false, null, null, null, null, false, false, false);
    }

    void start(String focus, int now, Villager v, boolean offline, Backpack bp, Planner planner,
               Survey survey, Atlas atlas, boolean hasHomeOrChest, boolean nearbyTable) throws IOException {
        start(focus, now, v, offline, bp, planner, survey, atlas, hasHomeOrChest, nearbyTable, false);
    }

    void startGoalDriven(String focus, int now, Villager v, boolean offline, Backpack bp, Planner planner,
                         Survey survey, Atlas atlas, boolean hasHomeOrChest, boolean nearbyTable) throws IOException {
        start(focus, now, v, offline, bp, planner, survey, atlas, hasHomeOrChest, nearbyTable, true);
    }

    void start(String focus, int now, Villager v, boolean offline, Backpack bp, Planner planner,
               Survey survey, Atlas atlas, boolean hasHomeOrChest, boolean nearbyTable, boolean goalDrivenRun) throws IOException {
        if(mind.active) interrupt(v,"Changed direction.");
        mind=DecisionLoop.FREE.equals(focus)?life:playerMind;
        mind.continuous=free() || goalDrivenRun && !offline;
        String effectiveFocus = (focus == null || focus.isBlank()) ? mind.direction : focus;
        mind.start(focus, now);
        goalDriven = goalDrivenRun;
        stockGoal=goalDriven && !free()?measurableGoal(effectiveFocus):null;
        consecutiveFailures = 0;
        origin = v.blockPosition().immutable();
        dimension = v.level().dimension().identifier().toString();
        visited.clear();
        visited.add(origin);
        v.getNavigation().stop();
        clearActiveExecution(v);
        offlineQueue.clear();
        offlineMode = offline;
        if (offline && !free() && bp != null) {
            Map<Block, Integer> nearby = survey != null ? survey.indexedCountsNear(v.blockPosition()) : null;
            int surplus = HomeChest.countSurplusItems(bp.storage(), Set.of());
            offlineQueue.addAll(buildOfflinePrepQueue(
                bp.storage(), bp.gear(), planner, nearby, surplus, hasHomeOrChest, nearbyTable, effectiveFocus));
        }
    }

    void interrupt(Villager v, String reason) throws IOException {
        cycle++;
        recoveringSince=-1;
        recovery="";
        if (pending != null) pending.cancel(false);
        pending = null;
        clearActiveExecution(v);
        offlineQueue.clear();
        offlineMode = false;
        goalDriven = false;
        consecutiveFailures = 0;
        if (v != null) v.getNavigation().stop();
        mind.pause(reason);
    }

    private void clearActiveExecution(Villager v) {
        if (activeTrip != null) {
            activeTrip.cancel(v);
            activeTrip = null;
        }
        tripOrder = null;
        if (activeBuild != null) {
            activeBuild.cancel(v);
            activeBuild = null;
        }
        tripBeforeCount = 0;
        depositStarted = false;
        surplusBeforeStore = 0;
    }

    String status() {
        return (recovering()?recovery+" | ":"")+mind.status()+(activeTrip==null?"":" | "+activeTrip.status());
    }

    boolean expeditionDefends() {return !recovering() && activeTrip!=null;}
    Map<Item,Integer> reservations() {
        return activeTrip==null?Map.of():activeTrip.reservedForPlanAndCargo();
    }

    void fastTick(ServerPlayer p, Villager v, Backpack bp, Survey survey, int now) {
        if (recovering()) return;
        if (activeBuild != null && activeBuild.active() && p != null && v != null && v.isAlive()) {
            activeBuild.fastTick(p, v, bp, survey, survey, now);
            return;
        }
        if (activeTrip != null && p != null && v != null && v.isAlive()) {
            activeTrip.fastTick(p, v, now);
        }
    }

    void fastTick(ServerPlayer p, Villager v, int now) {
        if (recovering()) return;
        if (activeTrip != null && p != null && v != null && v.isAlive()) {
            activeTrip.fastTick(p, v, now);
        }
    }

    static Map<String, String> collectKitSkills(SimpleContainer bag, SimpleContainer gear, Planner planner,
                                              Map<Block, Integer> nearbyTotals, int spareItemsCount,
                                              boolean hasHomeOrChest, boolean nearbyTable) {
        var kit = new LinkedHashMap<String, String>();
        if (bag == null) return kit;

        ProactiveGear.GearGoal upg = planner != null
            ? ProactiveGear.chooseUpgrade(bag, gear, planner, Set.of(), nearbyTable) : null;
        if (upg != null) {
            kit.put("UPGRADE_GEAR", "craft and equip " + upg.label() + " from carried materials");
        }

        int rawFood = Homestead.countRawCookableFood(bag);
        int rawOres = Homestead.countSmeltableOres(bag);
        boolean furnaceAvailable = bag.countItem(Items.FURNACE) > 0 || bag.countItem(Items.COBBLESTONE) >= 8
            || nearbyTotals == null || nearbyTotals.isEmpty()
            || hasAny(nearbyTotals, Blocks.FURNACE, Blocks.SMOKER, Blocks.BLAST_FURNACE);
        if ((rawFood > 0 || (Homestead.countReadyFood(bag) < Homestead.LOW_FOOD_THRESHOLD && rawOres > 0))
                && Homestead.selectFuelSlot(bag, Map.of(), true) >= 0 && furnaceAvailable) {
            kit.put("COOK_FOOD", "cook " + rawFood + " raw food and smelt " + rawOres + " ores cleanly");
        }

        int torches = bag.countItem(Items.TORCH);
        if (torches < 16 && planner != null && planner.hasRecipe(Items.TORCH)) {
            int want = 16;
            if (canPlanSatisfyWithSurvey(planner.solve(bag, Items.TORCH, want), nearbyTotals)) {
                kit.put("STOCK_TORCHES", "craft/gather to reach 16 torches (currently " + torches + ")");
            }
        }

        if (ProactiveGear.bestUsablePickaxeTier(bag) < 3 && planner != null
                && canPlanSatisfyWithSurvey(planner.solve(bag, Items.IRON_PICKAXE, 1), nearbyTotals)) {
            kit.put("CRAFT_IRON_PICKAXE", "gather/smelt/craft an iron pickaxe");
        }

        boolean hasShield = (gear != null && Backpack.isShield(gear.getItem(4))) || bag.countItem(Items.SHIELD) > 0;
        if (!hasShield && planner != null
                && canPlanSatisfyWithSurvey(planner.solve(bag, Items.SHIELD, 1), nearbyTotals)) {
            kit.put("CRAFT_SHIELD", "craft an offhand shield for defense");
        }

        if (ProactiveGear.bestArmorRank(bag, gear, 1) < 40 && planner != null
                && canPlanSatisfyWithSurvey(planner.solve(bag, Items.IRON_CHESTPLATE, 1), nearbyTotals)) {
            kit.put("CRAFT_IRON_CHESTPLATE", "craft and equip an iron chestplate");
        }

        if (ProactiveGear.bestArmorRank(bag, gear, 0) < 40 && planner != null
                && canPlanSatisfyWithSurvey(planner.solve(bag, Items.IRON_HELMET, 1), nearbyTotals)) {
            kit.put("CRAFT_IRON_HELMET", "craft and equip an iron helmet");
        }

        if (bag.countItem(Items.BUCKET) == 0 && bag.countItem(Items.WATER_BUCKET) == 0
                && planner != null && planner.hasRecipe(Items.BUCKET)
                && canPlanSatisfyWithSurvey(planner.solve(bag, Items.BUCKET, 1), nearbyTotals)) {
            kit.put("CRAFT_BUCKET", "craft an iron bucket for water rescue");
        }

        if (Tooling.maxPickaxeTier(bag) >= 1 && bag.countItem(Items.COAL) < 8
                && hasSurveyMaterial(nearbyTotals, Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE)) {
            kit.put("MINE_COAL", "mine 6 coal ore for torches and smelting");
        }

        if (Tooling.maxPickaxeTier(bag) >= 1
                && (bag.countItem(Items.RAW_IRON) + bag.countItem(Items.IRON_INGOT)) < 12
                && hasSurveyMaterial(nearbyTotals, Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE)) {
            kit.put("MINE_IRON", "mine 6 iron ore for gear and tools");
        }

        if (countLogs(bag) < 8 && (nearbyTotals == null || nearbyTotals.isEmpty() || hasAny(nearbyTotals, Wood.RECIPES.keySet()))) {
            kit.put("GATHER_WOOD", "chop 6 logs for crafting supplies");
        }

        if (spareItemsCount > 0 && hasHomeOrChest) {
            kit.put("STORE_EXTRAS", "deposit " + spareItemsCount + " surplus items into base chest");
        }
        if (!hasHomeOrChest) {
            kit.put("BUILD_BASE", "build and furnish a timber lodge base with double chests, furnaces, crafting table, beds and lights");
        }
        return kit;
    }

    static List<String> buildOfflinePrepQueue(SimpleContainer bag, SimpleContainer gear, Planner planner,
                                              Map<Block, Integer> nearbyTotals, int spareItemsCount,
                                              boolean hasHomeOrChest, boolean nearbyTable, String direction) {
        Map<String, String> kit = collectKitSkills(
            bag, gear, planner, nearbyTotals, spareItemsCount, hasHomeOrChest, nearbyTable);
        String dir = direction == null ? "" : direction.toLowerCase(Locale.ROOT);
        boolean focusWood = dir.contains("wood") || dir.contains("tree") || dir.contains("forest") || dir.contains("log");
        boolean focusBuild = dir.contains("build") || dir.contains("base") || dir.contains("house")
            || dir.contains("castle") || dir.contains("tower") || dir.contains("lodge") || dir.contains("cabin")
            || dir.contains("fountain") || dir.contains("bridge") || dir.contains("gazebo") || dir.contains("shrine")
            || dir.contains("pagoda") || dir.contains("dome") || dir.contains("villa") || dir.contains("mansion")
            || dir.contains("greenhouse") || dir.contains("forge") || dir.contains("library") || dir.contains("statue");
        boolean focusExplore = dir.contains("explore") || dir.contains("scout");
        boolean focusCustomGoal = !dir.isBlank() && (Order.fromGoalText(dir, false) != null || Order.fromGoalText(dir, true) != null);

        var queue = new ArrayList<String>();
        int maxWork = Mind.BUDGET - 1;

        if (focusCustomGoal) {
            if (Order.fromGoalText(dir, false) != null && !focusWood) queue.add("MINE_GOAL");
            if (Order.fromGoalText(dir, true) != null && queue.size() < maxWork) queue.add("CRAFT_GOAL");
        }
        if (focusBuild && queue.size() < maxWork) {
            queue.add(kit.containsKey("BUILD_BASE") && !dir.contains("fountain") && !dir.contains("bridge") && !dir.contains("gazebo")
                ? "BUILD_BASE" : "BUILD_CUSTOM");
        }
        if (focusWood) {
            addIfOffered(queue, kit, maxWork, "GATHER_WOOD");
        }

        addIfOffered(queue, kit, maxWork,
            "UPGRADE_GEAR", "COOK_FOOD", "STOCK_TORCHES",
            "CRAFT_IRON_PICKAXE", "CRAFT_SHIELD",
            "CRAFT_IRON_CHESTPLATE", "CRAFT_IRON_HELMET", "CRAFT_BUCKET");

        if (queue.isEmpty() || dir.contains("ore") || dir.contains("iron") || dir.contains("coal") || dir.contains("mine")) {
            addIfOffered(queue, kit, maxWork, "MINE_IRON", "MINE_COAL", "GATHER_WOOD");
        }
        if (queue.isEmpty() && focusExplore && kit.isEmpty()) {
            queue.add("SCOUT");
        }
        if (!focusExplore || queue.size() < maxWork) {
            addIfOffered(queue, kit, maxWork, "STORE_EXTRAS");
        }
        queue.add("END");
        return queue;
    }

    private static void addIfOffered(List<String> queue, Map<String, String> offered, int limit, String... keys) {
        for (String k : keys) {
            if (queue.size() >= limit) return;
            if (offered.containsKey(k) && !queue.contains(k)) queue.add(k);
        }
    }

    private static boolean canPlanSatisfyWithSurvey(Planner.Plan plan, Map<Block, Integer> nearbyTotals) {
        if (plan == null || !plan.possible()) return false;
        if (nearbyTotals == null || nearbyTotals.isEmpty()) return true;
        for (var g : plan.gatherTasks()) {
            if (!hasAny(nearbyTotals, g.blocks())) return false;
        }
        return true;
    }

    private static boolean hasSurveyMaterial(Map<Block, Integer> totals, Block... blocks) {
        return totals != null && hasAny(totals, blocks);
    }

    private static boolean hasAny(Map<Block, Integer> totals, Block... blocks) {
        if (totals == null) return false;
        for (Block b : blocks) {
            if (totals.getOrDefault(b, 0) > 0) return true;
        }
        return false;
    }

    private static boolean hasAny(Map<Block, Integer> totals, Collection<Block> blocks) {
        if (totals == null || blocks == null) return false;
        for (Block b : blocks) {
            if (totals.getOrDefault(b, 0) > 0) return true;
        }
        return false;
    }

    private static int countLogs(SimpleContainer bag) {
        int total = 0;
        for (Block log : Wood.RECIPES.keySet()) total += bag.countItem(log.asItem());
        return total;
    }

    private Map<String, String> options(ServerPlayer p, Villager v, Backpack bp, Planner planner,
                                        Survey survey, Atlas atlas, Path worldRoot) {
        SimpleContainer bag = bp.storage();
        SimpleContainer gear = bp.gear();
        var offered = new TreeMap<String, String>();
        var level = ChunkAnchor.levelOf(v, p);
        var from = v.blockPosition();
        destinations.clear();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                if (x == 0 && z == 0) continue;
                for (int step : new int[]{9, 6, 3}) {
                    var sample = from.offset(x * step, 0, z * step);
                    if (!level.hasChunkAt(sample) || !level.getWorldBorder().isWithinBounds(sample)
                            || (origin != null && Forest.distance(origin, sample) > 48)) continue;
                    var pos = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sample);
                    var floor = level.getBlockState(pos.below());
                    if (Math.abs(pos.getY() - from.getY()) > 4 || !floor.isFaceSturdy(level, pos.below(), Direction.UP)
                            || !level.isEmptyBlock(pos) || !level.isEmptyBlock(pos.above())
                            || !level.getFluidState(pos.below()).isEmpty() || Miner.isFluidOrHazard(floor)
                            || floor.getBlock()==Blocks.FARMLAND || floor.getBlock()==Blocks.MAGMA_BLOCK
                            || floor.getBlock()==Blocks.CACTUS) continue;
                    String key = "WALK_" + (z < 0 ? "N" : z > 0 ? "S" : "") + (x < 0 ? "W" : x > 0 ? "E" : "");
                    boolean known = visited.stream().anyMatch(old -> Forest.distance(old, pos) < 3);
                    destinations.put(key, pos.immutable());
                    offered.put(key, "walk " + Math.round(Forest.distance(from, pos)) + " blocks, elevation change "
                        + (pos.getY() - from.getY()) + ", " + floor.getBlock().getName().getString()
                        + (known ? ", visited" : ", unexplored this run"));
                    break;
                }
            }
        }
        if (p.level() == level && v.distanceTo(p) > 3) offered.put("REGROUP", "walk toward the player");
        offered.put("SCOUT", "look for a visible log from this spot");
        offered.put("END", "end this run if done or no useful action remains");

        supply = null;
        supplyTaken = 0;
        var drops = level.getEntitiesOfClass(ItemEntity.class, v.getBoundingBox().inflate(7),
            item -> check.eligible(item, p, v, bag));
        drops.stream().min(Comparator.comparingDouble(item -> item.distanceTo(v))).ifPresent(item -> {
            supply = item.getUUID();
            offered.put("PICKUP", "collect nearby " + item.getItem().getCount() + " "
                + item.getItem().getItem().getName(item.getItem()).getString());
        });

        int planks = Wood.RECIPES.values().stream().mapToInt(bag::countItem).sum();
        for (var recipe : Skills.Recipe.values()) {
            if (planks >= recipe.cost) {
                offered.put(recipe.name(), "craft " + recipe.count + " " + recipe.name()
                    + " from " + recipe.cost + " carried planks");
            }
        }

        Planner activePlanner = planner != null ? planner : Planner.fromLevel(level);
        Map<Block, Integer> nearbyTotals = survey != null ? survey.indexedCountsNear(from) : null;
        int spareCount = HomeChest.countSurplusItems(bag, Set.of());
        Atlas.Spot home = (atlas != null && worldRoot != null) ? atlas.loadSpot(worldRoot, "home") : null;
        boolean hasHomeChest = hasStoreChest(level, from, home);
        boolean nearbyTable = hasWorldTable(level, from);
        offered.putAll(collectKitSkills(bag, gear, activePlanner, nearbyTotals, spareCount, hasHomeChest, nearbyTable));

        // Universal open-ended AI tools so the agent can act on any build/craft/mine/search subgoal.
        offered.put("BUILD_CUSTOM", "design & construct any custom structure, fountain, bridge, or base named in your 'goal' field");
        if (activePlanner != null) {
            offered.put("CRAFT_GOAL", "multi-stage craft/smelt ANY item or station named in your 'goal' (e.g. 'craft 1 anvil')");
            offered.put("MINE_GOAL", "mine/gather across 16 chunks ANY ore or block named in your 'goal' (e.g. 'mine 6 diamond ore')");
        }
        if (survey != null) {
            offered.put("FIND_BLOCK", "scan 16 chunks for a block named in your 'goal' and point compass to it");
        }

        if(free()) {
            offered.remove("END");
            offered.remove("BUILD_CUSTOM");
            offered.remove("BUILD_BASE");
            offered.remove("FIND_BLOCK");
        }
        if(Homestead.needsFoodHelp(p) && foodSlot(bag)>=0 && v.distanceTo(p)<=24)
            offered.put("SHARE_FOOD","walk to hungry teammate and give them food");
        if (free()) {
            if (nearbyTable || bag.countItem(Items.CRAFTING_TABLE)>0) offered.remove("TABLE");
            if (bag.countItem(Items.CHEST)>0) offered.remove("CHEST");
            if (bag.countItem(Items.STICK)>=Skills.Recipe.STICKS.count) offered.remove("STICKS");
        }
        if (HomeChest.emptySlots(bag)==0) {
            offered.remove("GATHER_WOOD");
            offered.remove("MINE_COAL");
            offered.remove("MINE_IRON");
        }
        mind.excludeFailed(offered);
        if(offered.isEmpty()) offered.put("SCOUT","Check surroundings again");
        return offered;
    }

    private static int foodSlot(SimpleContainer bag) {
        for(int i=0;i<bag.getContainerSize();i++)
            if(Survival.isSafeFood(bag.getItem(i)) && bag.getItem(i).getCount()>1) return i;
        return -1;
    }

    static DecisionLoop.Pick localPick(Map<String,String> offered,String why) {
        String skill=null;
        for(String key:List.of("SHARE_FOOD","PICKUP","UPGRADE_GEAR","COOK_FOOD","STORE_EXTRAS","GATHER_WOOD",
                "STOCK_TORCHES","MINE_IRON","MINE_COAL")) {
            if(offered.containsKey(key)) {skill=key;break;}
        }
        if(skill==null) skill=offered.keySet().stream().filter(k->k.startsWith("WALK_"))
            .min(Comparator.comparing(k->offered.get(k).contains("visited"))).orElse(
            offered.containsKey("SCOUT")?"SCOUT":offered.containsKey("REGROUP")?"REGROUP":"SCOUT");
        return new DecisionLoop.Pick(new Mind.Plan(offered.getOrDefault(skill,"Check surroundings"),skill),"",why);
    }

    private String snapshot(ServerPlayer p,Villager v,Survey survey,String base) {
        var resources=new TreeMap<String,Integer>();
        if(survey!=null) {
            var blocks=survey.indexedCountsNear(v.blockPosition());
            for(var block:List.of(Blocks.IRON_ORE,Blocks.DEEPSLATE_IRON_ORE,Blocks.COAL_ORE,Blocks.DIAMOND_ORE,
                Blocks.CRAFTING_TABLE,Blocks.FURNACE,Blocks.CHEST)) {
                if(blocks.containsKey(block)) resources.put(BuiltInRegistries.BLOCK.getKey(block).getPath(),blocks.get(block));
            }
            resources.put("logs",Wood.RECIPES.keySet().stream().mapToInt(b->blocks.getOrDefault(b,0)).sum());
        }
        return base+", needsFoodHelp="+Homestead.needsFoodHelp(p)+", playerHunger="+p.getFoodData().getFoodLevel()+"/20, playerHand="+
            BuiltInRegistries.ITEM.getKey(p.getMainHandItem().getItem())+", playerSwinging="+p.swinging+
            ", playerArmor="+p.getArmorValue()+", surveyedBlocks (not necessarily exposed)="+resources;
    }

    static boolean hasStoreChest(ServerLevel level, BlockPos here, Atlas.Spot home) {
        if (level == null || here == null) return false;
        String dim = level.dimension().identifier().toString();
        if (home != null && home.dimension().equals(dim) && home.pos().distSqr(here) <= 72 * 72
                && !HomeChest.findNearbyChests(level, home.pos(), here).isEmpty()) {
            return true;
        }
        return !HomeChest.findNearbyChests(level, here, here).isEmpty();
    }

    static boolean hasWorldTable(ServerLevel level, BlockPos center) {
        if (level == null || center == null) return false;
        for (BlockPos pos : BlockPos.withinManhattan(center, 4, 2, 4)) {
            if (level.hasChunkAt(pos) && level.getBlockState(pos).getBlock() == Blocks.CRAFTING_TABLE) return true;
        }
        return false;
    }

    private void finish(ServerPlayer p, Villager v, int now, boolean ok, String evidence) throws IOException {
        String finishedSkill = mind.running;
        clearActiveExecution(v);
        v.getNavigation().stop();
        consecutiveFailures = ok ? 0 : consecutiveFailures + 1;
        mind.result(ok, evidence, now);
        if(mind.continuous && consecutiveFailures>=4) {
            mind.next=Math.max(mind.next,now+2400);
            consecutiveFailures=0;
        }
        if (!mind.continuous && goalDriven && !"END".equals(finishedSkill) && consecutiveFailures < 4) {
            mind.extendForProgress();
        }
        Kai.say(p, evidence + (mind.active ? "" : " Autonomous run finished."));
    }

    void tick(ServerPlayer p, Villager v, Backpack bp, Planner planner, Survey survey,
              Forest.Memory forests, HomeChest.DepositState depositor, Homestead.Controller homestead,
              ProactiveGear.AutoCrafter crafter, Atlas atlas, Path worldRoot,
              Doors.PassageController doors, Forest.Replanter replanter,
              int now, String model, Supplier<String> state) throws IOException {
        if (!p.isAlive() || p.isSpectator() || !dimension.equals(v.level().dimension().identifier().toString()) || v.level()!=p.level()) {
            interrupt(v,"Player unavailable or dimension changed.");
            return;
        }
        // Brief swims, riding and healing are interruptions, not failed goals.
        if (v.getHealth()<=6 || v.isUnderWater() || v.isPassenger()) {
            recovery=v.isUnderWater()?"Surfacing":v.isPassenger()?"Riding":"Recovering health";
            if(!recovering()) {
                recoveringSince=now;
                if(!v.isUnderWater()) v.getNavigation().stop();
            }
            if(v.isUnderWater()) v.getJumpControl().jump();
            if(now-recoveringSince>=400) {
                String reason=recovery;
                interrupt(v,reason+" took too long.");
                Kai.say(p,"I paused my plan while "+reason.toLowerCase(Locale.ROOT)+"."+(free()?"":" Say 'Kai, resume your goal' when it's safe."));
            }
            return;
        }
        if(recovering()) {
            int elapsed=now-recoveringSince;
            timeout+=elapsed;
            cookLastActivityTick+=elapsed;
            recoveringSince=-1;
            recovery="";
        }
        SimpleContainer bag = bp.storage();
        ServerLevel level = ChunkAnchor.levelOf(v, p);
        if (planner == null) planner = Planner.fromLevel(level);

        if (mind.ready(now)) {
            if (stockGoal!=null && countTarget(stockGoal,bag,bp.gear(),planner)>=stockGoal.amount()) {
                int t=mind.issue(now);
                mind.accept(t,new Mind.Plan(mind.direction,"END"));
                int held=countTarget(stockGoal,bag,bp.gear(),planner);
                finish(p,v,now,true,"Goal reached. I have "+held+" "+targetName(stockGoal)+".");
                return;
            }
            if (offlineMode && !free()) {
                var skills = options(p, v, bp, planner, survey, atlas, worldRoot);
                String chosen = "END";
                while (!offlineQueue.isEmpty()) {
                    String candidate = offlineQueue.pollFirst();
                    if (candidate.equals("END") || skills.containsKey(candidate)) {
                        chosen = candidate;
                        break;
                    }
                }
                if (chosen.equals("END") && skills.containsKey("UPGRADE_GEAR") && offlineQueue.isEmpty()) {
                    chosen = "UPGRADE_GEAR";
                    offlineQueue.addLast("END");
                }
                int t = mind.issue(now);
                String goalText = offlineGoalSummary(mind.direction);
                mind.accept(t, new Mind.Plan(goalText, chosen));
                startSkillTimers(now, chosen);
                Kai.say(p, "Goal: " + mind.goal + " | " + chosen.toLowerCase(Locale.ROOT).replace('_', ' '));
            } else {
                long ms=DecisionLoop.millis();
                if(!offlineMode && ms>=retryMain && !DecisionLoop.cycles.claim(ms)) {
                    mind.next=now+20;
                    return;
                }
                var skills=options(p,v,bp,planner,survey,atlas,worldRoot);
                ticket=mind.issue(now);
                startedThinking=now;
                if(offlineMode || ms<retryMain) {
                    pending=CompletableFuture.completedFuture(localPick(skills,"local planning"));
                } else {
                    String progress=stockGoal==null?"":", player target inventory: "+targetName(stockGoal)
                        +" held="+countTarget(stockGoal,bag,bp.gear(),planner)+" required="+stockGoal.amount();
                    String context=mind.context(snapshot(p,v,survey,state.get())+progress,skills);
                    int stamp=++cycle;
                    var allowed=Set.copyOf(skills.keySet());
                    pending=CompletableFuture.supplyAsync(()->DecisionLoop.run(context,allowed,
                        q->Nim.brainstorm(model,q),selector,()->stamp!=cycle)).thenCompose(f->f);
                }
                return;
            }
        }
        if (pending != null) {
            if (!pending.isDone()) return;
            var reply=pending;
            pending=null;
            if(!mind.current(ticket)) return;
            DecisionLoop.Pick pick;
            try {
                pick=reply.join();
                if(!pick.source().equals(mind.decisionSource)) {
                    if(pick.source().equals("Bolt E4B")) Kai.say(p,"Decision 8B unavailable. Bolt is choosing my next move.");
                    if(pick.source().equals("main model fallback")) Kai.say(p,"Both selectors unavailable. Using my main model's first valid option.");
                }
            } catch(CompletionException | CancellationException ex) {
                retryMain=DecisionLoop.millis()+300_000;
                if(!free()) {
                    interrupt(v,"Main planner unavailable.");
                    Kai.say(p,Nim.failure(ex)+" Goal paused. Say 'resume your goal' to retry.");
                    return;
                }
                pick=localPick(options(p,v,bp,planner,survey,atlas,worldRoot),"local fallback");
                Kai.say(p,Nim.failure(ex)+" Playing locally for five minutes.");
            }
            var original=pick;
            if(now-startedThinking>1800) pick=null;
            else if (!pick.plan().skill().equals("PICKUP") || supplyTaken==0) {
                var available=options(p,v,bp,planner,survey,atlas,worldRoot);
                var recipes=planner;
                pick=pick.reconsider(candidate->available.containsKey(candidate.skill())
                    && useful(candidate,bag,bp.gear(),recipes,mind.direction,free()));
            }
            if(pick==null) {
                mind.accept(ticket,original.plan());
                finish(p,v,now,false,"My options no longer fit the situation. I'll reassess.");
                return;
            }
            mind.question=pick.question();
            mind.decisionSource=pick.source();
            mind.accept(ticket,pick.plan());
            startSkillTimers(now,mind.running);
            if(!mind.running.equals("END")) Kai.say(p,"My next step: "+mind.goal+".");
        }

        String skill = mind.running;
        if (skill.isEmpty()) return;
        if(activeTrip!=null && activeTrip.lastProgress()>=stepStartTick)
            timeout=Expedition.afterProgress(timeout,stepStartTick,activeTrip.lastProgress());
        if (now >= timeout) {
            finish(p, v, now, false, "Timed out before finishing " + skill + ".");
            return;
        }

        switch (skill) {
            case "END" -> {
                homestead.reset(level, v, bag, survey);
                depositor.cancel();
                if (stockGoal!=null) {
                    int held=countTarget(stockGoal,bag,bp.gear(),planner);
                    boolean met=held>=stockGoal.amount();
                    finish(p,v,now,met,(met?"Goal reached. ":"Stopped short. ")+"I have "+held+"/"+stockGoal.amount()+" "+targetName(stockGoal)+".");
                } else {
                    finish(p,v,now,true,"Ended this plan. Check my last result with 'Kai, status'.");
                }
            }
            case "SHARE_FOOD" -> {
                int slot=foodSlot(bag);
                if(slot<0 || !Homestead.needsFoodHelp(p)) {
                    finish(p,v,now,false,"Food needs changed.");
                } else if(v.distanceTo(p)>3 || !v.hasLineOfSight(p)) {
                    if(!v.getNavigation().moveTo(p,.85)) finish(p,v,now,false,"No route to share food.");
                } else {
                    var food=bag.removeItem(slot,1);
                    boolean given=p.getInventory().add(food);
                    if(!food.isEmpty()) bag.addItem(food);
                    bp.markDirty();
                    finish(p,v,now,given,given?"Shared food with you.":"Your inventory is full.");
                }
            }
            case "SCOUT" -> {
                String info = Skills.scout(v);
                boolean found = info.startsWith("I see ");
                finish(p, v, now, found, found ? info.split(" at ")[0] + "." : info);
            }
            case "PICKUP" -> {
                if (supplyTaken>0) {
                    finish(p,v,now,true,"Picked up "+supplyTaken+" items.");
                    return;
                }
                if (supply == null || !(v.level().getEntity(supply) instanceof ItemEntity e) || !check.eligible(e, p, v, bag)) {
                    finish(p, v, now, false, "Supplies are no longer available or my bag is full.");
                    return;
                }
                if (e.distanceTo(v) > 1.8) {
                    if (!v.getNavigation().moveTo(e, 0.7)) finish(p, v, now, false, "No path to supplies.");
                    return;
                }
                int taken=Loot.collect(v,bag,e);
                finish(p, v, now, taken > 0, "Picked up " + taken + " items.");
            }
            case "REGROUP" -> {
                if (v.distanceTo(p) <= 3.5) finish(p, v, now, true, "Back beside you.");
                else if (!v.getNavigation().moveTo(p, 0.75)) finish(p, v, now, false, "No path to you.");
            }
            case "TABLE", "STICKS", "CHEST" -> {
                var recipe = Skills.Recipe.valueOf(skill);
                int before = bag.countItem(recipe.output);
                Skills.craft(bag, recipe);
                int made = bag.countItem(recipe.output) - before;
                finish(p, v, now, made == recipe.count, "Crafted " + made + " " + skill.toLowerCase(Locale.ROOT) + ".");
            }
            case "UPGRADE_GEAR" -> {
                String crafted = crafter.tryCraftNow(p, v, bp, planner, Set.of(), survey);
                if (crafted != null) finish(p, v, now, true, "Crafted and equipped " + crafted + ".");
                else finish(p, v, now, false, "No carried gear upgrade was craftable.");
            }
            case "COOK_FOOD" -> tickCookFood(p, v, bp, homestead, doors, atlas, worldRoot, level, survey, now);
            case "STORE_EXTRAS" -> tickStoreExtras(p, v, bp, depositor, doors, atlas, worldRoot, now);
            case "BUILD_BASE" -> tickBuildBase(p, v, bp, planner, survey, forests, atlas, worldRoot, doors, replanter,
                now, model, state, mind.direction);
            case "BUILD_CUSTOM" -> tickBuildBase(p, v, bp, planner, survey, forests, atlas, worldRoot, doors, replanter,
                now, model, state, !mind.goal.isBlank() ? mind.goal : mind.direction);
            case "FIND_BLOCK" -> tickFindBlock(p, v, level, survey, atlas, now);
            case "STOCK_TORCHES", "CRAFT_IRON_PICKAXE", "CRAFT_SHIELD", "CRAFT_IRON_CHESTPLATE",
                    "CRAFT_IRON_HELMET", "CRAFT_BUCKET", "MINE_COAL", "MINE_IRON", "GATHER_WOOD",
                    "CRAFT_GOAL", "MINE_GOAL" ->
                tickExpeditionSkill(skill, p, v, bp, planner, survey, forests, doors, replanter, now);
            default -> {
                var target = destinations.get(skill);
                if (target == null || !v.level().hasChunkAt(target)) {
                    finish(p, v, now, false, "Destination unloaded.");
                    return;
                }
                if (target.closerThan(v.blockPosition(), 2.5)) {
                    visited.add(v.blockPosition().immutable());
                    finish(p, v, now, true, "Reached " + skill.substring(5) + ".");
                } else if (v.getNavigation().isDone()) {
                    var path = v.getNavigation().createPath(target, 1);
                    if (path == null || !path.canReach() || !v.getNavigation().moveTo(path, 0.72)) {
                        finish(p, v, now, false, "No walkable path to " + skill.substring(5) + ".");
                    }
                }
            }
        }
    }

    private void startSkillTimers(int now, String skill) {
        stepStartTick = now;
        cookLastActivityTick = now;
        depositStarted = false;
        surplusBeforeStore = 0;
        clearActiveExecution(null);
        int duration = switch (skill) {
            case "BUILD_BASE", "BUILD_CUSTOM" -> 24000;
            case "STOCK_TORCHES", "CRAFT_IRON_PICKAXE", "CRAFT_SHIELD", "CRAFT_IRON_CHESTPLATE",
                    "CRAFT_IRON_HELMET", "CRAFT_BUCKET", "MINE_COAL", "MINE_IRON", "GATHER_WOOD",
                    "CRAFT_GOAL", "MINE_GOAL" -> 2400;
            case "COOK_FOOD", "STORE_EXTRAS" -> 700;
            default -> 300;
        };
        timeout = now + duration;
    }

    private static String offlineGoalSummary(String direction) {
        String clean = direction == null ? "" : direction.strip();
        if (clean.isEmpty()) return "Prepare kit and help out";
        return clean.length() <= 100 ? clean : clean.substring(0, 97) + "...";
    }

    private void tickCookFood(ServerPlayer p, Villager v, Backpack bp, Homestead.Controller homestead,
                              Doors.PassageController doors, Atlas atlas, Path worldRoot,
                              ServerLevel level, Survey survey, int now) throws IOException {
        SimpleContainer bag = bp.storage();
        String dim = level.dimension().identifier().toString();
        Atlas.Spot homeSpot = (atlas != null && worldRoot != null) ? atlas.loadSpot(worldRoot, "home") : null;
        BlockPos homePos = (homeSpot != null && homeSpot.dimension().equals(dim)) ? homeSpot.pos() : null;

        boolean acted = homestead.tick(p, v, bp, doors, homePos, survey, now, true, false);
        boolean furnaceRunning = homestead.hasActiveSmelting(level, v.blockPosition(), homePos);
        if (acted || furnaceRunning) cookLastActivityTick = now;

        int rawLeft = Homestead.countRawCookableFood(bag)+Homestead.countSmeltableOres(bag);
        if (rawLeft == 0 && !furnaceRunning) {
            finish(p, v, now, true, "Finished processing my food and ores.");
            return;
        }
        if (now - cookLastActivityTick > 180) {
            homestead.reset(level, v, bag, survey);
            finish(p, v, now, false, "Food or ore remains unprocessed. I need a usable furnace and fuel.");
        }
    }

    private void tickStoreExtras(ServerPlayer p, Villager v, Backpack bp, HomeChest.DepositState depositor,
                                 Doors.PassageController doors, Atlas atlas, Path worldRoot, int now) throws IOException {
        SimpleContainer bag = bp.storage();
        if (!depositStarted) {
            depositStarted = true;
            surplusBeforeStore = HomeChest.countSurplusItems(bag, Set.of());
            String msg = depositor.requestManual(p, v, atlas, worldRoot, bag, Set.of(), now);
            if (!depositor.active()) {
                finish(p, v, now, surplusBeforeStore == 0, msg);
                return;
            }
        }
        depositor.tick(p, v, bag, Set.of(), now, bp, doors);
        if (!depositor.active()) {
            int after = HomeChest.countSurplusItems(bag, Set.of());
            int moved = Math.max(0, surplusBeforeStore - after);
            finish(p, v, now, moved > 0, moved > 0
                ? "Deposited " + moved + " surplus items into chests."
                : "Could not reach or fit surplus items in nearby chests.");
        }
    }

    private void tickBuildBase(ServerPlayer p, Villager v, Backpack bp, Planner planner,
                               Survey survey, Forest.Memory forests, Atlas atlas, Path worldRoot,
                               Doors.PassageController doors, Forest.Replanter replanter,
                               int now, String model, Supplier<String> state, String buildPrompt) throws IOException {
        if (activeBuild == null) {
            activeBuild = new Builder.Job();
            String started = activeBuild.start(p, v, bp, planner, forests, survey, doors, replanter,
                buildPrompt == null || buildPrompt.isBlank() ? mind.direction : buildPrompt + " (overall goal: " + mind.direction + ")", now, model);
            if (!activeBuild.active()) {
                activeBuild = null;
                finish(p, v, now, false, started);
                return;
            }
            Kai.say(p, started);
        }
        String res = activeBuild.tick(p, v, bp, planner, forests, survey, survey, atlas, worldRoot, doors, replanter, now);
        if (res != null) {
            activeBuild = null;
            boolean ok = res.startsWith("Finished building");
            finish(p, v, now, ok, res);
        }
    }

    private void tickFindBlock(ServerPlayer p, Villager v, ServerLevel level, Survey survey, Atlas atlas, int now) throws IOException {
        if (survey == null) {
            finish(p, v, now, false, "Survey is unavailable right now.");
            return;
        }
        String queryText = Order.extractQueryFromGoalText(mind.goal);
        if (queryText.isEmpty()) queryText = Order.extractQueryFromGoalText(mind.direction);
        var query = BlockQuery.parse(queryText);
        if (query.isEmpty()) {
            finish(p, v, now, false, "Could not identify a Minecraft block name from goal '" + mind.goal + "'.");
            return;
        }
        var res = survey.findNearest(Survey.serverReader(level), v.blockPosition(), query, now, 3);
        if (res.matches().isEmpty()) {
            finish(p, v, now, false, "No " + query.label + " found across " + res.loadedChunksChecked() + " loaded chunks.");
            return;
        }
        var best = res.matches().getFirst();
        if (atlas != null) {
            atlas.point(now, new Atlas.Spot(level.dimension().identifier().toString(), best.pos()), query.label);
        }
        finish(p, v, now, true, "Located " + query.label + " (" + res.matches().size() + " vein(s)), nearest at "
            + best.pos().toShortString() + (best.exposed() ? " (exposed)." : " (buried)."));
    }

    private void tickExpeditionSkill(String skill, ServerPlayer p, Villager v, Backpack bp, Planner planner,
                                     Survey survey, Forest.Memory forests, Doors.PassageController doors,
                                     Forest.Replanter replanter, int now) throws IOException {
        SimpleContainer bag = bp.storage();
        if (activeTrip == null) {
            Order order = buildOrderForSkill(skill, bag, mind.goal, mind.direction);
            if (order == null) {
                finish(p, v, now, false, "Could not extract an exact craftable item or harvestable block for "
                    + skill + " from '" + mind.goal + "'. State the exact item or block name.");
                return;
            }
            tripOrder = order;
            tripBeforeCount = countTarget(order,bag,bp.gear(),planner);
            if (isStockGoal(order) && tripBeforeCount>=order.amount()) {
                finish(p,v,now,true,"Already have "+tripBeforeCount+" of "+targetName(order)+".");
                return;
            }
            activeTrip = new Expedition(forests, survey, planner, bag, replanter, doors, p, v, now, order).keepInBag();
            if(free()) activeTrip.finishInField();
            if (activeTrip.emptySearch()) {
                String out = activeTrip.failureMessage();
                activeTrip = null;
                tripOrder = null;
                finish(p, v, now, false, out != null && !out.isBlank() ? out : "No reachable materials for " + skill + ".");
                return;
            }
        }
        if (activeTrip.tick(p, v, now)) {
            String out = activeTrip.outcome();
            Order completed = tripOrder;
            activeTrip = null;
            tripOrder = null;
            bp.autoEquipFromStorage(v);
            bp.syncToEntity(v);
            bp.markDirty();
            int after=countTarget(completed,bag,bp.gear(),planner);
            var result=verify(completed,tripBeforeCount,after);
            finish(p,v,now,result.success(),result.evidence()+(result.success() || out==null?"":" "+out));
        }
    }

    record Progress(boolean success,String evidence) {}
    static Progress verify(Order order,int before,int after) {
        int done=isStockGoal(order)?after:Math.max(0,after-before);
        int wanted=order.amount();
        return new Progress(done>=wanted,(isStockGoal(order)?"Have ":"Gained ")+done+"/"+wanted+" "+targetName(order)+
            (done>=wanted?".":". Still short "+(wanted-done)+"."));
    }

    private static String targetName(Order order) {
        return order.blockQuery()==null?order.product():order.blockQuery().replace("minecraft:","").replace('_',' ');
    }
    private static boolean isStockGoal(Order order) {
        return !"logs".equals(order.product()) && !"block".equals(order.product());
    }

    static boolean useful(Mind.Plan plan,SimpleContainer bag,SimpleContainer gear,Planner planner,String direction,boolean free) {
        String skill=plan.skill();
        if (!skill.equals("MINE_GOAL") && !skill.equals("CRAFT_GOAL")) return true;
        if (free && Order.parse(plan.goal())==null) return false;
        Order order=buildOrderForSkill(skill,bag,plan.goal(),direction);
        if (order==null || order.amount()<1 || order.amount()>64) return false;
        if (isStockGoal(order)) {
            if (countTarget(order,bag,gear,planner)>=order.amount()) return false;
            if ("craft".equals(order.product())) {
                Item item=Order.resolveCraftItem(order.blockQuery());
                return item!=null && (planner.hasRecipe(item) || planner.hasRawSource(item));
            }
            return true;
        }
        if (free && order.product().equals("block")) {
            var query=BlockQuery.parse(order.blockQuery());
            if (query.blocks.isEmpty() || query.blocks.stream().anyMatch(b->Miner.protectedStructure(b.defaultBlockState()))) return false;
        }
        if(HomeChest.emptySlots(bag)>0) return true;
        var targets=targets(order,planner);
        for(int i=0;i<bag.getContainerSize();i++) {
            var stack=bag.getItem(i);
            if(targets.contains(stack.getItem()) && stack.getCount()<stack.getMaxStackSize()) return true;
        }
        return false;
    }

    static Order buildOrderForSkill(String skill, SimpleContainer bag, String goalText, String direction) {
        return switch (skill) {
            case "STOCK_TORCHES" -> new Order("craft", 16,
                BuiltInRegistries.ITEM.getKey(Items.TORCH).toString());
            case "CRAFT_IRON_PICKAXE" -> new Order("craft", 1, BuiltInRegistries.ITEM.getKey(Items.IRON_PICKAXE).toString());
            case "CRAFT_SHIELD" -> new Order("craft", 1, BuiltInRegistries.ITEM.getKey(Items.SHIELD).toString());
            case "CRAFT_IRON_CHESTPLATE" -> new Order("craft", 1, BuiltInRegistries.ITEM.getKey(Items.IRON_CHESTPLATE).toString());
            case "CRAFT_IRON_HELMET" -> new Order("craft", 1, BuiltInRegistries.ITEM.getKey(Items.IRON_HELMET).toString());
            case "CRAFT_BUCKET" -> new Order("craft", 1, BuiltInRegistries.ITEM.getKey(Items.BUCKET).toString());
            case "MINE_COAL" -> new Order("block", 6, "coal ore");
            case "MINE_IRON" -> new Order("block", 6, "iron ore");
            case "GATHER_WOOD" -> new Order("logs", 6);
            case "CRAFT_GOAL" -> {
                Order o = Order.fromGoalText(goalText, true);
                yield o != null ? o : Order.fromGoalText(direction, true);
            }
            case "MINE_GOAL" -> {
                Order o = Order.fromGoalText(goalText, false);
                yield o != null ? o : Order.fromGoalText(direction, false);
            }
            default -> null;
        };
    }

    static int countTarget(Order order, net.minecraft.world.Container bag, SimpleContainer gear,Planner planner) {
        if(order==null || bag==null) return 0;
        int count=0;
        for(Item target:targets(order,planner))
            count+=bag.countItem(target)+(gear==null?0:gear.countItem(target));
        return count;
    }

    private static Set<Item> targets(Order order,Planner planner) {
        if (order.product().equals("logs")) {
            var logs=new HashSet<Item>();
            Wood.RECIPES.keySet().forEach(b->logs.add(b.asItem()));
            return logs;
        }
        if (order.product().equals("planks")) return Set.copyOf(Wood.RECIPES.values());
        if (order.product().equals("block")) {
            var blocks=BlockQuery.parse(order.blockQuery()).blocks;
            Item drop=planner.resourceDrop(blocks);
            if (drop!=null) return Set.of(drop);
            var items=new HashSet<Item>();
            for(Block b:blocks) {
                Item item=b==Blocks.STONE?Items.COBBLESTONE:b==Blocks.GRASS_BLOCK?Items.DIRT:
                    b==Blocks.DEEPSLATE?Items.COBBLED_DEEPSLATE:b==Blocks.CLAY?Items.CLAY_BALL:b.asItem();
                if(item!=Items.AIR) items.add(item);
            }
            return items;
        }
        Item target=switch(order.product()) {
            case "sticks","chest","table" -> order.recipe().output;
            case "craft" -> Order.resolveCraftItem(order.blockQuery());
            default -> null;
        };
        return target==null?Set.of():Set.of(target);
    }
}
