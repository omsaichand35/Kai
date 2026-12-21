package companion;

import java.util.*;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Keeps Kai with the player during overland, boat, and portal travel:
 * scales follow speed, rides as an open passenger in boats/rafts,
 * recovers unloaded or cross-dimension entities, and teleports safely beside the player.
 */
final class Travel {
    private static final int TELEPORT_COOLDOWN_TICKS = 60;
    private static final int CHUNK_RECOVERY_COOLDOWN_TICKS = 40;
    static final double TELEPORT_DIST_SQ = 24.0 * 24.0;
    static final double VERTICAL_ESCAPE_DIST_SQ = 14.0 * 14.0;
    static final double BOAT_TELEPORT_DIST_SQ = 20.0 * 20.0;

    interface LandingWorld {
        boolean inBounds(BlockPos pos);
        boolean isFreeSpace(BlockPos pos);
        boolean isSolidSupport(BlockPos pos);
        boolean isHazard(BlockPos pos);
    }

    private Travel() {}

    static double followSpeed(double distance) {
        if (distance <= 8.0) return 0.72;
        if (distance <= 16.0) return 0.86;
        return 0.98;
    }

    static boolean shouldCatchUpTeleport(boolean following, boolean onExpedition, boolean menuOpen,
                                         boolean playerInBoat, boolean playerGrounded,
                                         double distSq, int vertDiff, boolean crossDimension) {
        if (!following || onExpedition || menuOpen) return false;
        if (crossDimension) return playerGrounded || playerInBoat;
        if (playerInBoat) return distSq >= BOAT_TELEPORT_DIST_SQ;
        if (!playerGrounded) return false;
        if (vertDiff >= 10 && distSq >= VERTICAL_ESCAPE_DIST_SQ) return true;
        return distSq >= TELEPORT_DIST_SQ;
    }

    static boolean isLandingHazard(BlockState state) {
        if (state == null) return true;
        if (Miner.isFluidOrHazard(state)) return true;
        Block b = state.getBlock();
        return b == Blocks.NETHER_PORTAL || b == Blocks.END_PORTAL || b == Blocks.END_GATEWAY;
    }

    static boolean isValidFloorBlock(BlockState state) {
        if (state == null || isLandingHazard(state)) return false;
        Block b = state.getBlock();
        return !(b instanceof LeavesBlock) && !Doors.isDoorOrGate(state);
    }

