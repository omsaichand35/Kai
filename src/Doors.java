package companion;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Lets Kai open hand-operated doors and fence gates blocking his path
 * and cleanly close ones he opened once Kai and the player have stepped clear.
 */
final class Doors {
    private static final int REOPEN_COOLDOWN_TICKS = 40;
    private static final int PASS_HOLD_TICKS = 15;
    private static final int ABANDON_CLOSE_TICKS = 60;

    private Doors() {}

    static boolean isOpenableDoor(BlockState state) {
        return state != null && state.getBlock() instanceof DoorBlock door && door.type().canOpenByHand();
    }

    static boolean isFenceGate(BlockState state) {
        return state != null && state.getBlock() instanceof FenceGateBlock;
    }

    static boolean isDoorOrGate(BlockState state) {
        return state != null && (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock);
    }

    static boolean isOpenableBarrier(BlockState state) {
        if (isOpenableDoor(state)) {
            return !state.hasProperty(DoorBlock.POWERED) || !state.getValue(DoorBlock.POWERED);
        }
        if (isFenceGate(state)) {
            return !state.hasProperty(FenceGateBlock.POWERED) || !state.getValue(FenceGateBlock.POWERED);
        }
        return false;
    }

    static boolean isClosedOpenable(BlockState state) {
        if (!isOpenableBarrier(state)) return false;
        if (state.getBlock() instanceof DoorBlock) return !state.getValue(DoorBlock.OPEN);
        if (state.getBlock() instanceof FenceGateBlock) return !state.getValue(FenceGateBlock.OPEN);
        return false;
    }

    static BlockPos canonicalPos(BlockPos pos, BlockState state) {
        if (pos == null) return null;
        if (state != null && state.getBlock() instanceof DoorBlock
                && state.hasProperty(DoorBlock.HALF)
                && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            return pos.below().immutable();
        }
        return pos.immutable();
    }

    /**
     * Checks whether {@code candidate} lies in front of {@code here} along the horizontal heading toward {@code goal}.
     */
    static boolean isForwardToward(BlockPos here, BlockPos candidate, BlockPos goal) {
        if (here == null || candidate == null || goal == null) return false;
        double gx = goal.getX() - here.getX();
        double gz = goal.getZ() - here.getZ();
        double dGoal = Math.hypot(gx, gz);
        if (dGoal < 1.2) return false;

        double bx = candidate.getX() - here.getX();
        double bz = candidate.getZ() - here.getZ();
        double dBarrier = Math.hypot(bx, bz);
        if (dBarrier < 0.8) return true;
        if (dBarrier > dGoal + 1.0) return false;

        double dot = (gx * bx + gz * bz) / (dGoal * dBarrier);
        return dot >= 0.30;
    }

    static boolean shouldCloseOpened(int openedTick, int now, boolean entered,
                                     double kaiHorizSq, double kaiVertDiff,
                                     double playerHorizSq, double playerVertDiff,
                                     boolean entityBlockingDoorway) {
        if (entityBlockingDoorway) return false;
        if (playerHorizSq <= 4.4 && playerVertDiff <= 2.2) return false;
        boolean kaiClear = kaiHorizSq >= 3.4 || kaiVertDiff > 2.2;
        if (!kaiClear) return false;
        int age = now - openedTick;
        return (entered && age >= PASS_HOLD_TICKS) || age >= ABANDON_CLOSE_TICKS;
    }

    private static boolean permittedToToggle(ServerPlayer p, ServerLevel level, BlockPos pos) {
        return p != null && level != null && pos != null
            && !p.isSpectator()
            && level.hasChunkAt(pos)
            && level.getWorldBorder().isWithinBounds(pos)
            && level.mayInteract(p, pos);
    }

