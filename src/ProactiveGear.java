package companion;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;

/**
 * Proactively crafts missing or higher-tier tools, weapons, armor, shields,
 * and spare backup pickaxes from spare supplies already in Kai's backpack.
 */
final class ProactiveGear {
    private static final int COOLDOWN_TICKS = 100;

    private record RankedCandidate(Item item, int tier) {}

    private static final List<RankedCandidate> PICKAXE_TIERS = List.of(
        new RankedCandidate(Items.IRON_PICKAXE, 3),
        new RankedCandidate(Items.STONE_PICKAXE, 2),
        new RankedCandidate(Items.COPPER_PICKAXE, 2),
        new RankedCandidate(Items.WOODEN_PICKAXE, 1)
    );

    private static final List<RankedCandidate> SWORD_TIERS = List.of(
        new RankedCandidate(Items.IRON_SWORD, 3),
        new RankedCandidate(Items.STONE_SWORD, 2),
        new RankedCandidate(Items.COPPER_SWORD, 2),
        new RankedCandidate(Items.WOODEN_SWORD, 1)
    );

    private static final List<RankedCandidate> AXE_TIERS = List.of(
        new RankedCandidate(Items.IRON_AXE, 3),
        new RankedCandidate(Items.STONE_AXE, 2),
        new RankedCandidate(Items.COPPER_AXE, 2),
        new RankedCandidate(Items.WOODEN_AXE, 1)
    );

    private static final List<RankedCandidate> SHOVEL_TIERS = List.of(
        new RankedCandidate(Items.IRON_SHOVEL, 3),
        new RankedCandidate(Items.STONE_SHOVEL, 2),
        new RankedCandidate(Items.COPPER_SHOVEL, 2),
        new RankedCandidate(Items.WOODEN_SHOVEL, 1)
    );

    private static final int[] ARMOR_SLOT_ORDER = {1, 2, 0, 3}; // Chest -> Legs -> Head -> Feet

    private static final Map<EquipmentSlot, List<RankedCandidate>> ARMOR_CANDIDATES = Map.of(
        EquipmentSlot.HEAD, List.of(
            new RankedCandidate(Items.IRON_HELMET, 40),
            new RankedCandidate(Items.COPPER_HELMET, 25),
            new RankedCandidate(Items.LEATHER_HELMET, 10)
        ),
        EquipmentSlot.CHEST, List.of(
            new RankedCandidate(Items.IRON_CHESTPLATE, 40),
            new RankedCandidate(Items.COPPER_CHESTPLATE, 25),
            new RankedCandidate(Items.LEATHER_CHESTPLATE, 10)
        ),
        EquipmentSlot.LEGS, List.of(
            new RankedCandidate(Items.IRON_LEGGINGS, 40),
            new RankedCandidate(Items.COPPER_LEGGINGS, 25),
            new RankedCandidate(Items.LEATHER_LEGGINGS, 10)
        ),
        EquipmentSlot.FEET, List.of(
            new RankedCandidate(Items.IRON_BOOTS, 40),
            new RankedCandidate(Items.COPPER_BOOTS, 25),
            new RankedCandidate(Items.LEATHER_BOOTS, 10)
        )
    );

    record GearGoal(Item item, String label, Planner.Plan plan) {}

    private ProactiveGear() {}

    static boolean isUsable(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (!stack.isDamageableItem()) return true;
        int remaining = stack.getMaxDamage() - stack.getDamageValue();
        return remaining > Math.min(12, Math.max(4, stack.getMaxDamage() / 6));
    }

