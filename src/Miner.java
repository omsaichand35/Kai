package companion;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 3D underground navigation, hazard lookahead, staircase excavation,
 * and scaffold-safe return planning for Kai.
 */
final class Miner {
    static final int MAX_SCAFFOLD_RESERVE = 24;

    interface World {
        BlockState state(BlockPos pos);
        boolean inBounds(BlockPos pos);
        boolean isSolid(BlockPos pos);
        boolean isReplaceable(BlockPos pos);
    }

    enum StepKind { WALK_STEP, STAIR_DOWN, STAIR_UP, PILLAR_UP, BLOCKED }

    enum Safety { SAFE, OUT_OF_BOUNDS, UNBREAKABLE, UNDER_FEET, FLUID_ADJACENT, GRAVEL_HAZARD }

    record StepPlan(
        StepKind kind,
        BlockPos stepFeet,
        List<BlockPos> breakBlocks,
        BlockPos placeFloorPos,
        String note
    ) {}

    private static final List<Item> SCAFFOLD_PRIORITY = List.of(
        Items.DIRT, Items.NETHERRACK, Items.ANDESITE, Items.GRANITE, Items.DIORITE,
        Items.TUFF, Items.COBBLED_DEEPSLATE, Items.COBBLESTONE, Items.STONE
    );

    static World serverWorld(ServerLevel level) {
        return new World() {
            @Override
            public BlockState state(BlockPos pos) {
                return level.hasChunkAt(pos) ? level.getBlockState(pos) : Blocks.BEDROCK.defaultBlockState();
            }

            @Override
            public boolean inBounds(BlockPos pos) {
                return level.hasChunkAt(pos)
                    && level.getWorldBorder().isWithinBounds(pos)
                    && pos.getY() > level.getMinY()
                    && pos.getY() < level.getMaxY() - 2;
            }

            @Override
            public boolean isSolid(BlockPos pos) {
                return !state(pos).getCollisionShape(level, pos).isEmpty();
            }

            @Override
            public boolean isReplaceable(BlockPos pos) {
                BlockState s = state(pos);
                return s.isAir() || s.canBeReplaced();
            }
        };
    }

    static boolean isLavaOrFire(BlockState state) {
        Block b = state.getBlock();
        return b == Blocks.LAVA || b == Blocks.FIRE || b == Blocks.SOUL_FIRE
            || b == Blocks.MAGMA_BLOCK || b == Blocks.CAMPFIRE || b == Blocks.SOUL_CAMPFIRE
            || state.getFluidState().is(FluidTags.LAVA);
    }

    static boolean isFluidOrHazard(BlockState state) {
        if (isLavaOrFire(state)) return true;
        Block b = state.getBlock();
        return b == Blocks.WATER || b == Blocks.BUBBLE_COLUMN || b == Blocks.KELP || b == Blocks.KELP_PLANT
            || b == Blocks.SEAGRASS || b == Blocks.TALL_SEAGRASS
            || b == Blocks.POWDER_SNOW || b == Blocks.CACTUS || b == Blocks.SWEET_BERRY_BUSH
            || !state.getFluidState().isEmpty();
    }

    static boolean isFallingBlock(Block block) {
        return block == Blocks.SAND || block == Blocks.RED_SAND || block == Blocks.GRAVEL
            || block == Blocks.ANVIL || block == Blocks.CHIPPED_ANVIL || block == Blocks.DAMAGED_ANVIL
            || block == Blocks.POINTED_DRIPSTONE;
    }

    static boolean isPassable(World w, BlockPos pos) {
        if (!w.inBounds(pos)) return false;
        BlockState s = w.state(pos);
        if (isFluidOrHazard(s)) return false;
        return !w.isSolid(pos);
    }

    static boolean hasSolidFloor(World w, BlockPos floorPos) {
        if (!w.inBounds(floorPos)) return false;
        BlockState s = w.state(floorPos);
        return !isFluidOrHazard(s) && !Doors.isDoorOrGate(s) && w.isSolid(floorPos);
    }