    static boolean canSeeBarrier(Villager v, ServerLevel level, BlockPos canonicalPos, BlockState state) {
        if (canonicalPos.distSqr(v.blockPosition()) <= 2) return true;
        Vec3 eye = v.getEyePosition();
        Vec3 aim = Vec3.atCenterOf(state.getBlock() instanceof DoorBlock ? canonicalPos.above() : canonicalPos);
        BlockHitResult hit = level.clip(new ClipContext(eye, aim, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, v));
        if (hit.getType() != HitResult.Type.BLOCK) return true;
        BlockPos hitPos = hit.getBlockPos();
        return hitPos.equals(canonicalPos) || hitPos.equals(canonicalPos.above());
    }

    static final class PassageController {
        private static final class OpenEntry {
            final int openedTick;
            final boolean door;
            boolean entered;

            OpenEntry(int openedTick, boolean door) {
                this.openedTick = openedTick;
                this.door = door;
            }
        }

        private String activeDim = "";
        private final Map<BlockPos, OpenEntry> opened = new LinkedHashMap<>();
        private final Map<BlockPos, Integer> reopenCooldownUntil = new HashMap<>();

        void reset() {
            opened.clear();
            reopenCooldownUntil.clear();
            activeDim = "";
        }

        void tick(ServerPlayer p, Villager v, BlockPos goalPos, int now) {
            if (p == null || v == null || !v.isAlive()) return;
            preparePath(p, v, goalPos, now);
            closeCleared(p, v, now);
        }

        boolean preparePath(ServerPlayer p, Villager v, BlockPos goalPos, int now) {
            if (p == null || v == null || !v.isAlive() || !(v.level() instanceof ServerLevel level)) return false;
            String dim = level.dimension().identifier().toString();
            if (!dim.equals(activeDim)) {
                reset();
                activeDim = dim;
            }

            boolean openedAny = false;
            // 1) Open closed wooden doors & gates sitting directly inside active navigation nodes.
            Path path = v.getNavigation().getPath();
            if (path != null && !path.isDone()) {
                int start = Math.max(0, path.getNextNodeIndex() - 1);
                int end = Math.min(path.getNodeCount() - 1, path.getNextNodeIndex() + 2);
                for (int i = start; i <= end; i++) {
                    BlockPos nodePos = path.getNodePos(i);
                    if (nodePos.distSqr(v.blockPosition()) <= 16) {
                        if (tryOpenAt(p, v, level, nodePos, now, true)) openedAny = true;
                        if (tryOpenAt(p, v, level, nodePos.above(), now, true)) openedAny = true;
                    }
                }
            }

            // 2) Open any closed door/gate Kai is currently standing inside.
            if (tryOpenAt(p, v, level, v.blockPosition(), now, true)) openedAny = true;
            if (tryOpenAt(p, v, level, v.blockPosition().above(), now, true)) openedAny = true;

            // 3) Probe nearby closed doors & fence gates along the heading toward goalPos.
            if (goalPos != null) {
                boolean pathBlocked = path == null || path.isDone() || !path.canReach();
                BlockPos here = v.blockPosition();
                for (BlockPos pos : BlockPos.withinManhattan(here, 3, 1, 3)) {
                    if (!level.hasChunkAt(pos)) continue;
                    BlockState st = level.getBlockState(pos);
                    if (!isClosedOpenable(st)) continue;
                    BlockPos canon = canonicalPos(pos, st);
                    if (reopenCooldownUntil.getOrDefault(canon, 0) > now && canon.distSqr(here) > 2) continue;
                    if (!canSeeBarrier(v, level, canon, st)) continue;
                    boolean adjacent = canon.distSqr(here) <= 2;
                    if ((isForwardToward(here, canon, goalPos) || (pathBlocked && adjacent))
                            && tryOpenAt(p, v, level, canon, now, false)) {
                        openedAny = true;
                    }
                }
            }
            return openedAny;
        }

        boolean openAt(ServerPlayer p, Villager v, BlockPos pos, int now) {
            if (p == null || v == null || !(v.level() instanceof ServerLevel level)) return false;
            return tryOpenAt(p, v, level, pos, now, true);
        }

