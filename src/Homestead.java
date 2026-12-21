package companion;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.animal.rabbit.Rabbit;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Self-sufficient homestead loop for Kai: harvests & replants ripe crops,
 * hunts wild adult livestock only when genuinely low on food, cooks raw food
 * & smelts ores in furnaces/smokers/blast furnaces, and shares food with a hungry player.
 */
final class Homestead {
    static final int LOW_FOOD_THRESHOLD = 6;
    static final int TARGET_READY_FOOD = 10;
    private static final int INPUT_SLOT = 0;
    private static final int FUEL_SLOT = 1;
    private static final int RESULT_SLOT = 2;
    private static final int ACTION_COOLDOWN_TICKS = 40;
    private static final int ATTACK_COOLDOWN_TICKS = 20;
    private static final int FEED_COOLDOWN_TICKS = 140;
    private static final int CRAFT_COOLDOWN_TICKS = 100;

    private static final Map<Item, Item> COOKABLE_FOODS = Map.of(
        Items.BEEF, Items.COOKED_BEEF,
        Items.PORKCHOP, Items.COOKED_PORKCHOP,
        Items.MUTTON, Items.COOKED_MUTTON,
        Items.CHICKEN, Items.COOKED_CHICKEN,
        Items.RABBIT, Items.COOKED_RABBIT,
        Items.COD, Items.COOKED_COD,
        Items.SALMON, Items.COOKED_SALMON,
        Items.POTATO, Items.BAKED_POTATO,
        Items.KELP, Items.DRIED_KELP
    );

    private static final Map<Item, Item> SMELTABLE_ORES = Map.of(
        Items.RAW_IRON, Items.IRON_INGOT,
        Items.RAW_COPPER, Items.COPPER_INGOT,
        Items.RAW_GOLD, Items.GOLD_INGOT,
        Items.IRON_ORE, Items.IRON_INGOT,
        Items.DEEPSLATE_IRON_ORE, Items.IRON_INGOT,
        Items.COPPER_ORE, Items.COPPER_INGOT,
        Items.DEEPSLATE_COPPER_ORE, Items.COPPER_INGOT,
        Items.GOLD_ORE, Items.GOLD_INGOT,
        Items.DEEPSLATE_GOLD_ORE, Items.GOLD_INGOT
    );

    private static final Map<Block, Item> CROP_SEEDS = Map.of(
        Blocks.WHEAT, Items.WHEAT_SEEDS,
        Blocks.CARROTS, Items.CARROT,
        Blocks.POTATOES, Items.POTATO,
        Blocks.BEETROOTS, Items.BEETROOT_SEEDS
    );

    private Homestead() {}

    static boolean isRawFood(Item item) {
        return item != null && COOKABLE_FOODS.containsKey(item);
    }

    static boolean isSmeltableOre(Item item) {
        return item != null && SMELTABLE_ORES.containsKey(item);
    }

    static Item cookedOutputFor(Item input) {
        return input == null ? null : COOKABLE_FOODS.get(input);
    }

    static Item smeltedOutputFor(Item input) {
        if (input == null) return null;
        Item food = COOKABLE_FOODS.get(input);
        return food != null ? food : SMELTABLE_ORES.get(input);
    }

