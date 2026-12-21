package companion;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.*;

/**
 * Silent Co-op Wingman & Missing Core Survival Instincts for Kai:
 * 1) Water-bucket reflex for self/player fire & lava quenching + auto bucket refill.
 * 2) Pre-night Bed crafting, automatic spare Bed placement beside sleeping players, and morning pickup.
 * 3) Live Player Mirroring: co-op chopping nearby forest trees, wall-ore mining, trailing cave lighting,
 *    and lending a spare pickaxe if the player breaks theirs underground.
 */
final class Wingman {
    enum Activity { IDLE, CHOPPING_WOOD, MINING_CAVE, DANGER_RESCUE }

    private static final Set<Block> MIRROR_ORES = Set.of(
        Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE,
        Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE,
        Blocks.COPPER_ORE, Blocks.DEEPSLATE_COPPER_ORE,
        Blocks.GOLD_ORE, Blocks.DEEPSLATE_GOLD_ORE,
        Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE,
        Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE,
        Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE,
        Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE,
        Blocks.NETHER_GOLD_ORE, Blocks.NETHER_QUARTZ_ORE
    );

    private static final int STICKY_ACTIVITY_TICKS = 50;
    private static final int LEND_PICKAXE_COOLDOWN_TICKS = 600;
    private static final int SCAN_COOLDOWN_TICKS = 30;
    private static final int TORCH_COOLDOWN_TICKS = 30;
    private static final int QUENCH_RECLAIM_TICKS = 22;

    private Wingman() {}

    static boolean isBedItem(Item item) {
        return item instanceof BedItem;
    }

    static boolean isBucketSurvivalItem(Item item) {
        return item == Items.WATER_BUCKET || item == Items.BUCKET;
    }

    static boolean isValidSpareBedFootprint(BlockPos foot, BlockPos head, BlockPos sleepOrigin) {
        if (foot == null || head == null || sleepOrigin == null) return false;
        return Math.abs(head.getY() - sleepOrigin.getY()) <= 1
            && Math.abs(foot.getY() - sleepOrigin.getY()) <= 1
            && Math.abs(head.getX() - sleepOrigin.getX()) <= 4
            && Math.abs(head.getZ() - sleepOrigin.getZ()) <= 4
            && head.distSqr(sleepOrigin) <= 25;
    }

    static boolean mayAdvance(int now,int grantedAt,boolean following,boolean busy) {
        return following && !busy && grantedAt>=0 && now>grantedAt && now-grantedAt<Body.INTERVAL;
    }

    static boolean safeTarget(BlockPos pos,BlockPos aim,BlockPos playerFeet,BlockPos kaiFeet,boolean log) {
        return pos!=null && !pos.equals(playerFeet.below()) && !pos.equals(kaiFeet.below())
            && (aim==null || (log ? pos.distSqr(aim)>4 : !pos.equals(aim)));
    }

    static boolean matchingBed(BlockState head,BlockState foot,Item item,Direction facing) {
        return item instanceof BedItem && head.is(Block.byItem(item)) && foot.is(head.getBlock())
            && head.getValue(BedBlock.PART)==BedPart.HEAD && foot.getValue(BedBlock.PART)==BedPart.FOOT
            && head.getValue(BedBlock.FACING)==facing && foot.getValue(BedBlock.FACING)==facing
            && !head.getValue(BedBlock.OCCUPIED) && !foot.getValue(BedBlock.OCCUPIED);
    }

    static boolean isMirrorableCaveOre(Block block) {
        return block != null && MIRROR_ORES.contains(block);
    }