        private boolean tryOpenAt(ServerPlayer p, Villager v, ServerLevel level, BlockPos pos, int now, boolean ignoreCooldown) {
            if (pos == null || !level.hasChunkAt(pos)) return false;
            BlockState rawState = level.getBlockState(pos);
            if (!isClosedOpenable(rawState)) return false;
            BlockPos canon = canonicalPos(pos, rawState);
            BlockState state = canon.equals(pos) ? rawState : level.getBlockState(canon);
            if (!isClosedOpenable(state)) return false;
            if (!ignoreCooldown && reopenCooldownUntil.getOrDefault(canon, 0) > now) return false;
            if (!permittedToToggle(p, level, canon)) return false;

            boolean isDoor = state.getBlock() instanceof DoorBlock;
            if (!setBarrierOpen(v, level, canon, state, true)) return false;
            v.swing(InteractionHand.MAIN_HAND);
            opened.putIfAbsent(canon, new OpenEntry(now, isDoor));
            return true;
        }

        void closeCleared(ServerPlayer p, Villager v, int now) {
            if (opened.isEmpty() || p == null || v == null || !(v.level() instanceof ServerLevel level)) return;
            String dim = level.dimension().identifier().toString();
            if (!dim.equals(activeDim)) {
                reset();
                return;
            }
            reopenCooldownUntil.values().removeIf(until -> until <= now);

            var it = opened.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                BlockPos pos = e.getKey();
                OpenEntry info = e.getValue();
                if (!level.hasChunkAt(pos)) continue;

                BlockState state = level.getBlockState(pos);
                if (!isOpenableBarrier(state)) {
                    it.remove();
                    continue;
                }
                boolean currentlyOpen = state.getBlock() instanceof DoorBlock
                    ? state.getValue(DoorBlock.OPEN)
                    : state.getValue(FenceGateBlock.OPEN);
                if (!currentlyOpen) {
                    it.remove();
                    continue;
                }

                double kaiDx = v.getX() - (pos.getX() + 0.5);
                double kaiDz = v.getZ() - (pos.getZ() + 0.5);
                double kaiHorizSq = kaiDx * kaiDx + kaiDz * kaiDz;
                double kaiVertDiff = Math.abs(v.getY() - pos.getY());
                if (kaiHorizSq <= 2.1 && kaiVertDiff <= 1.6) {
                    info.entered = true;
                }

                double pDx = p.getX() - (pos.getX() + 0.5);
                double pDz = p.getZ() - (pos.getZ() + 0.5);
                double pHorizSq = pDx * pDx + pDz * pDz;
                double pVertDiff = Math.abs(p.getY() - pos.getY());

                AABB box = new AABB(
                    pos.getX(), pos.getY(), pos.getZ(),
                    pos.getX() + 1.0, pos.getY() + (info.door ? 2.0 : 1.5), pos.getZ() + 1.0);
                boolean entityInside = !level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive).isEmpty();

                if (shouldCloseOpened(info.openedTick, now, info.entered,
                        kaiHorizSq, kaiVertDiff, pHorizSq, pVertDiff, entityInside)) {
                    if (permittedToToggle(p, level, pos) && setBarrierOpen(v, level, pos, state, false)) {
                        v.swing(InteractionHand.MAIN_HAND);
                        reopenCooldownUntil.put(pos, now + REOPEN_COOLDOWN_TICKS);
                    }
                    it.remove();
                }
            }
        }

        private static boolean setBarrierOpen(Villager v, ServerLevel level, BlockPos pos, BlockState state, boolean open) {
            if (state.getBlock() instanceof DoorBlock door) {
                if (!door.type().canOpenByHand()) return false;
                door.setOpen(v, level, state, pos, open);
                return true;
            }
            if (state.getBlock() instanceof FenceGateBlock) {
                level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, open), 10);
                level.playSound(null, pos, open ? SoundEvents.FENCE_GATE_OPEN : SoundEvents.FENCE_GATE_CLOSE,
                    SoundSource.BLOCKS, 1.0f, 1.0f);
                level.gameEvent(v, open ? GameEvent.BLOCK_OPEN : GameEvent.BLOCK_CLOSE, pos);
                return true;
            }
            return false;
        }
    }
}