    static int countReadyFood(SimpleContainer bag) {
        if (bag == null) return 0;
        int total = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && Survival.isSafeFood(s)) total += s.getCount();
        }
        return total;
    }

    static int countRawCookableFood(SimpleContainer bag) {
        if (bag == null) return 0;
        int total = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && isRawFood(s.getItem())) total += s.getCount();
        }
        return total;
    }

    static int countSmeltableOres(SimpleContainer bag) {
        if (bag == null) return 0;
        int total = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && isSmeltableOre(s.getItem())) total += s.getCount();
        }
        return total;
    }

    static int fuelBurnOps(Item item) {
        if (item == Items.COAL || item == Items.CHARCOAL) return 8;
        if (item == Items.BLAZE_ROD) return 12;
        if (item == Items.COAL_BLOCK) return 80;
        if (Wood.RECIPES.containsValue(item)) return 1;
        return 0;
    }

    /**
     * Picks the best safe fuel slot respecting {@code reserved} items and preserving
     * Kai's last coal piece for emergency cave torches unless torches >= 4.
     */
    static int selectFuelSlot(SimpleContainer bag, Map<Item, Integer> reserved, boolean urgentFood) {
        if (bag == null) return -1;
        int coalReserve = bag.countItem(Items.TORCH) < 4 ? 1 : 0;

        int bestCoal = -1;
        int bestPlanks = -1;
        int totalPlanks = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty()) continue;
            Item item = s.getItem();
            if (Wood.RECIPES.containsValue(item)) totalPlanks += s.getCount();
        }

        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty()) continue;
            Item item = s.getItem();
            int avail = Survival.availableSurplus(bag, item, reserved);
            if (avail <= 0) continue;

            if (item == Items.COAL || item == Items.CHARCOAL) {
                int totalThis = bag.countItem(item);
                if (totalThis - Math.max(coalReserve, reserved != null ? reserved.getOrDefault(item, 0) : 0) > 0) {
                    if (item == Items.CHARCOAL || bestCoal < 0) bestCoal = i;
                }
            } else if (urgentFood && Wood.RECIPES.containsValue(item) && totalPlanks > 8 && bestPlanks < 0) {
                bestPlanks = i;
            }
        }
        return bestCoal >= 0 ? bestCoal : bestPlanks;
    }

    static boolean needsFoodHelp(ServerPlayer p) {
        if (!p.isAlive() || p.isSpectator() || p.isCreative() || p.isUsingItem()) return false;
        if (p.getFoodData().getFoodLevel()>14 && !(p.getHealth()<p.getMaxHealth()-4 && p.getFoodData().needsFood())) return false;
        var inventory=p.getInventory();
        for(int i=0;i<inventory.getContainerSize();i++)
            if(Survival.isSafeFood(inventory.getItem(i))) return false;
        return inventory.getFreeSlot()>=0;
    }

    /**
     * Chooses the best safe food slot to share with a hungry player while holding back
     * at least 1 bite for Kai unless the player is critically hungry/hurt.
     */
    static int chooseFeedPlayerSlot(SimpleContainer bag, int playerFoodLevel, float playerHealth,
                                    float playerMaxHealth, Map<Item, Integer> reserved) {
        if (bag == null) return -1;
        boolean playerCritical = playerFoodLevel <= 8 || (playerHealth < playerMaxHealth - 6.0f && playerFoodLevel <= 15);
        int totalReady = countReadyFood(bag);
        if (totalReady == 0 || (totalReady <= 1 && !playerCritical)) return -1;

        int bestSlot = -1;
        int bestNutrition = -1;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || !Survival.isSafeFood(s)) continue;
            if (Survival.availableSurplus(bag, s.getItem(), reserved) <= 0) continue;
            net.minecraft.world.food.FoodProperties fp = s.get(net.minecraft.core.component.DataComponents.FOOD);
            int nutrition = fp != null ? fp.nutrition() : 1;
            if (nutrition > bestNutrition) {
                bestNutrition = nutrition;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    /**
     * Converts spare wheat (3 -> 1 Bread) when a Crafting Table is reachable or carried.
     */
    static boolean tryCraftBreadOffline(SimpleContainer bag, Map<Item, Integer> reserved, boolean hasTable) {
        if (bag == null || !hasTable) return false;
        if (Survival.availableSurplus(bag, Items.WHEAT, reserved) < 3) return false;
        if (!bag.canAddItem(new ItemStack(Items.BREAD, 1))) return false;
        int removed = 0;
        var staged = new SimpleContainer(bag.getContainerSize());
        for (int i = 0; i < bag.getContainerSize(); i++) staged.setItem(i, bag.getItem(i).copy());
        for (int i = 0; i < staged.getContainerSize() && removed < 3; i++) {
            ItemStack s = staged.getItem(i);
            if (s.isEmpty() || s.getItem() != Items.WHEAT) continue;
            int take = Math.min(s.getCount(), 3 - removed);
            staged.removeItem(i, take);
            removed += take;
        }
        if (removed < 3) return false;
        if (!staged.addItem(new ItemStack(Items.BREAD, 1)).isEmpty()) return false;
        for (int i = 0; i < bag.getContainerSize(); i++) bag.setItem(i, staged.getItem(i));
        return true;
    }

    static Item cropSeedFor(Block block) {
        return block == null ? null : CROP_SEEDS.get(block);
    }

    static boolean isHarvestableCropState(BlockState state) {
        if (state == null) return false;
        Block b = state.getBlock();
        if (b instanceof CropBlock crop) return crop.isMaxAge(state);
        return b == Blocks.SWEET_BERRY_BUSH && state.getValue(SweetBerryBushBlock.AGE) >= SweetBerryBushBlock.MAX_AGE;
    }

    static boolean isAdultLivestockEntity(Entity e, boolean enclosedNearHome) {
        if (e == null || !e.isAlive() || enclosedNearHome) return false;
        if (e.hasCustomName()) return false;
        if (e instanceof Mob m && m.isLeashed()) return false;
        boolean foodAnimal = e instanceof Cow || e instanceof Pig || e instanceof Sheep
            || e instanceof Chicken || e instanceof Rabbit;
        if (!foodAnimal) return false;
        return !((LivingEntity) e).isBaby();
    }

    static boolean furnaceAcceptsInput(Block block, Item item) {
        if (item == null || (!isRawFood(item) && !isSmeltableOre(item))) return false;
        if (block == Blocks.SMOKER) return isRawFood(item);
        if (block == Blocks.BLAST_FURNACE) return isSmeltableOre(item);
        return block == Blocks.FURNACE;
    }

    static final class Controller {
        private final Set<BlockPos> managedFurnaces = new HashSet<>();
        private BlockPos tempFurnacePos;
        private UUID huntTargetId;
        private int huntDeadline;
        private int nextAttackTick;
        private int nextScanTick;
        private int nextFeedTick;
        private int nextCraftTick;

        boolean isTempFurnaceActive() { return tempFurnacePos != null; }

        boolean hasActiveSmelting(ServerLevel level, BlockPos here, BlockPos homePos) {
            if (tempFurnacePos != null) return true;
            if (level == null || here == null) return false;
            for (BlockPos pos : findNearbyFurnaces(level, here, homePos)) {
                if (!(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity be)) continue;
                if (managedFurnaces.contains(pos) && (!be.getItem(INPUT_SLOT).isEmpty() || !be.getItem(RESULT_SLOT).isEmpty())) {
                    return true;
                }
            }
            return false;
        }

        void reset(ServerLevel level, Villager v, SimpleContainer bag, Survey survey) {
            if (level != null && v != null && bag != null) {
                recoverTempFurnace(level, v, bag, survey);
            }
            huntTargetId = null;
            huntDeadline = 0;
        }

        boolean tick(ServerPlayer p, Villager v, Backpack bp, Doors.PassageController doors,
                     BlockPos homePos, Survey survey, int now, boolean allowMove, boolean busyOnOtherTask) {
            if (p == null || v == null || !v.isAlive() || bp == null) return false;
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            SimpleContainer bag = bp.storage();
            boolean sameDim = p.level() == level;

            boolean retractFurnace = tempFurnacePos != null && (busyOnOtherTask || !sameDim
                || (allowMove && v.blockPosition().distSqr(tempFurnacePos) > 16 * 16)
                || (sameDim && v.distanceTo(p) > 15.0));
            if (retractFurnace) {
                recoverTempFurnace(level, v, bag, survey);
                bp.flushIfDirty();
                huntTargetId = null;
                return false;
            }
            if (busyOnOtherTask) {
                huntTargetId = null;
                return false;
            }

            // 1) Share ready food when a nearby player is hungry or hurting.
            if (sameDim && tryFeedHungryPlayer(p, v, bp, doors, now, allowMove)) {
                return true;
            }

            // 2) Tend furnaces: collect finished food/ingots, load raw meat/ores, or use placed furnace.
            if (tickFurnaces(p, v, level, bp, doors, homePos, survey, now, allowMove)) {
                return true;
            }

            // 3) Craft bread when Kai holds >= 3 wheat near a crafting table (or carrying one).
            if (now >= nextCraftTick && tryCraftBreadInWorld(p, v, level, bp, survey, now)) {
                nextCraftTick = now + CRAFT_COOLDOWN_TICKS;
                bp.markDirty();
                return false;
            }

            if (!allowMove) return false;

            // 4) Harvest mature farm crops (and replant seeds) when food stock is below target or at home.
            if (HomeChest.emptySlots(bag) >= 2 && (countReadyFood(bag) < TARGET_READY_FOOD
                    || (homePos != null && v.blockPosition().distSqr(homePos) <= 24 * 24))) {
                if (tickCrops(p, v, level, bp, doors, homePos, survey, now)) {
                    return true;
                }
            }

            // 5) Hunt wild adult food animals only if both ready and raw food stores are genuinely low.
            if (HomeChest.emptySlots(bag) >= 2
                    && countReadyFood(bag) + countRawCookableFood(bag) < LOW_FOOD_THRESHOLD) {
                return tickHunt(p, v, level, bp, doors, homePos, now);
            }
            huntTargetId = null;
            return false;
        }

        boolean tryFeedHungryPlayer(ServerPlayer p, Villager v, Backpack bp, Doors.PassageController doors,
                                            int now, boolean allowMove) {
            return tryFeedHungryPlayer(p,v,bp,doors,now,allowMove,Map.of());
        }

        boolean tryFeedHungryPlayer(ServerPlayer p,Villager v,Backpack bp,Doors.PassageController doors,
                                    int now,boolean allowMove,Map<Item,Integer> reserved) {
            if (now<nextFeedTick || p.level()!=v.level() || !needsFoodHelp(p)) return false;
            int foodLevel=p.getFoodData().getFoodLevel();
            SimpleContainer bag = bp.storage();
            int slot = chooseFeedPlayerSlot(bag, foodLevel, p.getHealth(), p.getMaxHealth(), reserved);
            if (slot < 0) return false;

            double dist = v.distanceTo(p);
            if (dist > 3.6) {
                if (!allowMove || dist > 12.0) return false;
                if (doors != null) doors.preparePath(p, v, p.blockPosition(), now);
                v.getNavigation().moveTo(p, 0.85);
                return true;
            }

            if (!v.hasLineOfSight(p)) return false;
            ItemStack src = bag.getItem(slot);
            if (src.isEmpty()) return false;
            int shareCount = (foodLevel <= 8 && src.getCount() >= 2 && countReadyFood(bag) >= 3) ? 2 : 1;
            shareCount=Math.min(shareCount,Survival.availableSurplus(bag,src.getItem(),reserved));
            if (shareCount<=0) return false;
            ItemStack gift = src.copyWithCount(shareCount);
            String foodName = gift.getItem().getName(gift).getString();
            int given = giveToPlayer(p, gift);
            if (given <= 0) return false;

            bag.removeItem(slot, given);
            bp.markDirty();
            nextFeedTick = now + FEED_COOLDOWN_TICKS;
            v.getLookControl().setLookAt(p, 30, 30);
            v.swing(InteractionHand.MAIN_HAND);
            p.level().playSound(null, p.getX(), p.getY(), p.getZ(),
                SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.35f, 1.1f);
            Kai.say(p, "You look hungry—I shared " + given + " x " + foodName + " with you.");
            return false;
        }

        private static int giveToPlayer(ServerPlayer p, ItemStack gift) {
            var inv = p.getInventory();
            int original = gift.getCount();
            while (!gift.isEmpty()) {
                int mergeSlot = inv.getSlotWithRemainingSpace(gift);
                if (mergeSlot >= 0) {
                    ItemStack cur = inv.getItem(mergeSlot);
                    int add = Math.min(gift.getCount(), cur.getMaxStackSize() - cur.getCount());
                    if (add <= 0) break;
                    cur.grow(add);
                    gift.shrink(add);
                    inv.setChanged();
                } else {
                    int freeSlot = inv.getFreeSlot();
                    if (freeSlot < 0) break;
                    inv.setItem(freeSlot, gift.split(gift.getCount()));
                }
            }
            return original - gift.getCount();
        }

        private boolean tickFurnaces(ServerPlayer p, Villager v, ServerLevel level, Backpack bp,
                                     Doors.PassageController doors, BlockPos homePos, Survey survey,
                                     int now, boolean allowMove) {
            SimpleContainer bag = bp.storage();
            boolean urgentFood = countReadyFood(bag) < LOW_FOOD_THRESHOLD;
            int rawFood = countRawCookableFood(bag);
            int rawOres = countSmeltableOres(bag);

            // Reclaim finished outputs or keep feeding managed/nearby furnaces.
            List<BlockPos> furnaces = findNearbyFurnaces(level, v.blockPosition(), homePos);
            BlockPos collectTarget = null;
            for (BlockPos pos : furnaces) {
                if (!(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity be)) continue;
                ItemStack res = be.getItem(RESULT_SLOT);
                if (res.isEmpty()) continue;
                boolean isOurs = pos.equals(tempFurnacePos) || managedFurnaces.contains(pos);
                boolean finishedIdleOutput = be.getItem(INPUT_SLOT).isEmpty() && smeltedOutputFor(res.getItem()) == null
                    && (isCookedOrIngot(res.getItem()));
                if ((isOurs || finishedIdleOutput) && bag.canAddItem(res.copyWithCount(1))) {
                    collectTarget = pos;
                    break;
                }
            }

            if (collectTarget != null) {
                if (v.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(collectTarget)) <= 3.6) {
                    collectFromFurnace(p, v, level, bp, collectTarget, survey);
                    return false;
                }
                if (allowMove) {
                    if (doors != null) doors.preparePath(p, v, collectTarget, now);
                    v.getNavigation().moveTo(collectTarget.getX() + 0.5, collectTarget.getY(), collectTarget.getZ() + 0.5, 0.78);
                    return true;
                }
            }

            // Reclaim temporary furnace once completely empty.
            if (tempFurnacePos != null && level.hasChunkAt(tempFurnacePos)
                    && level.getBlockEntity(tempFurnacePos) instanceof AbstractFurnaceBlockEntity be) {
                if (be.getItem(INPUT_SLOT).isEmpty() && be.getItem(RESULT_SLOT).isEmpty()) {
                    recoverTempFurnace(level, v, bag, survey);
                    bp.markDirty();
                    return false;
                }
                if (v.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(tempFurnacePos)) > 3.6
                        && allowMove) {
                    if (doors != null) doors.preparePath(p, v, tempFurnacePos, now);
                    v.getNavigation().moveTo(tempFurnacePos.getX() + 0.5, tempFurnacePos.getY(), tempFurnacePos.getZ() + 0.5, 0.75);
                    return true;
                }
                // Wait briefly right beside our active temporary furnace while food/ores finish smelting.
                v.getLookControl().setLookAt(tempFurnacePos.getX() + 0.5, tempFurnacePos.getY() + 0.5, tempFurnacePos.getZ() + 0.5);
                return allowMove && p.level() == level && v.distanceTo(p) <= 11.0;
            }

            if (now < nextScanTick) return false;
            if (rawFood == 0 && rawOres == 0) return false;
            int fuelSlot = selectFuelSlot(bag, Map.of(), urgentFood);
            if (fuelSlot < 0) return false;

            boolean prioritizeFood = rawFood > 0 && (urgentFood || rawOres == 0);
            int inputSlot = findSmeltableSlot(bag, prioritizeFood);
            if (inputSlot < 0) return false;
            Item inputItem = bag.getItem(inputSlot).getItem();

            BlockPos chosenFurnace = chooseFurnaceFor(level, furnaces, v.blockPosition(), inputItem);
            if (chosenFurnace != null) {
                if (v.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(chosenFurnace)) <= 3.6) {
                    loadFurnace(p, v, level, bp, chosenFurnace, inputSlot, urgentFood);
                    nextScanTick = now + ACTION_COOLDOWN_TICKS;
                    return false;
                }
                if (allowMove) {
                    if (doors != null) doors.preparePath(p, v, chosenFurnace, now);
                    v.getNavigation().moveTo(chosenFurnace.getX() + 0.5, chosenFurnace.getY(), chosenFurnace.getZ() + 0.5, 0.78);
                    return true;
                }
            }

            // No world furnace nearby: use/craft a temporary Furnace when stationary near home or player.
            boolean safeToPlace = allowMove && p.level() == level && v.distanceTo(p) <= 9.0
                && (urgentFood || rawOres >= 2) && (v.distanceToSqr(p) <= 64.0 || (homePos != null && v.blockPosition().distSqr(homePos) <= 20 * 20));
            if (safeToPlace && tempFurnacePos == null) {
                if (bag.countItem(Items.FURNACE) == 0 && bag.countItem(Items.COBBLESTONE) >= 11) {
                    if (!craftFurnaceIfPossible(p, v, level, bag, survey)) return false;
                }
                if (bag.countItem(Items.FURNACE) > 0 && selectFuelSlot(bag, Map.of(), urgentFood) >= 0) {
                    BlockPos placed = tryPlaceTemporaryBlock(p, v, level, bag, Blocks.FURNACE, Items.FURNACE, survey);
                    if (placed != null) {
                        tempFurnacePos = placed;
                        managedFurnaces.add(placed);
                        loadFurnace(p, v, level, bp, placed, findSmeltableSlot(bag, prioritizeFood), urgentFood);
                        nextScanTick = now + ACTION_COOLDOWN_TICKS;
                        return false;
                    }
                }
            }
            return false;
        }

        private boolean craftFurnaceIfPossible(ServerPlayer p, Villager v, ServerLevel level,
                                               SimpleContainer bag, Survey survey) {
            boolean nearbyTable = hasNearbyBlock(level, v.blockPosition(), Blocks.CRAFTING_TABLE);
            if (!nearbyTable && bag.countItem(Items.CRAFTING_TABLE) <= 0) return false;
            BlockPos placedTable = null;
            if (!nearbyTable) {
                placedTable = tryPlaceTemporaryBlock(p, v, level, bag, Blocks.CRAFTING_TABLE, Items.CRAFTING_TABLE, survey);
                if (placedTable == null) return false;
            }
            if (consumeItemCount(bag, Items.COBBLESTONE, 8) == 8) {
                bag.addItem(new ItemStack(Items.FURNACE, 1));
            }
            if (placedTable != null && level.getBlockState(placedTable).getBlock() == Blocks.CRAFTING_TABLE) {
                level.destroyBlock(placedTable, false, v, 512);
                bag.addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
                if (survey != null) survey.invalidate(placedTable);
            }
            return bag.countItem(Items.FURNACE) > 0;
        }

        private void loadFurnace(ServerPlayer p, Villager v, ServerLevel level, Backpack bp, BlockPos pos,
                                 int inputSlot, boolean urgentFood) {
            if (inputSlot < 0 || !level.hasChunkAt(pos)) return;
            if (!(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity be)) return;
            SimpleContainer bag = bp.storage();
            ItemStack bagInput = bag.getItem(inputSlot);
            if (bagInput.isEmpty()) return;

            Block furnaceBlock = level.getBlockState(pos).getBlock();
            if (!furnaceAcceptsInput(furnaceBlock, bagInput.getItem())) return;

            ItemStack slotIn = be.getItem(INPUT_SLOT);
            if (!slotIn.isEmpty() && (!ItemStack.isSameItemSameComponents(slotIn, bagInput)
                    || slotIn.getCount() >= slotIn.getMaxStackSize())) {
                return;
            }

            int space = slotIn.isEmpty() ? bagInput.getMaxStackSize() : slotIn.getMaxStackSize() - slotIn.getCount();
            int moveCount = Math.min(space, Math.min(bagInput.getCount(), 16));
            if (moveCount <= 0) return;

            if (be.getItem(FUEL_SLOT).isEmpty()) {
                int fuelSlot = selectFuelSlot(bag, Map.of(), urgentFood);
                if (fuelSlot < 0) return;
                ItemStack fuelStack = bag.getItem(fuelSlot);
                int ops = Math.max(1, fuelBurnOps(fuelStack.getItem()));
                int fuelNeeded = Math.max(1, (moveCount + ops - 1) / ops);
                int moveFuel = Math.min(fuelStack.getCount(), fuelNeeded);
                if (fuelStack.getItem() == Items.COAL || fuelStack.getItem() == Items.CHARCOAL) {
                    int keep = bag.countItem(Items.TORCH) < 4 ? 1 : 0;
                    int safeAvail = Math.max(0, bag.countItem(fuelStack.getItem()) - keep);
                    if (safeAvail <= 0) return;
                    moveFuel = Math.min(moveFuel, safeAvail);
                }
                ItemStack fuelCopy = fuelStack.copyWithCount(moveFuel);
                bag.removeItem(fuelSlot, moveFuel);
                be.setItem(FUEL_SLOT, fuelCopy);
            }

            ItemStack added = bagInput.copyWithCount(moveCount);
            bag.removeItem(inputSlot, moveCount);
            if (slotIn.isEmpty()) {
                be.setItem(INPUT_SLOT, added);
            } else {
                slotIn.grow(moveCount);
                be.setItem(INPUT_SLOT, slotIn);
            }
            be.setChanged();
            managedFurnaces.add(pos.immutable());
            bp.markDirty();
            v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
            v.swing(InteractionHand.MAIN_HAND);
            String inName = added.getItem().getName(added).getString();
            Kai.say(p, "Started smelting " + moveCount + " x " + inName + ".");
        }

        private void collectFromFurnace(ServerPlayer p, Villager v, ServerLevel level, Backpack bp,
                                        BlockPos pos, Survey survey) {
            if (!level.hasChunkAt(pos) || !(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity be)) return;
            ItemStack res = be.getItem(RESULT_SLOT);
            if (res.isEmpty()) return;
            SimpleContainer bag = bp.storage();
            ItemStack moved = res.copy();
            int before = moved.getCount();
            ItemStack leftover = bag.addItem(moved);
            int taken = before - leftover.getCount();
            if (taken <= 0) return;

            be.setItem(RESULT_SLOT, leftover);
            be.setChanged();
            bp.markDirty();
            v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
            v.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                SoundEvents.ITEM_PICKUP, SoundSource.BLOCKS, 0.3f, 1.2f);
            Kai.say(p, "Collected " + taken + " x " + res.getItem().getName(res).getString() + " from the furnace.");
            if (pos.equals(tempFurnacePos) && be.getItem(INPUT_SLOT).isEmpty() && be.getItem(RESULT_SLOT).isEmpty()) {
                recoverTempFurnace(level, v, bag, survey);
            }
        }

        private void recoverTempFurnace(ServerLevel level, Villager v, SimpleContainer bag, Survey survey) {
            if (tempFurnacePos == null) return;
            BlockPos pos = tempFurnacePos;
            tempFurnacePos = null;
            managedFurnaces.remove(pos);
            if (!level.hasChunkAt(pos)) return;
            if (level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity be) {
                for (int slot = 0; slot <= RESULT_SLOT; slot++) {
                    ItemStack st = be.getItem(slot);
                    if (st.isEmpty()) continue;
                    ItemStack rem = bag.addItem(st.copy());
                    be.setItem(slot, rem);
                    if (!rem.isEmpty()) Block.popResource(level, pos, rem);
                }
                be.setChanged();
            }
            if (level.getBlockState(pos).getBlock() == Blocks.FURNACE) {
                level.destroyBlock(pos, false, v, 512);
                ItemStack leftover = bag.addItem(new ItemStack(Items.FURNACE, 1));
                if (!leftover.isEmpty()) Block.popResource(level, pos, leftover);
                if (survey != null) survey.invalidate(pos);
            }
        }

        private boolean tryCraftBreadInWorld(ServerPlayer p, Villager v, ServerLevel level,
                                             Backpack bp, Survey survey, int now) {
            SimpleContainer bag = bp.storage();
            if (bag.countItem(Items.WHEAT) < 3) return false;
            boolean hasTable = hasNearbyBlock(level, v.blockPosition(), Blocks.CRAFTING_TABLE);
            BlockPos temp = null;
            if (!hasTable && bag.countItem(Items.CRAFTING_TABLE) > 0) {
                temp = tryPlaceTemporaryBlock(p, v, level, bag, Blocks.CRAFTING_TABLE, Items.CRAFTING_TABLE, survey);
                hasTable = temp != null;
            }
            boolean crafted = tryCraftBreadOffline(bag, Map.of(), hasTable);
            if (temp != null && level.getBlockState(temp).getBlock() == Blocks.CRAFTING_TABLE) {
                level.destroyBlock(temp, false, v, 512);
                bag.addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
                if (survey != null) survey.invalidate(temp);
            }
            if (crafted) {
                v.swing(InteractionHand.MAIN_HAND);
                Kai.say(p, "Baked fresh Bread from wheat.");
            }
            return crafted;
        }

        private boolean tickCrops(ServerPlayer p, Villager v, ServerLevel level, Backpack bp,
                                  Doors.PassageController doors, BlockPos homePos, Survey survey, int now) {
            if (now < nextScanTick) return false;
            BlockPos cropPos = findNearestMatureCrop(p, v, level, homePos);
            if (cropPos == null) return false;

            if (v.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(cropPos)) > 3.2) {
                if (doors != null) doors.preparePath(p, v, cropPos, now);
                v.getNavigation().moveTo(cropPos.getX() + 0.5, cropPos.getY(), cropPos.getZ() + 0.5, 0.75);
                return true;
            }

            return harvest(p,v,level,bp,cropPos,survey,now);
        }

        boolean harvest(ServerPlayer p,Villager v,ServerLevel level,Backpack bp,BlockPos cropPos,Survey survey,int now) {
            if (!level.hasChunkAt(cropPos) || !Wood.permitted(p,level,cropPos)
                    || !isHarvestableCropState(level.getBlockState(cropPos))
                    || v.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(cropPos))>3.2
                    || Miner.hasAdjacentLava(Miner.serverWorld(level),cropPos)) return false;
            BlockState state = level.getBlockState(cropPos);
            Block block = state.getBlock();
            v.getNavigation().stop();
            v.getLookControl().setLookAt(cropPos.getX() + 0.5, cropPos.getY() + 0.3, cropPos.getZ() + 0.5);
            v.swing(InteractionHand.MAIN_HAND);

            SimpleContainer bag = bp.storage();
            if (block == Blocks.SWEET_BERRY_BUSH) {
                if (!level.setBlock(cropPos,state.setValue(SweetBerryBushBlock.AGE,1),Block.UPDATE_CLIENTS)) return false;
                int count = 2 + level.getRandom().nextInt(2);
                ItemStack leftover = bag.addItem(new ItemStack(Items.SWEET_BERRIES, count));
                if (!leftover.isEmpty()) Block.popResource(level, cropPos, leftover);

                level.playSound(null, cropPos, SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES, SoundSource.BLOCKS, 0.9f, 1.0f);
                if (survey != null) survey.invalidate(cropPos);
                nextScanTick = now + 20;
                bp.markDirty();
                return true;
            }

            if (!(block instanceof CropBlock crop)) return false;
            List<ItemStack> drops = Block.getDrops(state, level, cropPos, null, v, ItemStack.EMPTY);
            if (!level.destroyBlock(cropPos,false,v,512)) return false;
            for (ItemStack drop : drops) {
                if (drop.isEmpty()) continue;
                ItemStack rem = bag.addItem(drop.copy());
                if (!rem.isEmpty()) Block.popResource(level, cropPos, rem);
            }

            Item seed = cropSeedFor(block);
            if (seed != null && level.getBlockState(cropPos.below()).getBlock() == Blocks.FARMLAND
                    && Miner.consumeScaffoldItem(bag, seed)) {
                level.setBlockAndUpdate(cropPos, crop.getStateForAge(0));
            }
            if (survey != null) survey.invalidate(cropPos);
            nextScanTick = now + 20;
            bp.markDirty();
            return true;
        }

        private BlockPos findNearestMatureCrop(ServerPlayer p, Villager v, ServerLevel level, BlockPos homePos) {
            BlockPos here = v.blockPosition();
            BlockPos best = null;
            double bestDistSq = Double.POSITIVE_INFINITY;
            var world = Miner.serverWorld(level);
            for (BlockPos pos : BlockPos.withinManhattan(here, 8, 3, 8)) {
                if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) continue;
                BlockState st = level.getBlockState(pos);
                if (!isHarvestableCropState(st)) continue;
                if (Miner.hasAdjacentLava(world, pos)) continue;
                if (p.level() == level && pos.distSqr(p.blockPosition()) > 18 * 18
                        && (homePos == null || pos.distSqr(homePos) > 24 * 24)) continue;
                double dSq = pos.distSqr(here);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = pos.immutable();
                }
            }
            return best;
        }

        private boolean tickHunt(ServerPlayer p, Villager v, ServerLevel level, Backpack bp,
                                 Doors.PassageController doors, BlockPos homePos, int now) {
            LivingEntity target = null;
            if (huntTargetId != null && now < huntDeadline && level.getEntity(huntTargetId) instanceof LivingEntity le
                    && isAdultLivestockEntity(le, isLikelyPennedAtHome(level, le, homePos))
                    && v.distanceTo(le) <= 16.0) {
                target = le;
            }
            if (target == null) {
                if (now < nextScanTick) return false;
                nextScanTick = now + ACTION_COOLDOWN_TICKS;
                target = findNearestHuntTarget(p, v, level, homePos);
                if (target == null) {
                    huntTargetId = null;
                    return false;
                }
                huntTargetId = target.getUUID();
                huntDeadline = now + 200;
            }

            SimpleContainer bag = bp.storage();
            double dist = v.distanceTo(target);
            v.getLookControl().setLookAt(target, 30, 30);
            int weaponSlot = Survival.bestWeaponSlot(bag);
            ItemStack weapon = weaponSlot >= 0 ? bag.getItem(weaponSlot) : ItemStack.EMPTY;

            if (dist <= 2.8) {
                v.getNavigation().stop();
                v.setItemSlot(EquipmentSlot.MAINHAND, weapon.isEmpty() ? ItemStack.EMPTY : weapon.copy());
                if (now >= nextAttackTick) {
                    nextAttackTick = now + ATTACK_COOLDOWN_TICKS;
                    v.swing(InteractionHand.MAIN_HAND);
                    float damage = Survival.weaponDamage(weapon.getItem());
                    if (target.hurtServer(level, level.damageSources().mobAttack(v), damage)) {
                        Wood.damageTool(bag, weaponSlot);
                        bp.markDirty();
                    }
                    if (!target.isAlive()) {
                        huntTargetId = null;
                    }
                }
                return true;
            }

            v.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            if (doors != null) doors.preparePath(p, v, target.blockPosition(), now);
            v.getNavigation().moveTo(target, 0.85);
            return true;
        }

        private static LivingEntity findNearestHuntTarget(ServerPlayer p, Villager v, ServerLevel level, BlockPos homePos) {
            AABB box = v.getBoundingBox().inflate(14.0, 5.0, 14.0);
            LivingEntity best = null;
            double bestDistSq = Double.POSITIVE_INFINITY;
            for (Entity ent : level.getEntities(v, box, e -> isAdultLivestockEntity(e, isLikelyPennedAtHome(level, e, homePos)))) {
                LivingEntity animal = (LivingEntity) ent;
                if (p.level() == level && animal.distanceTo(p) > 18.0) continue;
                if (!v.hasLineOfSight(animal) && animal.distanceTo(v) > 6.0) continue;
                double dSq = animal.distanceToSqr(v);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = animal;
                }
            }
            return best;
        }

        private static boolean isLikelyPennedAtHome(ServerLevel level, Entity e, BlockPos homePos) {
            if (homePos == null || e.blockPosition().distSqr(homePos) > 24 * 24) return false;
            BlockPos ep = e.blockPosition();
            for (BlockPos scan : BlockPos.withinManhattan(ep, 3, 1, 3)) {
                if (!level.hasChunkAt(scan)) continue;
                Block b = level.getBlockState(scan).getBlock();
                if (b instanceof FenceBlock || b instanceof FenceGateBlock || b instanceof WallBlock) return true;
            }
            return false;
        }

        private static List<BlockPos> findNearbyFurnaces(ServerLevel level, BlockPos here, BlockPos homePos) {
            var found = new LinkedHashSet<BlockPos>();
            for (BlockPos pos : BlockPos.withinManhattan(here, 8, 3, 8)) {
                if (level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity) {
                    found.add(pos.immutable());
                }
            }
            if (homePos != null && homePos.distSqr(here) <= 18 * 18) {
                for (BlockPos pos : BlockPos.withinManhattan(homePos, 8, 3, 8)) {
                    if (level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity) {
                        found.add(pos.immutable());
                    }
                }
            }
            return new ArrayList<>(found);
        }

        private static BlockPos chooseFurnaceFor(ServerLevel level, List<BlockPos> candidates, BlockPos here, Item inputItem) {
            BlockPos best = null;
            int bestScore = Integer.MAX_VALUE;
            for (BlockPos pos : candidates) {
                Block block = level.getBlockState(pos).getBlock();
                if (!furnaceAcceptsInput(block, inputItem)) continue;
                if (!(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity be)) continue;
                ItemStack curIn = be.getItem(INPUT_SLOT);
                if (!curIn.isEmpty() && curIn.getItem() != inputItem) continue;
                int bonus = (block == Blocks.SMOKER || block == Blocks.BLAST_FURNACE) ? -20 : 0;
                int score = (int) pos.distSqr(here) + bonus;
                if (score < bestScore) {
                    bestScore = score;
                    best = pos;
                }
            }
            return best;
        }

        private static int findSmeltableSlot(SimpleContainer bag, boolean preferFood) {
            int fallback = -1;
            for (int i = 0; i < bag.getContainerSize(); i++) {
                ItemStack s = bag.getItem(i);
                if (s.isEmpty()) continue;
                boolean food = isRawFood(s.getItem());
                boolean ore = isSmeltableOre(s.getItem());
                if (!food && !ore) continue;
                if (preferFood ? food : ore) return i;
                if (fallback < 0) fallback = i;
            }
            return fallback;
        }

        private static boolean isCookedOrIngot(Item item) {
            return COOKABLE_FOODS.containsValue(item) || SMELTABLE_ORES.containsValue(item);
        }

        private static boolean hasNearbyBlock(ServerLevel level, BlockPos center, Block target) {
            for (BlockPos pos : BlockPos.withinManhattan(center, 4, 2, 4)) {
                if (level.hasChunkAt(pos) && level.getBlockState(pos).getBlock() == target) return true;
            }
            return false;
        }

        private static BlockPos tryPlaceTemporaryBlock(ServerPlayer p, Villager v, ServerLevel level,
                                                       SimpleContainer bag, Block block, Item item, Survey survey) {
            if (bag.countItem(item) <= 0) return null;
            BlockPos here = v.blockPosition();
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos pos = here.relative(dir);
                BlockPos floor = pos.below();
                if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) continue;
                BlockState cur = level.getBlockState(pos);
                if (!cur.isAir() && (!cur.canBeReplaced() || !cur.getFluidState().isEmpty())) continue;
                if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) continue;
                if (!Miner.consumeScaffoldItem(bag, item)) return null;
                level.setBlockAndUpdate(pos, block.defaultBlockState());
                v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                if (survey != null) survey.invalidate(pos);
                return pos.immutable();
            }
            return null;
        }

        private static int consumeItemCount(SimpleContainer bag, Item item, int target) {
            if (bag.countItem(item) < target) return 0;
            int removed = 0;
            for (int i = 0; i < bag.getContainerSize() && removed < target; i++) {
                ItemStack s = bag.getItem(i);
                if (s.isEmpty() || s.getItem() != item) continue;
                int take = Math.min(s.getCount(), target - removed);
                bag.removeItem(i, take);
                removed += take;
            }
            return removed;
        }
    }
}