    static int bestUsablePickaxeTier(SimpleContainer bag) {
        int best = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (isUsable(s)) best = Math.max(best, Tooling.pickaxeTier(s.getItem()));
        }
        return best;
    }

    private static int bestUsableSwordTier(SimpleContainer bag) {
        int best = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!isUsable(s)) continue;
            for (var c : SWORD_TIERS) {
                if (s.getItem() == c.item()) best = Math.max(best, c.tier());
            }
        }
        return best;
    }

    private static int bestUsableKindTier(SimpleContainer bag, Tooling.ToolKind kind) {
        int best = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (isUsable(s) && Tooling.toolKind(s.getItem()) == kind) {
                best = Math.max(best, Tooling.toolTier(s.getItem()));
            }
        }
        return best;
    }

    static int bestArmorRank(SimpleContainer bag, SimpleContainer gear, int gearIdx) {
        EquipmentSlot slot = Backpack.slotForGearIndex(gearIdx);
        int best = 0;
        if (gear != null) {
            ItemStack worn = gear.getItem(gearIdx);
            if (isUsable(worn)) best = Math.max(best, Backpack.armorScore(worn));
        }
        if (bag != null && slot != null) {
            for (int i = 0; i < bag.getContainerSize(); i++) {
                ItemStack s = bag.getItem(i);
                if (isUsable(s) && Backpack.armorSlotFor(s) == slot) {
                    best = Math.max(best, Backpack.armorScore(s));
                }
            }
        }
        return best;
    }

    private static int countUsablePickaxesAtLeast(SimpleContainer bag, int minTier) {
        int n = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (isUsable(s) && Tooling.pickaxeTier(s.getItem()) >= minTier) n++;
        }
        return n;
    }

    private static boolean bestPickaxeBelowRatio(SimpleContainer bag, int bestTier, double ratio) {
        int maxRemaining = 0;
        int maxCap = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || Tooling.pickaxeTier(s.getItem()) != bestTier) continue;
            if (!s.isDamageableItem()) return false;
            int rem = s.getMaxDamage() - s.getDamageValue();
            if (rem > maxRemaining) {
                maxRemaining = rem;
                maxCap = s.getMaxDamage();
            }
        }
        return maxCap > 0 && maxRemaining <= maxCap * ratio;
    }

    static SimpleContainer craftableMaterialSnapshot(SimpleContainer bag, Set<Item> reserved) {
        var copy = new SimpleContainer(bag.getContainerSize());
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || s.isDamageableItem()) continue;
            if (reserved != null && reserved.contains(s.getItem())) continue;
            copy.setItem(i, s.copy());
        }
        return copy;
    }

    private static GearGoal checkCandidates(SimpleContainer bag, SimpleContainer craftBag, Planner planner,
                                            List<RankedCandidate> candidates, int currentTier,
                                            boolean strictUpgrade, boolean hasWorldTable) {
        for (var cand : candidates) {
            if (strictUpgrade ? cand.tier() <= currentTier : cand.tier() < currentTier) continue;
            GearGoal found = checkSingle(bag, craftBag, planner, cand.item(), hasWorldTable);
            if (found != null) return found;
        }
        return null;
    }

    private static GearGoal checkSingle(SimpleContainer realBag, SimpleContainer craftBag, Planner planner,
                                        Item item, boolean hasWorldTable) {
        SimpleContainer solveBag = craftBag;
        if (hasWorldTable && craftBag.countItem(Items.CRAFTING_TABLE) == 0) {
            solveBag = new SimpleContainer(craftBag.getContainerSize() + 1);
            for (int i = 0; i < craftBag.getContainerSize(); i++) {
                solveBag.setItem(i, craftBag.getItem(i).copy());
            }
            solveBag.setItem(craftBag.getContainerSize(), new ItemStack(Items.CRAFTING_TABLE, 1));
        }
        Planner.Plan plan = planner.solve(solveBag, item, 1);
        if (plan == null || !plan.possible() || !plan.gatherTasks().isEmpty()
                || plan.needsFurnace() || plan.steps().isEmpty()) {
            return null;
        }
        if (!simulatePlan(realBag, plan, hasWorldTable)) return null;
        return new GearGoal(item, item.getName(new ItemStack(item)).getString(), plan);
    }

    static boolean simulatePlan(SimpleContainer srcBag, Planner.Plan plan, boolean hasWorldTable) {
        var sim = new SimpleContainer(srcBag.getContainerSize());
        for (int i = 0; i < srcBag.getContainerSize(); i++) sim.setItem(i, srcBag.getItem(i).copy());
        boolean tableReady = hasWorldTable || sim.countItem(Items.CRAFTING_TABLE) > 0;
        for (var step : plan.steps()) {
            boolean needTable = step.recipe().station() == Planner.Station.CRAFTING_TABLE;
            if (needTable && !tableReady) return false;
            if (!Planner.executeStep(sim, step, needTable && tableReady, false)) return false;
            if (step.output() == Items.CRAFTING_TABLE) tableReady = true;
        }
        return true;
    }

    /**
     * Selects the highest-value tool, weapon, shield, armor upgrade, or spare backup pickaxe
     * that can be crafted purely from current non-reserved bag materials.
     */
    static GearGoal chooseUpgrade(SimpleContainer bag, SimpleContainer gear, Planner planner,
                                  Set<Item> reserved, boolean hasWorldTable) {
        if (bag == null || planner == null) return null;
        var craftBag = craftableMaterialSnapshot(bag, reserved);

        // 1) Primary Pickaxe (up to Iron)
        int pickTier = bestUsablePickaxeTier(bag);
        GearGoal pickGoal = checkCandidates(bag, craftBag, planner, PICKAXE_TIERS, pickTier, true, hasWorldTable);
        if (pickGoal != null) return pickGoal;

        // 2) Offhand Shield
        boolean hasShield = (gear != null && Backpack.isShield(gear.getItem(4))) || bag.countItem(Items.SHIELD) > 0;
        if (!hasShield) {
            GearGoal shieldGoal = checkSingle(bag, craftBag, planner, Items.SHIELD, hasWorldTable);
            if (shieldGoal != null) return shieldGoal;
        }

        // 3) Sword (up to Iron)
        int swordTier = bestUsableSwordTier(bag);
        GearGoal swordGoal = checkCandidates(bag, craftBag, planner, SWORD_TIERS, swordTier, true, hasWorldTable);
        if (swordGoal != null) return swordGoal;

        // 4) Armor pieces (Chest -> Legs -> Head -> Feet, Leather < Copper < Iron)
        for (int g : ARMOR_SLOT_ORDER) {
            EquipmentSlot slot = Backpack.slotForGearIndex(g);
            int curRank = bestArmorRank(bag, gear, g);
            GearGoal armorGoal = checkCandidates(bag, craftBag, planner, ARMOR_CANDIDATES.get(slot), curRank, true, hasWorldTable);
            if (armorGoal != null) return armorGoal;
        }

        // 5) Axe & Shovel
        int axeTier = bestUsableKindTier(bag, Tooling.ToolKind.AXE);
        GearGoal axeGoal = checkCandidates(bag, craftBag, planner, AXE_TIERS, axeTier, true, hasWorldTable);
        if (axeGoal != null) return axeGoal;

        int shovelTier = bestUsableKindTier(bag, Tooling.ToolKind.SHOVEL);
        if (shovelTier == 0) {
            GearGoal shovelGoal = checkCandidates(bag, craftBag, planner, SHOVEL_TIERS, 0, true, hasWorldTable);
            if (shovelGoal != null) return shovelGoal;
        }

        // 6) Spare backup Pickaxe when Kai has only 1 usable pickaxe and either it is worn or surplus materials allow.
        if (pickTier >= 2 && countUsablePickaxesAtLeast(bag, pickTier) == 1) {
            boolean worn = bestPickaxeBelowRatio(bag, pickTier, 0.65);
            boolean ampleIron = pickTier == 3 && craftBag.countItem(Items.IRON_INGOT) >= 6;
            boolean ampleStone = pickTier == 2 && craftBag.countItem(Items.COBBLESTONE) >= 6;
            boolean ampleCopper = pickTier == 2 && craftBag.countItem(Items.COPPER_INGOT) >= 6;
            if (worn || ampleIron || ampleStone || ampleCopper) {
                Item spareItem = pickTier == 3 ? Items.IRON_PICKAXE
                    : (ampleCopper && craftBag.countItem(Items.COBBLESTONE) < 3 ? Items.COPPER_PICKAXE : Items.STONE_PICKAXE);
                GearGoal spareGoal = checkSingle(bag, craftBag, planner, spareItem, hasWorldTable);
                if (spareGoal != null) return spareGoal;
            }
        }

        // 7) Craft a Bow proactively if Kai doesn't carry one and has String + Sticks.
        if (Survival.bestBowSlot(bag) < 0) {
            GearGoal bowGoal = checkSingle(bag, craftBag, planner, Items.BOW, hasWorldTable);
            if (bowGoal != null) return bowGoal;
        }
        return null;
    }

    static boolean executePlanOffline(SimpleContainer bag, Planner.Plan plan, boolean hasWorldTable) {
        if (!simulatePlan(bag, plan, hasWorldTable)) return false;
        boolean tableReady = hasWorldTable || bag.countItem(Items.CRAFTING_TABLE) > 0;
        for (var step : plan.steps()) {
            boolean needTable = step.recipe().station() == Planner.Station.CRAFTING_TABLE;
            if (!Planner.executeStep(bag, step, needTable && tableReady, false)) return false;
            if (step.output() == Items.CRAFTING_TABLE) tableReady = true;
        }
        return true;
    }

    static final class AutoCrafter {
        private int nextCheckTick;

        boolean tick(ServerPlayer p, Villager v, Backpack bp, Planner planner, Set<Item> reserved,
                     Survey survey, int now) {
            if (p == null || v == null || !v.isAlive() || bp == null || planner == null) return false;
            if (now < nextCheckTick) return false;
            nextCheckTick = now + COOLDOWN_TICKS;
            return tryCraftNow(p, v, bp, planner, reserved, survey) != null;
        }

        String tryCraftNow(ServerPlayer p, Villager v, Backpack bp, Planner planner, Set<Item> reserved,
                           Survey survey) {
            if (p == null || v == null || !v.isAlive() || bp == null || planner == null) return null;
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            boolean nearbyTable = hasNearbyTable(level, v.blockPosition());
            SimpleContainer bag = bp.storage();
            GearGoal goal = chooseUpgrade(bag, bp.gear(), planner, reserved, nearbyTable);
            if (goal == null) return null;

            if (!executeWithTemporaryTable(p, v, level, bag, goal.plan(), nearbyTable, survey)) return null;
            bp.autoEquipFromStorage(v);
            bp.syncToEntity(v);
            bp.markDirty();
            Kai.say(p, "Crafted " + goal.label() + " proactively.");
            return goal.label();
        }

        private static boolean hasNearbyTable(ServerLevel level, BlockPos center) {
            for (BlockPos pos : BlockPos.withinManhattan(center, 4, 2, 4)) {
                if (level.hasChunkAt(pos) && level.getBlockState(pos).getBlock() == Blocks.CRAFTING_TABLE) return true;
            }
            return false;
        }

        private static boolean executeWithTemporaryTable(ServerPlayer p, Villager v, ServerLevel level,
                                                         SimpleContainer bag, Planner.Plan plan,
                                                         boolean worldTableAlreadyPresent, Survey survey) {
            if (!simulatePlan(bag, plan, worldTableAlreadyPresent)) return false;
            BlockPos tempTablePos = null;
            boolean hasTable = worldTableAlreadyPresent;

            for (var step : plan.steps()) {
                boolean needTable = step.recipe().station() == Planner.Station.CRAFTING_TABLE;
                if (needTable && !hasTable) {
                    tempTablePos = tryPlaceTempTable(p, v, level, bag, survey);
                    if (tempTablePos == null) {
                        pickupTempTable(level, v, bag, tempTablePos, survey);
                        return false;
                    }
                    hasTable = true;
                }
                if (!Planner.executeStep(bag, step, hasTable, false)) {
                    pickupTempTable(level, v, bag, tempTablePos, survey);
                    return false;
                }
                if (step.output() == Items.CRAFTING_TABLE) {
                    // Wait until actually needed at Station.CRAFTING_TABLE before placing.
                }
            }
            pickupTempTable(level, v, bag, tempTablePos, survey);
            v.swing(InteractionHand.MAIN_HAND);
            return true;
        }

        private static BlockPos tryPlaceTempTable(ServerPlayer p, Villager v, ServerLevel level,
                                                  SimpleContainer bag, Survey survey) {
            if (bag.countItem(Items.CRAFTING_TABLE) <= 0) return null;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos pos = v.blockPosition().relative(dir);
                BlockPos floor = pos.below();
                if (!Wood.permitted(p, level, pos) || !level.isEmptyBlock(pos)) continue;
                if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) continue;
                if (!Miner.consumeScaffoldItem(bag, Items.CRAFTING_TABLE)) return null;
                level.setBlockAndUpdate(pos, Blocks.CRAFTING_TABLE.defaultBlockState());
                v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                if (survey != null) survey.invalidate(pos);
                return pos.immutable();
            }
            return null;
        }

        private static void pickupTempTable(ServerLevel level, Villager v, SimpleContainer bag,
                                            BlockPos tempTablePos, Survey survey) {
            if (tempTablePos == null) return;
            if (level.getBlockState(tempTablePos).getBlock() == Blocks.CRAFTING_TABLE) {
                level.destroyBlock(tempTablePos, false, v, 512);
                bag.addItem(new ItemStack(Items.CRAFTING_TABLE));
                if (survey != null) survey.invalidate(tempTablePos);
            }
        }
    }
}