    static boolean protectedStructure(BlockState state) {
        Block b=state.getBlock();
        if (state.hasBlockEntity() || Doors.isDoorOrGate(state) || b instanceof BedBlock
                || b instanceof CropBlock || b==Blocks.FARMLAND || b instanceof CraftingTableBlock
                || b instanceof TorchBlock || b instanceof BaseRailBlock || b instanceof FenceBlock
                || b instanceof StairBlock || b instanceof SlabBlock || b instanceof LadderBlock) return true;
        String name=net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).getPath();
        return name.endsWith("_planks") || name.endsWith("_bricks") || name.endsWith("_glass")
            || name.endsWith("_glass_pane") || b==Blocks.GLASS || b==Blocks.GLASS_PANE
            || b==Blocks.REDSTONE_WIRE || name.endsWith("_concrete");
    }

    /**
     * Checks whether breaking {@code targetPos} is safe for a companion standing at {@code feet}.
     * Rejects blocks under standing feet, blocks adjacent to fluids/fire, and unstable falling ceilings holding hazards.
     */
    static Safety checkBreakSafety(World w, BlockPos targetPos, BlockPos feet) {
        if (!w.inBounds(targetPos)) return Safety.OUT_OF_BOUNDS;
        BlockState targetState = w.state(targetPos);
        if (protectedStructure(targetState) || !Wood.isHarvestableBlock(targetState.getBlock()) || !targetState.getFluidState().isEmpty()) {
            return Safety.UNBREAKABLE;
        }
        if (feet != null && targetPos.equals(feet.below())) {
            return Safety.UNDER_FEET;
        }
        for (Direction d : Direction.values()) {
            BlockPos adj = targetPos.relative(d);
            if (feet != null && (adj.equals(feet) || adj.equals(feet.above()))) continue;
            if (isFluidOrHazard(w.state(adj))) {
                return Safety.FLUID_ADJACENT;
            }
        }
        // If gravel/sand rests directly on targetPos, inspect up to 3 blocks above the column for hidden hazards.
        if (isFallingBlock(w.state(targetPos.above()).getBlock())) {
            for (int dy = 2; dy <= 3; dy++) {
                BlockPos high = targetPos.above(dy);
                if (isFluidOrHazard(w.state(high))) return Safety.GRAVEL_HAZARD;
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if (isFluidOrHazard(w.state(high.relative(d)))) return Safety.GRAVEL_HAZARD;
                }
            }
        }
        return Safety.SAFE;
    }

    static boolean isSafeToBreak(World w, BlockPos targetPos, BlockPos feet) {
        return checkBreakSafety(w, targetPos, feet) == Safety.SAFE;
    }

    static boolean hasAdjacentLava(World w, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (isLavaOrFire(w.state(pos.relative(d)))) return true;
        }
        return false;
    }

    static boolean hasAdjacentFluidOrHazard(World w, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (isFluidOrHazard(w.state(pos.relative(d)))) return true;
        }
        return false;
    }

    static int availableScaffold(SimpleContainer bag, Map<Item, Integer> reservedCounts) {
        int total = 0;
        for (Item item : SCAFFOLD_PRIORITY) {
            int have = bag.countItem(item);
            int reserved = reservedCounts != null ? reservedCounts.getOrDefault(item, 0) : 0;
            total += Math.max(0, have - reserved);
        }
        return total;
    }

    static Item pollScaffoldItem(SimpleContainer bag, Map<Item, Integer> reservedCounts) {
        for (Item item : SCAFFOLD_PRIORITY) {
            int have = bag.countItem(item);
            int reserved = reservedCounts != null ? reservedCounts.getOrDefault(item, 0) : 0;
            if (have > reserved) return item;
        }
        return null;
    }

    static boolean consumeScaffoldItem(SimpleContainer bag, Item item) {
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && s.getItem() == item) {
                bag.removeItem(i, 1);
                return true;
            }
        }
        return false;
    }

    static void maybeCollectScaffold(SimpleContainer bag, Block brokenBlock) {
        Item drop = scaffoldDropFor(brokenBlock);
        if (drop == null) return;
        int currentScaffold = 0;
        for (Item item : SCAFFOLD_PRIORITY) currentScaffold += bag.countItem(item);
        if (currentScaffold >= MAX_SCAFFOLD_RESERVE) return;

        int existing = bag.countItem(drop);
        if (existing > 0) {
            bag.addItem(new ItemStack(drop, 1));
            return;
        }
        // Only start a brand-new scaffold stack if at least 2 empty slots remain for target ores & tools.
        int emptySlots = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (bag.getItem(i).isEmpty()) emptySlots++;
        }
        if (emptySlots >= 2) {
            bag.addItem(new ItemStack(drop, 1));
        }
    }

    static Item scaffoldDropFor(Block b) {
        if (b == Blocks.STONE || b == Blocks.COBBLESTONE) return Items.COBBLESTONE;
        if (b == Blocks.DEEPSLATE || b == Blocks.COBBLED_DEEPSLATE) return Items.COBBLED_DEEPSLATE;
        if (b == Blocks.DIRT || b == Blocks.GRASS_BLOCK || b == Blocks.COARSE_DIRT || b == Blocks.ROOTED_DIRT) return Items.DIRT;
        if (b == Blocks.GRANITE || b == Blocks.DIORITE || b == Blocks.ANDESITE || b == Blocks.TUFF || b == Blocks.NETHERRACK) {
            return b.asItem();
        }
        return null;
    }

    /**
     * Plans the safest single adjacent 3D movement step from {@code here} toward {@code goal},
     * digging through obstructions or carving safe 3-high staircases down/up as needed.
     */
    static StepPlan planStep(World w, BlockPos here, BlockPos goal, Set<BlockPos> blockedTiles,
                             Collection<BlockPos> recentFeet, boolean hasScaffold, int maxPickTier) {
        if (!w.inBounds(here)) {
            return new StepPlan(StepKind.BLOCKED, here, List.of(), null, "Out of bounds");
        }
        int dx = goal.getX() - here.getX();
        int dy = goal.getY() - here.getY();
        int dz = goal.getZ() - here.getZ();

        List<Direction> dirs = new ArrayList<>(List.of(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST));
        dirs.sort(Comparator.comparingDouble(d -> {
            double nx = here.getX() + d.getStepX() - goal.getX();
            double nz = here.getZ() + d.getStepZ() - goal.getZ();
            return nx * nx + nz * nz;
        }));

        int[] yOrder;
        if (dy < 0) {
            yOrder = new int[]{-1, 0, 1};
        } else if (dy > 0) {
            yOrder = new int[]{1, 0, -1};
        } else {
            yOrder = new int[]{0, -1, 1};
        }

        StepPlan bestPlan = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (int sy : yOrder) {
            for (Direction dir : dirs) {
                StepPlan cand = buildCandidate(w, here, dir, sy, blockedTiles, hasScaffold, maxPickTier);
                if (cand == null) continue;

                double nextDist = Math.sqrt(cand.stepFeet().distSqr(goal));
                double score = nextDist * 10.0;
                // Prefer fewer excavated blocks and no scaffold placement when progress is equal, without pulling backward.
                score += cand.breakBlocks().size() * 1.5;
                if (cand.placeFloorPos() != null) score += 2.0;
                if (sy == Integer.signum(dy)) score -= 6.0;
                if (recentFeet != null && recentFeet.contains(cand.stepFeet())) score += 200.0;

                if (score < bestScore) {
                    bestScore = score;
                    bestPlan = cand;
                }
            }
        }

        if (dy >= 2 && hasScaffold) {
            StepPlan pillar = buildPillarUp(w, here, blockedTiles, maxPickTier);
            if (pillar != null) {
                double pillarScore = pillar.stepFeet().distSqr(goal) + pillar.breakBlocks().size() * 2.5 + 8.0;
                if (bestPlan == null || pillarScore < bestScore) {
                    bestPlan = pillar;
                }
            }
        }

        return bestPlan != null
            ? bestPlan
            : new StepPlan(StepKind.BLOCKED, here, List.of(), null, "No safe 3D path around obstacles");
    }

    private static StepPlan buildCandidate(World w, BlockPos here, Direction dir, int sy,
                                           Set<BlockPos> blockedTiles, boolean hasScaffold, int maxPickTier) {
        BlockPos stepFeet = here.offset(dir.getStepX(), sy, dir.getStepZ());
        if (!w.inBounds(stepFeet) || (blockedTiles != null && blockedTiles.contains(stepFeet))) {
            return null;
        }

        // Top-to-bottom headroom so tall entities never clip corners on staircases.
        List<BlockPos> clearance = switch (sy) {
            case -1 -> List.of(stepFeet.above(2), stepFeet.above(), stepFeet);
            case 1 -> List.of(here.above(2), stepFeet.above(), stepFeet);
            default -> List.of(stepFeet.above(), stepFeet);
        };

        var toBreak = new ArrayList<BlockPos>();
        for (BlockPos pos : clearance) {
            if (!w.inBounds(pos)) return null;
            BlockState st = w.state(pos);
            if (isFluidOrHazard(st)) return null;
            if (!isPassable(w, pos) && !Doors.isOpenableBarrier(st)) {
                if (!isSafeToBreak(w, pos, here)) return null;
                if (Tooling.inspect(st).minTier() > maxPickTier) return null;
                toBreak.add(pos);
            }
        }

        BlockPos floorPos = stepFeet.below();
        if (!w.inBounds(floorPos)) return null;
        BlockState floorState = w.state(floorPos);
        if (isFluidOrHazard(floorState)) return null;

        BlockPos placeFloor = null;
        if (!hasSolidFloor(w, floorPos)) {
            if (!hasScaffold || !w.isReplaceable(floorPos) || floorPos.equals(here)) return null;
            placeFloor = floorPos;
        }

        StepKind kind = switch (sy) {
            case -1 -> StepKind.STAIR_DOWN;
            case 1 -> StepKind.STAIR_UP;
            default -> StepKind.WALK_STEP;
        };
        return new StepPlan(kind, stepFeet, List.copyOf(toBreak), placeFloor, kind.name());
    }

    private static StepPlan buildPillarUp(World w, BlockPos here, Set<BlockPos> blockedTiles, int maxPickTier) {
        BlockPos targetFeet = here.above();
        BlockPos headSpace = here.above(2);
        if (!w.inBounds(headSpace) || (blockedTiles != null && blockedTiles.contains(targetFeet))) return null;

        var toBreak = new ArrayList<BlockPos>();
        for (BlockPos pos : List.of(headSpace, targetFeet)) {
            BlockState st = w.state(pos);
            if (isFluidOrHazard(st) || Doors.isDoorOrGate(st)) return null;
            if (!isPassable(w, pos)) {
                if (!isSafeToBreak(w, pos, here)) return null;
                if (Tooling.inspect(st).minTier() > maxPickTier) return null;
                toBreak.add(pos);
            }
        }
        return new StepPlan(StepKind.PILLAR_UP, targetFeet, List.copyOf(toBreak), here, "PILLAR_UP");
    }
}