    static BlockPos findSafeLanding(LandingWorld w, BlockPos anchor) {
        if (w == null || anchor == null) return null;
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (int r = 1; r <= 4; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    for (int dy = -2; dy <= 2; dy++) {
                        BlockPos feet = anchor.offset(dx, dy, dz);
                        if (feet.equals(anchor)) continue;
                        BlockPos head = feet.above();
                        BlockPos floor = feet.below();
                        if (!w.inBounds(feet) || !w.inBounds(head) || !w.inBounds(floor)) continue;
                        if (w.isHazard(feet) || w.isHazard(head) || w.isHazard(floor)) continue;
                        if (!w.isFreeSpace(feet) || !w.isFreeSpace(head)) continue;
                        if (!w.isSolidSupport(floor)) continue;
                        double score = Math.abs(dy) * 5.0 + feet.distSqr(anchor);
                        if (score < bestScore) {
                            bestScore = score;
                            best = feet.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    static BlockPos findLiveLanding(ServerLevel level, Villager template, BlockPos anchor) {
        if (level == null || anchor == null) return null;
        LandingWorld world = new LandingWorld() {
            @Override
            public boolean inBounds(BlockPos pos) {
                return level.hasChunkAt(pos)
                    && level.getWorldBorder().isWithinBounds(pos)
                    && pos.getY() > level.getMinY()
                    && pos.getY() < level.getMaxY() - 2;
            }

            @Override
            public boolean isFreeSpace(BlockPos pos) {
                if (!level.hasChunkAt(pos)) return false;
                BlockState s = level.getBlockState(pos);
                return s.getCollisionShape(level, pos).isEmpty() && !isLandingHazard(s);
            }

            @Override
            public boolean isSolidSupport(BlockPos pos) {
                if (!level.hasChunkAt(pos)) return false;
                BlockState s = level.getBlockState(pos);
                return isValidFloorBlock(s) && s.isFaceSturdy(level, pos, Direction.UP);
            }

            @Override
            public boolean isHazard(BlockPos pos) {
                if (!level.hasChunkAt(pos)) return true;
                return isLandingHazard(level.getBlockState(pos));
            }
        };

        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int r = 1; r <= 4; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    for (int dy = -2; dy <= 2; dy++) {
                        BlockPos feet = anchor.offset(dx, dy, dz);
                        if (feet.equals(anchor)) continue;
                        BlockPos head = feet.above();
                        BlockPos floor = feet.below();
                        if (!world.inBounds(feet) || !world.inBounds(head) || !world.inBounds(floor)) continue;
                        if (world.isHazard(feet) || world.isHazard(head) || world.isHazard(floor)) continue;
                        if (!world.isFreeSpace(feet) || !world.isFreeSpace(head)) continue;
                        if (!world.isSolidSupport(floor)) continue;
                        if (template != null) {
                            AABB box = template.getType().getSpawnAABB(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
                            if (!level.noCollision(box)) continue;
                        }
                        double score = Math.abs(dy) * 5.0 + feet.distSqr(anchor);
                        if (score < bestScore) {
                            bestScore = score;
                            best = feet.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    static AbstractBoat joinablePlayerBoat(ServerPlayer p) {
        if (p == null || !p.isAlive() || !(p.getVehicle() instanceof AbstractBoat boat)) return null;
        if (!boat.isAlive() || boat instanceof AbstractChestBoat) return null;
        if (boat.getPassengers().size() >= 2) return null;
        if (boat.isEyeInFluid(FluidTags.WATER)) return null;
        return boat;
    }

    static ServerLevel findDimension(MinecraftServer server, String dimId) {
        if (server == null || dimId == null) return null;
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().identifier().toString().equals(dimId)) return level;
        }
        return null;
    }

    static ServerLevel addRecoveryTicket(MinecraftServer server, Atlas.Spot spot) {
        if (server == null || spot == null) return null;
        ServerLevel targetDim = findDimension(server, spot.dimension());
        if (targetDim == null || !targetDim.getWorldBorder().isWithinBounds(spot.pos())) return null;
        ChunkPos cp = ChunkPos.containing(spot.pos());
        targetDim.getChunkSource().addTicketWithRadius(TicketType.ENDER_PEARL, cp, 3);
        targetDim.getChunk(cp.x(), cp.z());
        return targetDim;
    }

    static void removeRecoveryTicket(ServerLevel targetDim, Atlas.Spot spot) {
        if (targetDim == null || spot == null) return;
        targetDim.getChunkSource().removeTicketWithRadius(TicketType.ENDER_PEARL, ChunkPos.containing(spot.pos()), 3);
    }

    static final class CatchUpController {
        private int nextTeleportTick;
        private int nextRecoveryTick;

        Villager locateOrRecover(MinecraftServer server, ServerPlayer p, UUID id,
                                 Atlas.Spot lastSeen, boolean allowChunkLoad, int now) {
            if (server == null || p == null || id == null) return null;

            if (p.level().getEntity(id) instanceof Villager v && v.entityTags().contains(Kai.TAG)) {
                return v;
            }
            Entity inOtherLoaded = p.level().getEntityInAnyDimension(id);
            if (inOtherLoaded instanceof Villager v && v.entityTags().contains(Kai.TAG)) {
                return v;
            }
            if (!allowChunkLoad || lastSeen == null || now < nextRecoveryTick) return null;
            nextRecoveryTick = now + CHUNK_RECOVERY_COOLDOWN_TICKS;

            ServerLevel targetDim = findDimension(server, lastSeen.dimension());
            if (targetDim == null || !targetDim.getWorldBorder().isWithinBounds(lastSeen.pos())) return null;
            targetDim.getChunk(
                SectionPos.blockToSectionCoord(lastSeen.pos().getX()),
                SectionPos.blockToSectionCoord(lastSeen.pos().getZ()));
            Entity recovered = targetDim.getEntity(id);
            return (recovered instanceof Villager v && v.entityTags().contains(Kai.TAG)) ? v : null;
        }

        boolean tickBoatPassenger(ServerPlayer p, Villager v, Doors.PassageController doors, int now, boolean following) {
            if (p == null || v == null || !v.isAlive()) return false;

            if (v.getVehicle() instanceof AbstractBoat riding) {
                if (following && p.isAlive() && p.getVehicle() == riding && riding.isAlive()) {
                    v.getNavigation().stop();
                    v.resetFallDistance();
                    if (v.distanceTo(p) < 6.0f) v.getLookControl().setLookAt(p, 20, 20);
                    return true;
                }
                v.stopRiding();
                v.resetFallDistance();
                return false;
            }

            if (!following || v.isPassenger()) return false;
            AbstractBoat boat = joinablePlayerBoat(p);
            if (boat == null || v.level() != boat.level()) return false;

            double dBoat = v.distanceTo(boat);
            if (dBoat <= 5.5) {
                v.getNavigation().stop();
                v.resetFallDistance();
                if (v.startRiding(boat)) {
                    v.swing(InteractionHand.MAIN_HAND);
                    boat.level().playSound(null, boat.getX(), boat.getY(), boat.getZ(),
                        SoundEvents.BOAT_PADDLE_WATER, SoundSource.NEUTRAL, 0.5f, 1.1f);
                    return true;
                }
            }
            if (dBoat <= 20.0) {
                if (doors != null) doors.preparePath(p, v, boat.blockPosition(), now);
                v.getNavigation().moveTo(boat, 0.95);
                if (v.isInWater()) v.getJumpControl().jump();
                return true;
            }
            return false;
        }

        Villager tickCatchUp(MinecraftServer server, ServerPlayer p, Villager v, Doors.PassageController doors,
                             int now, boolean following, boolean onExpedition, boolean menuOpen,
                             Consumer<Villager> onReplaced) {
            if (server == null || p == null || v == null || !v.isAlive()) return v;

            AbstractBoat openBoat = joinablePlayerBoat(p);
            boolean playerInBoat = p.getVehicle() instanceof AbstractBoat;
            boolean crossDim = v.level() != p.level();
            double distSq = crossDim ? Double.POSITIVE_INFINITY : v.distanceToSqr(p);
            int vertDiff = crossDim ? 100 : Math.abs(v.getBlockY() - p.getBlockY());
            boolean playerGrounded = p.onGround() && !p.isInLiquid() && !p.isFallFlying();

            if (!shouldCatchUpTeleport(following, onExpedition, menuOpen, playerInBoat, playerGrounded, distSq, vertDiff, crossDim)) {
                return v;
            }
            if (now < nextTeleportTick) return v;

            if (openBoat != null) {
                Villager moved = warpTo(server, p, v, p.level(),
                    new Vec3(openBoat.getX(), openBoat.getY() + 0.25, openBoat.getZ()), doors, onReplaced);
                if (moved != null && moved.isAlive()) {
                    moved.startRiding(openBoat);
                    nextTeleportTick = now + TELEPORT_COOLDOWN_TICKS;
                    return moved;
                }
                return v;
            }

            BlockPos landing = findLiveLanding(p.level(), v, p.blockPosition());
            if (landing == null) return v;
            Villager moved = warpTo(server, p, v, p.level(),
                new Vec3(landing.getX() + 0.5, landing.getY(), landing.getZ() + 0.5), doors, onReplaced);
            if (moved != null && moved.isAlive()) {
                nextTeleportTick = now + TELEPORT_COOLDOWN_TICKS;
                p.level().playSound(null, moved.getX(), moved.getY(), moved.getZ(),
                    SoundEvents.PLAYER_TELEPORT, SoundSource.NEUTRAL, 0.45f, 1.15f);
                return moved;
            }
            return v;
        }

        static Villager warpDirect(MinecraftServer server, ServerPlayer p, Villager v,
                                   Doors.PassageController doors, Consumer<Villager> onReplaced) {
            if (server == null || p == null || v == null || !v.isAlive()) return v;
            ServerLevel destLevel = p.level();
            AbstractBoat openBoat = joinablePlayerBoat(p);
            if (openBoat != null) {
                Villager moved = warpTo(server, p, v, destLevel,
                    new Vec3(openBoat.getX(), openBoat.getY() + 0.25, openBoat.getZ()), doors, onReplaced);
                if (moved != null && moved.isAlive()) {
                    moved.startRiding(openBoat);
                    destLevel.playSound(null, moved.getX(), moved.getY(), moved.getZ(),
                        SoundEvents.PLAYER_TELEPORT, SoundSource.NEUTRAL, 0.55f, 1.15f);
                }
                return moved;
            }

            BlockPos landing = findLiveLanding(destLevel, v, p.blockPosition());
            Vec3 destPos = landing != null
                ? new Vec3(landing.getX() + 0.5, landing.getY(), landing.getZ() + 0.5)
                : new Vec3(p.getX(), p.getY(), p.getZ());
            Villager moved = warpTo(server, p, v, destLevel, destPos, doors, onReplaced);
            if (moved != null && moved.isAlive()) {
                destLevel.playSound(null, moved.getX(), moved.getY(), moved.getZ(),
                    SoundEvents.PLAYER_TELEPORT, SoundSource.NEUTRAL, 0.55f, 1.15f);
            }
            return moved;
        }

        private static Villager warpTo(MinecraftServer server, ServerPlayer p, Villager v, ServerLevel destLevel,
                                       Vec3 destPos, Doors.PassageController doors, Consumer<Villager> onReplaced) {
            boolean crossDim = v.level() != destLevel;
            if (v.isPassenger()) v.stopRiding();
            v.getNavigation().stop();
            v.resetFallDistance();
            v.setDeltaMovement(Vec3.ZERO);
            v.clearFire();
            if (doors != null) doors.reset();

            if (crossDim) {
                Entity moved = v.teleport(new TeleportTransition(
                    destLevel, destPos, Vec3.ZERO, p.getYRot(), 0.0f, Set.of(), TeleportTransition.DO_NOTHING));
                if (moved instanceof Villager mv) {
                    if (onReplaced != null) onReplaced.accept(mv);
                    return mv;
                }
                return v;
            }
            if (v.teleportTo(destLevel, destPos.x, destPos.y, destPos.z, Set.of(), p.getYRot(), 0.0f, false)) {
                return v;
            }
            return v;
        }
    }
}
