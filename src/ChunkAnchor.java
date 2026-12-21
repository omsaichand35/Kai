package companion;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;

/**
 * Keeps a compact entity-ticking + loaded chunk zone around Kai (~1/8th of the player's
 * loaded simulation area) using non-persistent auto-expiring tickets so Kai stays active
 * even when far away from the player or in another dimension.
 */
final class ChunkAnchor {
    private ChunkAnchor() {}

    /**
     * Computes ticket radius (ticketLevel = 33 - radius) so Kai's loaded chunk count
     * ((2*r + 1)^2) is ~1/8th of the player's simulation chunk area, with at least
     * radius=2 (level 31 = entity ticking at Kai's chunk) and at most radius=4 (9x9 loaded / 5x5 entity-ticking).
     */
    static int kaiTicketRadius(int playerSimulationDistance) {
        double targetDiameter = (2.0 * Math.max(1, playerSimulationDistance) + 1.0) / Math.sqrt(8.0);
        int r = (int) Math.round((targetDiameter - 1.0) / 2.0);
        return Math.max(2, Math.min(4, r));
    }

    static int entityTickRadius(int ticketRadius) {
        return Math.max(0, ticketRadius - 2);
    }

    static int loadedChunkCount(int ticketRadius) {
        int d = 2 * ticketRadius + 1;
        return d * d;
    }

    static int kaiSurveyRadius(int playerSimulationDistance, boolean onExpedition) {
        return onExpedition ? Survey.CHUNK_RADIUS : Math.max(2, kaiTicketRadius(playerSimulationDistance) + 1);
    }

    static ServerLevel levelOf(Villager v, net.minecraft.server.level.ServerPlayer fallbackPlayer) {
        return (v != null && v.level() instanceof ServerLevel sl) ? sl
            : (fallbackPlayer != null ? fallbackPlayer.level() : null);
    }

    static final class Tracker {
        private String activeDim = "";
        private ChunkPos activeChunk;
        private int activeRadius;

        int activeLoadedChunks() {
            return activeChunk == null ? 0 : loadedChunkCount(activeRadius);
        }

        int activeRadius() {
            return activeRadius;
        }

        void keepActive(MinecraftServer server, Villager v) {
            if (server == null || v == null || !v.isAlive() || !(v.level() instanceof ServerLevel level)) {
                release(server);
                return;
            }
            int simDist = server.getPlayerList().getSimulationDistance();
            int wantedRadius = kaiTicketRadius(simDist);
            ChunkPos wantedChunk = ChunkPos.containing(v.blockPosition());
            String dim = level.dimension().identifier().toString();

            if (activeChunk != null && (!activeDim.equals(dim) || !activeChunk.equals(wantedChunk) || activeRadius != wantedRadius)) {
                removeTicket(server, activeDim, activeChunk, activeRadius);
                activeChunk = null;
            }

            ServerChunkCache cache = level.getChunkSource();
            cache.addTicketWithRadius(TicketType.ENDER_PEARL, wantedChunk, wantedRadius);
            activeDim = dim;
            activeChunk = wantedChunk;
            activeRadius = wantedRadius;
        }

        void release(MinecraftServer server) {
            if (activeChunk == null) return;
            removeTicket(server, activeDim, activeChunk, activeRadius);
            activeChunk = null;
            activeDim = "";
            activeRadius = 0;
        }

        private static void removeTicket(MinecraftServer server, String dimId, ChunkPos chunk, int radius) {
            if (server == null || chunk == null || radius <= 0) return;
            ServerLevel level = Travel.findDimension(server, dimId);
            if (level == null) return;
            if (radius == 2 && hasLiveEnderPearlInChunk(level, chunk)) {
                // Let the short 40-tick TTL expire naturally if a player Ender Pearl is sharing the same chunk/level.
                return;
            }
            level.getChunkSource().removeTicketWithRadius(TicketType.ENDER_PEARL, chunk, radius);
        }

        private static boolean hasLiveEnderPearlInChunk(ServerLevel level, ChunkPos chunk) {
            int minX = chunk.x() << 4;
            int minZ = chunk.z() << 4;
            AABB box = new AABB(minX, level.getMinY(), minZ, minX + 16.0, level.getMaxY(), minZ + 16.0);
            return !level.getEntitiesOfClass(ThrownEnderpearl.class, box, e -> e.isAlive()).isEmpty();
        }
    }
}