    static Item bedForWool(Item woolItem) {
        if (woolItem == null) return null;
        Identifier key = BuiltInRegistries.ITEM.getKey(woolItem);
        if (!"minecraft".equals(key.getNamespace()) || !key.getPath().endsWith("_wool")) return null;
        String bedPath = key.getPath().substring(0, key.getPath().length() - "_wool".length()) + "_bed";
        Item result = BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(bedPath));
        return result instanceof BedItem ? result : null;
    }

    static int findBedSlot(SimpleContainer bag) {
        if (bag == null) return -1;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (isBedItem(bag.getItem(i).getItem())) return i;
        }
        return -1;
    }

    static boolean hasAnyBed(SimpleContainer bag) {
        return findBedSlot(bag) >= 0;
    }

    /**
     * Determines whether an Expedition should immediately abort on hazard exposure
     * versus allowing water-bucket self-quench or shallow stream swimming.
     */
    static boolean shouldAbortExpeditionForLiquid(boolean inLava, boolean onFire, boolean underWater,
                                                  int airSupply, boolean hasWaterBucket, boolean isNether) {
        if (inLava && (!hasWaterBucket || isNether)) return true;
        if (onFire && (!hasWaterBucket || isNether)) return true;
        return underWater && airSupply < 90;
    }

    static Activity detectPlayerActivity(boolean playerSwinging, Item mainHandItem, boolean lookingAtLog,
                                           boolean lookingAtMineableRock, boolean playerUnderground,
                                           float playerHealth, float playerMaxHealth, boolean playerHurt) {
        if (playerHurt || (playerMaxHealth > 0 && playerHealth <= Math.min(10.0f, playerMaxHealth * 0.5f))) {
            return Activity.DANGER_RESCUE;
        }
        Tooling.ToolKind kind = Tooling.toolKind(mainHandItem);
        if (playerSwinging && (kind == Tooling.ToolKind.AXE || lookingAtLog)) {
            return Activity.CHOPPING_WOOD;
        }
        if (playerUnderground || kind == Tooling.ToolKind.PICKAXE || (playerSwinging && lookingAtMineableRock)) {
            return Activity.MINING_CAVE;
        }
        return Activity.IDLE;
    }

    static boolean tryCraftSpareBedOffline(SimpleContainer bag, Map<Item, Integer> reserved, boolean hasTable) {
        if (bag == null || !hasTable || hasAnyBed(bag)) return false;

        Item chosenWool = null;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty()) continue;
            Item bed = bedForWool(s.getItem());
            if (bed != null && Survival.availableSurplus(bag, s.getItem(), reserved) >= 3) {
                chosenWool = s.getItem();
                break;
            }
        }
        if (chosenWool == null) return false;

        int availPlanks = 0;
        for (Item plank : Wood.RECIPES.values()) {
            availPlanks += Survival.availableSurplus(bag, plank, reserved);
        }
        if (availPlanks < 3) return false;

        Item bedItem = bedForWool(chosenWool);
        var staged = new SimpleContainer(bag.getContainerSize());
        for (int i = 0; i < bag.getContainerSize(); i++) staged.setItem(i, bag.getItem(i).copy());

        int woolLeft = 3;
        int planksLeft = 3;
        for (int i = 0; i < staged.getContainerSize(); i++) {
            ItemStack s = staged.getItem(i);
            if (s.isEmpty()) continue;
            if (woolLeft > 0 && s.getItem() == chosenWool) {
                int take = Math.min(s.getCount(), woolLeft);
                staged.removeItem(i, take);
                woolLeft -= take;
            } else if (planksLeft > 0 && Wood.RECIPES.containsValue(s.getItem())) {
                int take = Math.min(s.getCount(), planksLeft);
                staged.removeItem(i, take);
                planksLeft -= take;
            }
        }
        if (woolLeft > 0 || planksLeft > 0) return false;
        if (!staged.addItem(new ItemStack(bedItem, 1)).isEmpty()) return false;
        for (int i = 0; i < bag.getContainerSize(); i++) bag.setItem(i, staged.getItem(i));
        return true;
    }

    static int findSparePickaxeSlotForPlayer(SimpleContainer bag) {
        if (bag == null) return -1;
        int usableCount = 0;
        int spareSlot = -1;
        int spareTier = Integer.MAX_VALUE;
        int bestSlot = -1;
        int bestTier = 0;

        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            int tier = Tooling.pickaxeTier(s.getItem());
            if (tier <= 0 || !ProactiveGear.isUsable(s)) continue;
            usableCount++;
            if (tier > bestTier) {
                bestTier = tier;
                bestSlot = i;
            }
            if (tier < spareTier) {
                spareTier = tier;
                spareSlot = i;
            }
        }
        if (usableCount < 2) return -1;
        if (spareSlot != bestSlot) return spareSlot;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (i == bestSlot) continue;
            ItemStack s = bag.getItem(i);
            if (Tooling.pickaxeTier(s.getItem()) > 0 && ProactiveGear.isUsable(s)) return i;
        }
        return -1;
    }

    /**
     * Attempts an immediate emergency water-bucket quench when Kai catches fire/touches lava
     * during an Expedition or normal travel. Returns the placed water BlockPos, or null if not placed.
     */
    static BlockPos trySelfQuench(ServerPlayer p, Villager v, SimpleContainer bag, String dimension) {
        if (p == null || v == null || bag == null || "minecraft:the_nether".equals(dimension)) return null;
        if (!(v.isOnFire() || v.isInLava())) return null;
        if (bag.countItem(Items.WATER_BUCKET) <= 0) return null;
        ServerLevel level = ChunkAnchor.levelOf(v, p);
        BlockPos pos = v.blockPosition();
        if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) return null;
        BlockState cur = level.getBlockState(pos);
        if (!cur.isAir() && !cur.canBeReplaced() && !cur.getFluidState().is(FluidTags.LAVA)) return null;
        if (!swapItem(bag, Items.WATER_BUCKET, Items.BUCKET)) return null;
        level.setBlockAndUpdate(pos, Blocks.WATER.defaultBlockState());
        v.clearFire();
        HandVisual.show(v,Items.WATER_BUCKET);
        v.swing(InteractionHand.MAIN_HAND);
        level.playSound(null, pos, SoundEvents.BUCKET_EMPTY, SoundSource.NEUTRAL, 0.8f, 1.0f);
        return pos.immutable();
    }

    static boolean reclaimWaterBlock(ServerLevel level, Villager v, SimpleContainer bag, BlockPos pos, boolean force) {
        if (pos == null || level == null || !level.hasChunkAt(pos)) return false;
        BlockState st = level.getBlockState(pos);
        if (st.getBlock() == Blocks.WATER && st.getFluidState().isSource()) {
            if (swapItem(bag, Items.BUCKET, Items.WATER_BUCKET) || force) {
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                level.playSound(null, pos, SoundEvents.BUCKET_FILL, SoundSource.NEUTRAL, 0.7f, 1.0f);
                if (v != null && v.isAlive()) v.swing(InteractionHand.MAIN_HAND);
                return true;
            }
        }
        return false;
    }

    private static boolean swapItem(SimpleContainer bag, Item from, Item to) {
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && s.getItem() == from) {
                if (s.getCount() == 1) {
                    bag.setItem(i, new ItemStack(to, 1));
                } else {
                    if (!bag.canAddItem(new ItemStack(to, 1))) return false;
                    bag.removeItem(i, 1);
                    bag.addItem(new ItemStack(to, 1));
                }
                return true;
            }
        }
        return false;
    }

    static final class Controller {
        private BlockPos quenchWaterPos;
        private int quenchDeadline;
        private String waterDimension;
        private java.lang.ref.WeakReference<net.minecraft.world.level.block.entity.BlockEntity> placedHead;
        private java.lang.ref.WeakReference<net.minecraft.world.level.block.entity.BlockEntity> placedFoot;
        private BlockPos placedBedFootPos;
        private BlockPos placedBedHeadPos;
        private Item placedBedItem;
        private Direction placedFacing;

        private Activity stickyActivity = Activity.IDLE;
        private int activityUntil;
        private BlockPos breakPos;
        private Block expectedBreakBlock;
        private int grantedAt=-1;
        private int approachDeadline;
        private int breakProgress;
        private int breakDuration;
        private boolean breakIsLog;
        private BlockPos breakTreeRoot;
        private Block breakTreeLogBlock;

        private int nextScanTick;
        private int nextTorchTick;
        private int nextLendPickTick;
        private BlockPos lastTorchPos;

        String status(boolean enabled,int now) {
            if (!enabled) return "paused";
            if (placedBedHeadPos!=null) return "camp";
            if (breakPos!=null && now-grantedAt<Body.INTERVAL && grantedAt>=0) return breakIsLog?"chopping":"mining";
            return now<activityUntil?stickyActivity.name().toLowerCase(Locale.ROOT):"watching";
        }

        boolean isBreaking() {
            return breakPos != null;
        }

        boolean advance(Villager v,int now,boolean following,boolean busy) {
            if (breakPos != null && breakProgress>0 && mayAdvance(now,grantedAt,following,busy)) {
                breakProgress = Body.advance(v, breakPos, breakProgress, breakDuration);
                return true;
            }
            return false;
        }

        void reset(ServerLevel level, Villager v, SimpleContainer bag, Survey survey) {
            cancelBreak(v);
            if (level != null && v != null && bag != null) {
                reclaimQuenchWater(level, v, bag, true);
                if (!v.isSleeping()) reclaimPlacedBed(level, bag, survey);
            }
            stickyActivity = Activity.IDLE;
            activityUntil = 0;
        }

        void cancelBreak(Villager v) {
            grantedAt=-1;
            if (breakPos != null && v != null) {
                v.level().destroyBlockProgress(v.getId(), breakPos, -1);
                v.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                v.getNavigation().stop();
            }
            breakPos = null;
            expectedBreakBlock = null;
            breakProgress = 0;
            breakDuration = 0;
            breakIsLog = false;
            breakTreeRoot = null;
            breakTreeLogBlock = null;
        }

        boolean tick(ServerPlayer p, Villager v, Backpack bp, Doors.PassageController doors,
                     BlockPos homePos, Forest.Replanter replanter, Survey survey,
                     int now, boolean allowMove, boolean busyOnOtherTask) {
            if (p == null || v == null || !v.isAlive() || bp == null) return false;
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            SimpleContainer bag = bp.storage();
            String dim = level.dimension().identifier().toString();
            boolean sameDim = p.level() == level;

            // 1) Water-bucket fire & lava quenching runs before all else.
            if (quenchWaterPos != null && (!sameDim || v.blockPosition().distSqr(quenchWaterPos) > 10 * 10)) {
                reclaimQuenchWater(level, v, bag, true);
                bp.flushIfDirty();
            }
            if (tickQuenchAndBucket(p, v, level, dim, bag, now, allowMove && !busyOnOtherTask)) {
                bp.flushIfDirty();
                return true;
            }

            if (busyOnOtherTask) {
                cancelBreak(v);
                if (!v.isSleeping()) reclaimPlacedBed(level, bag, survey);
                return false;
            }

            // 2) Pack up temporary bed once awake/morning or place spare bed beside sleeping player.
            if (tickBedSharing(p, v, level, bp, doors, homePos, survey, now, allowMove)) {
                bp.flushIfDirty();
                return true;
            }
            if (v.isSleeping()) return false;

            if (!sameDim) {
                cancelBreak(v);
                return false;
            }

            // 3) Auto-fill an empty bucket from calm nearby water when following safely.
            if (allowMove && bag.countItem(Items.WATER_BUCKET) == 0 && bag.countItem(Items.BUCKET) > 0
                    && !v.isOnFire() && !v.isInLava() && now >= nextScanTick) {
                if (tryFillBucketNearby(p, v, level, bag, survey)) {
                    bp.markDirty();
                    return false;
                }
            }

            // 4) Observe what the player is actively doing right now.
            Activity observed = observePlayer(p, level);
            if (observed != Activity.IDLE) {
                stickyActivity = observed;
                activityUntil = now + STICKY_ACTIVITY_TICKS;
            } else if (now >= activityUntil) {
                stickyActivity = Activity.IDLE;
            }

            if (stickyActivity == Activity.MINING_CAVE || stickyActivity == Activity.DANGER_RESCUE) {
                // Keep tunnel behind/around player safely lit with torches.
                if (tickTrailingTorch(p, v, level, bag, survey, now)) {
                    bp.markDirty();
                }
            }

            if (stickyActivity == Activity.MINING_CAVE) {
                tryLendSparePickaxe(p, v, level, bag, now);
            }

            // A slow hand swing may take longer than the observation window. Finish only
            // an already-started block, without chaining into another after activity expires.
            if (!allowMove || (stickyActivity == Activity.IDLE && breakProgress==0)
                    || stickyActivity == Activity.DANGER_RESCUE
                    || (breakPos!=null && stickyActivity!=Activity.IDLE && breakIsLog!=(stickyActivity==Activity.CHOPPING_WOOD))) {
                cancelBreak(v);
                return false;
            }

            // 5) Continue or acquire mirrored work task (chop sibling log or mine wall cave ore).
            if (breakPos != null) {
                return tickActiveMirrorBreak(p, v, level, bp, doors, replanter, survey, now, dim);
            }

            if (now < nextScanTick) return false;
            nextScanTick = now + SCAN_COOLDOWN_TICKS;
            BlockPos playerAim = aimedBlockPos(p, 5.5);

            if (stickyActivity == Activity.CHOPPING_WOOD) {
                BlockPos logPos = findMirrorLog(p, v, level, playerAim);
                if (logPos != null) {
                    startBreak(v, level, bag, logPos, true);
                    return tickActiveMirrorBreak(p, v, level, bp, doors, replanter, survey, now, dim);
                }
            } else if (stickyActivity == Activity.MINING_CAVE) {
                BlockPos orePos = findMirrorOre(p, v, level, bag, playerAim);
                if (orePos != null) {
                    startBreak(v, level, bag, orePos, false);
                    return tickActiveMirrorBreak(p, v, level, bp, doors, replanter, survey, now, dim);
                }
            }
            return false;
        }

        private boolean tickQuenchAndBucket(ServerPlayer p, Villager v, ServerLevel level, String dim,
                                            SimpleContainer bag, int now, boolean canWalk) {
            if ("minecraft:the_nether".equals(dim)) return false;

            if (quenchWaterPos != null) {
                boolean cooled = now >= quenchDeadline - 12 && !v.isOnFire() && !v.isInLava()
                    && (p.level() != level || (!p.isOnFire() && !p.isInLava()));
                if (cooled || now >= quenchDeadline) {
                    reclaimQuenchWater(level, v, bag, false);
                    return false;
                }
                return false;
            }

            if (bag.countItem(Items.WATER_BUCKET) <= 0) return false;
            BlockPos target = null;
            if (v.isOnFire() || v.isInLava()) {
                target = v.blockPosition();
            } else if (p.level() == level && v.distanceTo(p) <= 5.5 && (p.isOnFire() || p.isInLava())) {
                target = p.blockPosition();
            }
            if (target == null || !level.hasChunkAt(target) || !Wood.permitted(p, level, target)) return false;

            BlockState cur = level.getBlockState(target);
            if (!cur.isAir() && !cur.canBeReplaced() && !cur.getFluidState().is(FluidTags.LAVA)) return false;
            if (!swapItem(bag, Items.WATER_BUCKET, Items.BUCKET)) return false;
            level.setBlockAndUpdate(target, Blocks.WATER.defaultBlockState());
            waterDimension = dim;
            quenchWaterPos = target.immutable();
            quenchDeadline = now + QUENCH_RECLAIM_TICKS;
            if (target.equals(v.blockPosition())) v.clearFire();
            v.getLookControl().setLookAt(target.getX() + 0.5, target.getY() + 0.2, target.getZ() + 0.5);
            v.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, target, SoundEvents.BUCKET_EMPTY, SoundSource.NEUTRAL, 0.85f, 1.0f);
            if (p.level() == level && target.equals(p.blockPosition())) {
                Kai.say(p, "Hold still—putting that fire out!");
            }
            return false;
        }

        private void reclaimQuenchWater(ServerLevel level, Villager v, SimpleContainer bag, boolean force) {
            if (quenchWaterPos == null) return;
            BlockPos pos = quenchWaterPos;
            quenchWaterPos = null;
            quenchDeadline = 0;
            if (level.dimension().identifier().toString().equals(waterDimension))
                reclaimWaterBlock(level, v, bag, pos, force);
            waterDimension=null;
        }

        private static boolean tryFillBucketNearby(ServerPlayer p, Villager v, ServerLevel level,
                                                   SimpleContainer bag, Survey survey) {
            BlockPos here = v.blockPosition();
            var world = Miner.serverWorld(level);
            for (BlockPos pos : BlockPos.withinManhattan(here, 3, 1, 3)) {
                if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) continue;
                BlockState st = level.getBlockState(pos);
                if (st.getBlock() != Blocks.WATER || !st.getFluidState().isSource()) continue;
                if (Miner.hasAdjacentLava(world, pos)) continue;
                if (!swapItem(bag, Items.BUCKET, Items.WATER_BUCKET)) return false;
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                if (survey != null) survey.invalidate(pos);
                v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                v.swing(InteractionHand.MAIN_HAND);
                level.playSound(null, pos, SoundEvents.BUCKET_FILL, SoundSource.NEUTRAL, 0.7f, 1.0f);
                return true;
            }
            return false;
        }

        private boolean tickBedSharing(ServerPlayer p, Villager v, ServerLevel level, Backpack bp,
                                       Doors.PassageController doors, BlockPos homePos, Survey survey,
                                       int now, boolean allowMove) {
            SimpleContainer bag = bp.storage();

            // Morning / player got up -> pack temporary bed back up once awake.
            if (placedBedHeadPos != null && (!p.isSleeping() || p.level() != level)) {
                if (!v.isSleeping()) {
                    reclaimPlacedBed(level, bag, survey);
                    bp.markDirty();
                }
                return false;
            }

            // Before dusk/idle, craft a bed if Kai already carries 3 matching wool + 3 planks and no bed.
            if (!p.isSleeping() && !hasAnyBed(bag) && now >= nextScanTick
                    && (level.isDarkOutside() || (homePos != null && v.blockPosition().distSqr(homePos) <= 16 * 16))) {
                boolean nearTable = hasNearbyCraftingTable(level, v.blockPosition());
                if (tryCraftSpareBedOffline(bag, Map.of(), nearTable)) {
                    v.swing(InteractionHand.MAIN_HAND);
                    bp.markDirty();
                    Kai.say(p, "Crafted a spare bed so we can both sleep through the night.");
                    return false;
                }
            }

            if (p.level() != level || !p.isSleeping() || v.isSleeping() || placedBedHeadPos != null) {
                return false;
            }

            BlockPos sleepOrigin = p.getSleepingPos().orElse(p.blockPosition());
            if (hasExistingSpareBed(v, sleepOrigin)) return false;

            int bedSlot = findBedSlot(bag);
            if (bedSlot < 0) return false;

            if (v.distanceToSqr(p) > 6.5 * 6.5) {
                if (!allowMove || v.distanceTo(p) > 20.0) return false;
                if (doors != null) doors.preparePath(p, v, sleepOrigin, now);
                v.getNavigation().moveTo(sleepOrigin.getX() + 0.5, sleepOrigin.getY(), sleepOrigin.getZ() + 0.5, 0.82);
                return true;
            }

            return placeSpareBedBeside(p, v, level, bag, bedSlot, sleepOrigin, survey);
        }

        private boolean placeSpareBedBeside(ServerPlayer p, Villager v, ServerLevel level, SimpleContainer bag,
                                            int bedSlot, BlockPos sleepOrigin, Survey survey) {
            ItemStack bedStack = bag.getItem(bedSlot);
            if (bedStack.isEmpty() || !(bedStack.getItem() instanceof BedItem)) return false;
            Block bedBlock = Block.byItem(bedStack.getItem());
            if (!(bedBlock instanceof BedBlock)) return false;

            BlockPos[] anchors = {v.blockPosition(), sleepOrigin};
            for (BlockPos anchor : anchors) {
                for (BlockPos foot : BlockPos.withinManhattan(anchor, 3, 1, 3)) {
                    for (Direction dir : Direction.Plane.HORIZONTAL) {
                        BlockPos head = foot.relative(dir);
                        if (!isValidSpareBedFootprint(foot, head, sleepOrigin)) continue;
                        if (!canPlaceBedHalf(p, level, foot) || !canPlaceBedHalf(p, level, head)) continue;
                        if (foot.equals(v.blockPosition()) || head.equals(v.blockPosition())) continue;

                        BlockState footState = bedBlock.defaultBlockState()
                            .setValue(BedBlock.FACING, dir)
                            .setValue(BedBlock.PART, BedPart.FOOT);
                        BlockState headState = footState.setValue(BedBlock.PART, BedPart.HEAD);

                        Item bedItem = bedStack.getItem();
                        BlockState original=level.getBlockState(foot);
                        if (!level.setBlock(foot, footState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) continue;
                        if (!level.setBlock(head, headState, Block.UPDATE_CLIENTS)) {
                            level.setBlock(foot,original,Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                            continue;
                        }
                        bag.removeItem(bedSlot, 1);
                        level.updateNeighborsAt(foot, bedBlock);
                        level.updateNeighborsAt(head, bedBlock);
                        if (survey != null) {
                            survey.invalidate(foot);
                            survey.invalidate(head);
                        }
                        placedHead = new java.lang.ref.WeakReference<>(level.getBlockEntity(head));
                        placedFoot = new java.lang.ref.WeakReference<>(level.getBlockEntity(foot));
                        placedBedFootPos = foot.immutable();
                        placedBedHeadPos = head.immutable();
                        HandVisual.show(v,bedItem);
                        placedBedItem = bedItem;
                        placedFacing = dir;
                        v.swing(InteractionHand.MAIN_HAND);
                        level.playSound(null, head, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 0.8f, 1.0f);
                        return true;
                    }
                }
            }
            return false;
        }

        private void reclaimPlacedBed(ServerLevel level, SimpleContainer bag, Survey survey) {
            if (placedBedHeadPos == null || placedBedFootPos == null || placedBedItem == null) {
                placedBedHeadPos = null;
                placedBedFootPos = null;
                placedBedItem = null;
                return;
            }
            BlockPos head = placedBedHeadPos;
            BlockPos foot = placedBedFootPos;
            Item bedItem = placedBedItem;
            placedBedHeadPos = null;
            placedBedFootPos = null;
            placedBedItem = null;

            // A different dimension, a replaced bed or another sleeper must never be disturbed.
            if (!level.hasChunkAt(head) || !level.hasChunkAt(foot)
                    || placedHead.get()==null || placedFoot.get()==null
                    || level.getBlockEntity(head)!=placedHead.get() || level.getBlockEntity(foot)!=placedFoot.get()) return;
            if (!matchingBed(level.getBlockState(head),level.getBlockState(foot),bedItem,placedFacing)) return;
            if (!level.setBlock(head, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) return;
            boolean removedBed=level.setBlock(foot, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            level.updateNeighborsAt(head, Blocks.AIR);
            level.updateNeighborsAt(foot, Blocks.AIR);
            if (survey != null) {
                survey.invalidate(head);
                survey.invalidate(foot);
            }
            if (removedBed) {
                ItemStack leftover = bag.addItem(new ItemStack(bedItem, 1));
                if (!leftover.isEmpty()) Block.popResource(level, head, leftover);
            }
        }

        private static boolean canPlaceBedHalf(ServerPlayer p, ServerLevel level, BlockPos pos) {
            if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) return false;
            BlockState st = level.getBlockState(pos);
            if (!st.isAir() && (!st.canBeReplaced() || !st.getFluidState().isEmpty())) return false;
            if (!level.hasChunkAt(pos.above()) || !level.isEmptyBlock(pos.above())) return false;
            BlockPos floor = pos.below();
            return level.hasChunkAt(floor) && level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP);
        }

        private static boolean hasExistingSpareBed(Villager v, BlockPos origin) {
            for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-4,-1,-4),origin.offset(4,1,4)))
                if (pos.distSqr(origin)<=25 && Body.spare(v,pos)) return true;
            return false;
        }

        private static boolean hasNearbyCraftingTable(ServerLevel level, BlockPos center) {
            for (BlockPos pos : BlockPos.withinManhattan(center, 4, 2, 4)) {
                if (level.hasChunkAt(pos) && level.getBlockState(pos).getBlock() == Blocks.CRAFTING_TABLE) return true;
            }
            return false;
        }

        private static Activity observePlayer(ServerPlayer p, ServerLevel level) {
            BlockPos aim = aimedBlockPos(p, 5.5);
            BlockState aimState = (aim != null && level.hasChunkAt(aim)) ? level.getBlockState(aim) : Blocks.AIR.defaultBlockState();
            boolean lookingLog = Wood.RECIPES.containsKey(aimState.getBlock());
            boolean lookingRock = !aimState.isAir() && Tooling.inspect(aimState).kind() == Tooling.ToolKind.PICKAXE;
            boolean underground = !level.canSeeSky(p.blockPosition().above()) && p.getBlockY() < 60;
            return detectPlayerActivity(p.swinging, p.getMainHandItem().getItem(), lookingLog, lookingRock,
                underground, p.getHealth(), p.getMaxHealth(), p.hurtTime > 0);
        }

        private static BlockPos aimedBlockPos(ServerPlayer p, double reach) {
            if (p.pick(reach, 1.0f, false) instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                return bhr.getBlockPos();
            }
            return null;
        }

        private boolean tickTrailingTorch(ServerPlayer p, Villager v, ServerLevel level,
                                          SimpleContainer bag, Survey survey, int now) {
            if (now - nextTorchTick < TORCH_COOLDOWN_TICKS) return false;
            BlockPos feet = v.blockPosition();
            if (!level.hasChunkAt(feet) || level.canSeeSky(feet.above())) return false;
            if (level.getBrightness(LightLayer.BLOCK, feet) > Survival.DARK_THRESHOLD) return false;
            if (lastTorchPos != null && feet.distSqr(lastTorchPos) < Survival.MIN_TORCH_SPACING_SQ) return false;
            if (v.distanceTo(p) > 10.0f) return false;

            if (bag.countItem(Items.TORCH) <= 0 && !Survival.tryCraftSpareTorches(bag, Map.of())) return false;
            if (bag.countItem(Items.TORCH) <= 0) return false;
            Survival.TorchSpot spot = Survival.chooseLiveTorchPlacement(level, feet);
            if (spot == null || !Wood.permitted(p, level, spot.pos())) return false;
            if (!Miner.consumeScaffoldItem(bag, Items.TORCH)) return false;

            level.setBlockAndUpdate(spot.pos(), spot.state());
            HandVisual.show(v,spot.state().getBlock().asItem());
            if (survey != null) survey.invalidate(spot.pos());
            v.swing(InteractionHand.MAIN_HAND);
            lastTorchPos = spot.pos();
            nextTorchTick = now;
            return true;
        }

        private void tryLendSparePickaxe(ServerPlayer p, Villager v, ServerLevel level, SimpleContainer bag, int now) {
            if (now < nextLendPickTick || v.distanceTo(p) > 4.5f || !p.swinging) return;
            BlockPos aim = aimedBlockPos(p, 5.5);
            if (aim == null || !level.hasChunkAt(aim)) return;
            if (Tooling.inspect(level.getBlockState(aim)).kind() != Tooling.ToolKind.PICKAXE) return;
            if (playerHasPickaxe(p)) return;

            int spareSlot = findSparePickaxeSlotForPlayer(bag);
            if (spareSlot < 0) return;
            ItemStack spare = bag.getItem(spareSlot).copy();
            int freeSlot = p.getInventory().getFreeSlot();
            if (freeSlot < 0) return;

            bag.removeItem(spareSlot, 1);
            p.getInventory().setItem(freeSlot, spare);
            nextLendPickTick = now + LEND_PICKAXE_COOLDOWN_TICKS;
            v.getLookControl().setLookAt(p, 30, 30);
            v.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, p.getX(), p.getY(), p.getZ(),
                SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.4f, 1.1f);
            Kai.say(p, "You look out of pickaxes—I tossed you my spare " + spare.getItem().getName(spare).getString() + "!");
        }

        private static boolean playerHasPickaxe(ServerPlayer p) {
            var inv = p.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                if (Tooling.pickaxeTier(inv.getItem(i).getItem()) > 0) return true;
            }
            return Tooling.pickaxeTier(p.getOffhandItem().getItem()) > 0;
        }

        private BlockPos findMirrorLog(ServerPlayer p, Villager v, ServerLevel level, BlockPos playerAim) {
            BlockPos here = v.blockPosition();
            var world = Miner.serverWorld(level);
            BlockPos best = null;
            double bestDistSq = Double.POSITIVE_INFINITY;

            for (BlockPos pos : BlockPos.withinManhattan(here, 7, 4, 7)) {
                if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) continue;
                if (!safeTarget(pos,playerAim,p.blockPosition(),here,true)) continue;
                if (pos.distSqr(p.blockPosition()) > 10 * 10) continue;
                BlockState state = level.getBlockState(pos);
                if (!Wood.RECIPES.containsKey(state.getBlock()) || !Wood.mineable(level, pos, state)) continue;
                if (Miner.hasAdjacentFluidOrHazard(world, pos)) continue;
                if (!isWildTreeLog(level, pos, state.getBlock())) continue;
                double dSq = pos.distSqr(here);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = pos.immutable();
                }
            }
            return best;
        }

        private static boolean isWildTreeLog(ServerLevel level, BlockPos pos, Block logBlock) {
            BlockPos root = pos;
            for (int down = 0; down < 8; down++) {
                BlockPos below = root.below();
                if (!level.hasChunkAt(below) || level.getBlockState(below).getBlock() != logBlock) break;
                root = below;
            }
            BlockPos ground = root.below();
            if (!level.hasChunkAt(ground) || !Forest.isTreeSoil(level.getBlockState(ground).getBlock())) return false;
            return Forest.tree(root, level::getBlockState) != null;
        }

        private BlockPos findMirrorOre(ServerPlayer p, Villager v, ServerLevel level, SimpleContainer bag, BlockPos playerAim) {
            BlockPos pPos = p.blockPosition();
            BlockPos here = v.blockPosition();
            var world = Miner.serverWorld(level);
            BlockPos best = null;
            double bestDistSq = Double.POSITIVE_INFINITY;

            for (BlockPos pos : BlockPos.withinManhattan(pPos, 6, 3, 6)) {
                if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) continue;
                if (!safeTarget(pos,playerAim,pPos,here,false)) continue;
                if (pos.distSqr(here) > 10 * 10) continue;
                BlockState state = level.getBlockState(pos);
                if (!isMirrorableCaveOre(state.getBlock()) || !Wood.mineable(level, pos, state)) continue;
                if (Miner.hasAdjacentFluidOrHazard(world, pos) || !hasAirExposure(level, pos)) continue;
                int slot = Tooling.bestSlot(bag, state);
                Item tool = slot >= 0 ? bag.getItem(slot).getItem() : Items.AIR;
                if (!Tooling.canHarvest(tool, state)) continue;
                double dSq = pos.distSqr(here);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = pos.immutable();
                }
            }
            return best;
        }

        private static boolean hasAirExposure(ServerLevel level, BlockPos pos) {
            for (Direction d : Direction.values()) {
                BlockPos adj = pos.relative(d);
                if (level.hasChunkAt(adj) && level.isEmptyBlock(adj)) return true;
            }
            return false;
        }

        private void startBreak(Villager v, ServerLevel level, SimpleContainer bag, BlockPos pos, boolean isLog) {
            cancelBreak(v);
            BlockState state = level.getBlockState(pos);
            int slot = Tooling.bestSlot(bag, state);
            approachDeadline=level.getServer().getTickCount()+80;
            breakPos = pos.immutable();
            expectedBreakBlock = state.getBlock();
            breakProgress = 0;
            breakDuration = Tooling.breakSteps(slot>=0?bag.getItem(slot):ItemStack.EMPTY, state, state.getDestroySpeed(level, pos));
            breakIsLog = isLog;
            if (isLog) {
                BlockPos root = pos;
                for (int down = 0; down < 8; down++) {
                    BlockPos below = root.below();
                    if (!level.hasChunkAt(below) || level.getBlockState(below).getBlock() != expectedBreakBlock) break;
                    root = below;
                }
                if (level.hasChunkAt(root.below()) && Forest.isTreeSoil(level.getBlockState(root.below()).getBlock())) {
                    breakTreeRoot = root.immutable();
                    breakTreeLogBlock = expectedBreakBlock;
                }
            }
        }

        private boolean tickActiveMirrorBreak(ServerPlayer p, Villager v, ServerLevel level, Backpack bp,
                                              Doors.PassageController doors, Forest.Replanter replanter,
                                              Survey survey, int now, String dim) {
            if (breakPos == null || !level.hasChunkAt(breakPos) || v.distanceTo(p) > 12.0f) {
                cancelBreak(v);
                return false;
            }
            BlockState state = level.getBlockState(breakPos);
            if (state.getBlock() != expectedBreakBlock || !Wood.permitted(p, level, breakPos)
                    || !safeTarget(breakPos,aimedBlockPos(p,5.5),p.blockPosition(),v.blockPosition(),breakIsLog)
                    || Miner.hasAdjacentFluidOrHazard(Miner.serverWorld(level),breakPos)) {
                cancelBreak(v);
                return false;
            }
            SimpleContainer bag = bp.storage();
            int toolSlot = Tooling.bestSlot(bag, state);
            ItemStack tool = toolSlot >= 0 ? bag.getItem(toolSlot) : ItemStack.EMPTY;
            if (!Tooling.canHarvest(tool.getItem(), state) || !bag.canAddItem(new ItemStack(expectedBreakBlock))) {
                cancelBreak(v);
                return false;
            }

            Vec3 target = Vec3.atCenterOf(breakPos);
            double eyeDist = v.getEyePosition().distanceTo(target);
            var hit = level.clip(new ClipContext(v.getEyePosition(), target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, v));
            boolean visible = hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(breakPos);

            if (eyeDist > 3.6 || !visible) {
                if (now>=approachDeadline) {
                    cancelBreak(v);
                    nextScanTick=now+SCAN_COOLDOWN_TICKS;
                    return false;
                }
                if (breakProgress > 0) {
                    breakProgress = 0;
                    level.destroyBlockProgress(v.getId(), breakPos, -1);
                }
                if (doors != null) doors.preparePath(p, v, breakPos, now);
                v.getNavigation().moveTo(target.x, breakPos.getY(), target.z, 0.78);
                return true;
            }

            v.getNavigation().stop();
            v.getLookControl().setLookAt(target.x, target.y, target.z);
            v.setItemSlot(EquipmentSlot.MAINHAND, tool.isEmpty() ? ItemStack.EMPTY : tool.copy());

            grantedAt=now;
            if (breakProgress == 0) {
                v.swing(InteractionHand.MAIN_HAND);
                breakDuration = Tooling.breakSteps(tool, state, state.getDestroySpeed(level, breakPos));
                level.destroyBlockProgress(v.getId(), breakPos, Body.stage(1, breakDuration));
                breakProgress = 1;
                return true;
            }
            if (++breakProgress < breakDuration) {
                return true;
            }

            BlockPos finishedPos = breakPos;
            boolean wasTreeBase = breakIsLog && breakTreeRoot != null && finishedPos.equals(breakTreeRoot);
            Block treeLog = breakTreeLogBlock;
            cancelBreak(v);

            List<ItemStack> drops = Block.getDrops(state, level, finishedPos, null, v, tool);
            if (!level.destroyBlock(finishedPos, false, v, 512)) return false;
            Tooling.mined(bag,toolSlot,v,state,finishedPos);
            if (survey != null) survey.invalidate(finishedPos);
            if (wasTreeBase && replanter != null) replanter.recordStump(dim, finishedPos, treeLog, now);
            for (ItemStack drop : drops) {
                if (drop.isEmpty()) continue;
                ItemStack rem = bag.addItem(drop.copy());
                if (!rem.isEmpty()) Block.popResource(level, finishedPos, rem);
            }
            bp.markDirty();
            nextScanTick = now;
            return false;
        }
    }
}
