package companion;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Event-driven teammate callouts & curiosity powered by Survey + NIM:
 * spots high-signal discoveries (villages, spawners, chests, exposed diamonds, mineshafts)
 * and dusk without nearby beds/home, speaking concisely at most once per cooldown window.
 */
final class Curiosity {
    static final int CALLOUT_COOLDOWN_TICKS = 1400; // 70 seconds (within 60-90s anti-spam cadence)
    static final int SCAN_INTERVAL_TICKS = 100;     // 5 seconds between lightweight indexed checks
    static final int STARTUP_GRACE_TICKS = 200;
    private static final int FOLLOWUP_WINDOW_TICKS = 1200;
    private static final int HOME_EXCLUSION_SQ = 28 * 28;
    private static final int DUSK_HOME_DIST_SQ = 32 * 32;
    private static final int ALERT_DEDUPE_SQ = 24 * 24;

    private static final BlockQuery SPAWNER_Q = BlockQuery.ofBlocks("spawner",
        Set.of(Blocks.SPAWNER, Blocks.TRIAL_SPAWNER), false);
    private static final BlockQuery MINESHAFT_Q = BlockQuery.ofBlocks("mineshaft",
        Set.of(Blocks.RAIL, Blocks.POWERED_RAIL, Blocks.DETECTOR_RAIL, Blocks.ACTIVATOR_RAIL, Blocks.COBWEB), false);
    private static final BlockQuery VILLAGE_Q = BlockQuery.ofBlocks("village",
        Set.of(Blocks.BELL, Blocks.LECTERN), false);
    private static final BlockQuery DIAMOND_EXPOSED_Q = BlockQuery.ofBlocks("exposed diamond",
        Set.of(Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE, Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE), true);
    private static final BlockQuery CHEST_Q = BlockQuery.ofBlocks("chest",
        Set.of(Blocks.CHEST, Blocks.BARREL, Blocks.TRAPPED_CHEST), false);

    record Discovery(String kind, String summary, String markSlug, BlockPos pos) {}

    private Curiosity() {}

    static boolean canEmitCallout(int now, int lastCalloutTick, int startupGrace, int cooldown) {
        if (now < startupGrace) return false;
        return lastCalloutTick < 0 || now - lastCalloutTick >= cooldown;
    }

    static boolean shouldAlertDusk(String dimension, long overworldClockTime, boolean isDarkOutside,
                                   BlockPos playerPos, BlockPos homePos, boolean hasBedNearby,
                                   boolean playerSleeping, long lastDuskDayAlerted) {
        if (!"minecraft:overworld".equals(dimension) || playerPos == null) return false;
        if (playerSleeping || hasBedNearby) return false;
        if (homePos != null && playerPos.distSqr(homePos) <= DUSK_HOME_DIST_SQ) return false;

        long dayIndex = Math.floorDiv(overworldClockTime, 24000L);
        if (dayIndex == lastDuskDayAlerted) return false;
        long timeOfDay = Math.floorMod(overworldClockTime, 24000L);
        return (timeOfDay >= 11600L && timeOfDay < 14200L) || (isDarkOutside && timeOfDay >= 11600L && timeOfDay < 16000L);
    }

    static String cardinalDirection(BlockPos from, BlockPos to) {
        if (from == null || to == null) return "nearby";
        double dx = (double) to.getX() - from.getX();
        double dz = (double) to.getZ() - from.getZ();
        if (Math.hypot(dx, dz) <= 3.0) return "right nearby";
        int sector = Math.floorMod((int) Math.round(Math.atan2(dx, -dz) * 4.0 / Math.PI), 8);
        return List.of("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest").get(sector);
    }

    static Discovery detectIndexedDiscovery(Survey survey, Survey.ChunkReader reader,
                                            BlockPos origin, BlockPos homePos,
                                            Collection<BlockPos> alreadyAlerted) {
        if (survey == null || reader == null || origin == null) return null;

        Discovery best = firstFresh(survey.findIndexedNearby(reader, origin, SPAWNER_Q, 8, 6, false),
            "spawner", "spawner", origin, homePos, alreadyAlerted, false, reader);
        if (best != null) return best;

        best = firstFresh(survey.findIndexedNearby(reader, origin, DIAMOND_EXPOSED_Q, 8, 6, true),
            "diamond", "exposed diamond ore", origin, homePos, alreadyAlerted, false, reader);
        if (best != null) return best;

        best = firstFresh(survey.findIndexedNearby(reader, origin, MINESHAFT_Q, 8, 6, false),
            "mineshaft", "abandoned mineshaft", origin, homePos, alreadyAlerted, true, reader);
        if (best != null) return best;

        best = firstFresh(survey.findIndexedNearby(reader, origin, VILLAGE_Q, 12, 6, false),
            "village", "village structure", origin, homePos, alreadyAlerted, false, reader);
        if (best != null) return best;

        return firstFresh(survey.findIndexedNearby(reader, origin, CHEST_Q, 8, 6, false),
            "chest", "chest", origin, homePos, alreadyAlerted, false, reader);
    }

    private static Discovery firstFresh(List<Survey.Match> matches, String kind, String baseNoun,
                                        BlockPos origin, BlockPos homePos,
                                        Collection<BlockPos> alreadyAlerted, boolean requireUnderground,
                                        Survey.ChunkReader reader) {
        for (Survey.Match m : matches) {
            BlockPos pos = m.pos();
            if (pos.distSqr(origin) <= 16) continue;
            if (requireUnderground && pos.getY() >= 60) continue;
            if (homePos != null && pos.distSqr(homePos) <= HOME_EXCLUSION_SQ) continue;
            if (isNearAlerted(pos, alreadyAlerted)) continue;

            String detail = enrichDiscoveryDetail(reader, pos, kind, baseNoun);
            String slug = kind + "_" + Math.abs(pos.getX()) + "_" + Math.abs(pos.getZ());
            if (slug.length() > 24) slug = slug.substring(0, 24);
            slug = slug.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
            return new Discovery(kind, detail, slug, pos.immutable());
        }
        return null;
    }

    private static String enrichDiscoveryDetail(Survey.ChunkReader reader, BlockPos pos, String kind, String baseNoun) {
        boolean hasChest = kind.equals("chest");
        boolean hasSpawner = kind.equals("spawner");
        boolean hasIron = false;
        boolean hasMossy = false;
        boolean hasRail = kind.equals("mineshaft");
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    Block b = Survey.blockAt(reader, pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz).getBlock();
                    if (b == Blocks.CHEST || b == Blocks.BARREL) hasChest = true;
                    else if (b == Blocks.SPAWNER || b == Blocks.TRIAL_SPAWNER) hasSpawner = true;
                    else if (b == Blocks.IRON_ORE || b == Blocks.DEEPSLATE_IRON_ORE) hasIron = true;
                    else if (b == Blocks.MOSSY_COBBLESTONE) hasMossy = true;
                    else if (b == Blocks.RAIL || b == Blocks.COBWEB) hasRail = true;
                }
            }
        }
        String caveSuffix = pos.getY() < 60 ? " in a cave" : "";
        if (hasSpawner && hasChest) return "a spawner and a chest" + caveSuffix;
        if (hasChest && hasMossy) return "a dungeon chest and mossy cobble" + caveSuffix;
        if (hasChest && hasIron) return "iron ore and a chest" + caveSuffix;
        if (hasRail && hasChest) return "an abandoned mineshaft with a chest" + caveSuffix;
        return "a " + baseNoun + (kind.equals("village") ? "" : caveSuffix);
    }

    private static boolean isNearAlerted(BlockPos pos, Collection<BlockPos> alerted) {
        if (alerted == null) return false;
        for (BlockPos prev : alerted) {
            if (prev.distSqr(pos) <= ALERT_DEDUPE_SQ) return true;
        }
        return false;
    }

    static boolean isFollowUpMarkRequest(String prompt) {
        if (prompt == null || prompt.isBlank()) return false;
        String w = normalize(prompt);
        return w.equals("yes") || w.equals("yeah") || w.equals("yep") || w.equals("sure") || w.equals("ok")
            || w.matches("(?:yes )?(?:please )?(?:mark it|mark that|mark the spot|save it|save that|save that spot|point me there|guide me there|show me where)");
    }

    static boolean isFollowUpShelterRequest(String prompt) {
        if (prompt == null || prompt.isBlank()) return false;
        String w = normalize(prompt);
        return w.matches("(?:yes )?(?:please )?(?:dig|build|make) (?:us )?(?:a )?(?:quick )?shelter.*");
    }

    static boolean isFollowUpHomeRequest(String prompt) {
        if (prompt == null || prompt.isBlank()) return false;
        String w = normalize(prompt);
        return w.matches("(?:let s |lets )?(?:head|go) home.*") || w.equals("home");
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]+", " ").replaceAll("\\s+", " ").strip();
    }

    static final class Controller {
        private int lastCalloutTick = -10000;
        private int nextScanTick = STARTUP_GRACE_TICKS;
        private long lastDuskDay = -1;
        private boolean inFlight;
        private final List<BlockPos> alertedSpots = new ArrayList<>();
        private Discovery pendingDiscovery;
        private String pendingDiscoveryDim = "";
        private int pendingDiscoveryUntil;
        private int pendingDuskUntil;

        boolean hasPendingDiscovery(int now) {
            return pendingDiscovery != null && now <= pendingDiscoveryUntil;
        }

        boolean hasPendingDusk(int now) {
            return now <= pendingDuskUntil;
        }

        void tick(MinecraftServer server, ServerPlayer p, Villager v, Survey kaiSurvey,
                  BlockPos homePos, String model, Supplier<String> stateSupplier,
                  Conversation mem, IntSupplier revisionSupplier, int now,
                  boolean suppressed) {
            if (server == null || p == null || v == null || !v.isAlive() || kaiSurvey == null) return;
            if (suppressed || inFlight) return;
            if (now < nextScanTick) return;
            nextScanTick = now + SCAN_INTERVAL_TICKS;
            if (!canEmitCallout(now, lastCalloutTick, STARTUP_GRACE_TICKS, CALLOUT_COOLDOWN_TICKS)) return;

            ServerLevel level = ChunkAnchor.levelOf(v, p);
            if (p.level() != level || v.distanceTo(p) > 28.0f) return;
            String dim = level.dimension().identifier().toString();

            // 1) Dusk-far-from-home alert (once per evening).
            boolean hasBed = hasAnyBedNear(level, p.blockPosition()) || hasAnyBedNear(level, v.blockPosition());
            long clock = level.getOverworldClockTime();
            if (shouldAlertDusk(dim, clock, level.isDarkOutside(), p.blockPosition(), homePos,
                    hasBed, p.isSleeping(), lastDuskDay)) {
                lastDuskDay = Math.floorDiv(clock, 24000L);
                lastCalloutTick = now;
                pendingDuskUntil = now + FOLLOWUP_WINDOW_TICKS;
                String offlineLine = "Sun's going down and we don't have beds placed—should I dig us a quick shelter or head home?";
                String eventPrompt = "Sun is setting while far from home with no beds placed nearby. Suggest digging a quick shelter or heading home.";
                emitReaction(server, p, v, model, stateSupplier.get(), eventPrompt,
                    offlineLine, "Dusk falling far from home with no beds.", mem, revisionSupplier);
                return;
            }

            // 2) Survey curiosity callout for notable discovered structures/exposed diamond/spawners.
            Discovery found = detectIndexedDiscovery(kaiSurvey, Survey.serverReader(level),
                p.blockPosition(), homePos, alertedSpots);
            if (found != null) {
                alertedSpots.add(found.pos());
                if (alertedSpots.size() > 32) alertedSpots.removeFirst();
                pendingDiscovery = found;
                pendingDiscoveryDim = dim;
                pendingDiscoveryUntil = now + FOLLOWUP_WINDOW_TICKS;
                lastCalloutTick = now;

                String dir = cardinalDirection(p.blockPosition(), found.pos());
                int dist = (int) Math.round(Math.hypot(found.pos().getX() - p.getX(), found.pos().getZ() - p.getZ()));
                String offlineLine = "Wait—I spotted " + found.summary() + " just " + dir + " of here (~" + dist
                    + " blocks), want me to mark it?";
                String eventPrompt = "Survey spotted " + found.summary() + " " + dir + " (~" + dist
                    + " blocks away, Y=" + found.pos().getY() + "). Tell the player and ask if they want it marked.";
                emitReaction(server, p, v, model, stateSupplier.get(), eventPrompt,
                    offlineLine, "Spotted " + found.summary() + " " + dir + ".", mem, revisionSupplier);
            }
        }

        private void emitReaction(MinecraftServer server, ServerPlayer p, Villager v,
                                  String model, String stateSnapshot, String eventPrompt,
                                  String fallbackLine, String noteText,
                                  Conversation mem, IntSupplier revisionSupplier) {
            if (!Nim.ready()) {
                deliverCallout(p, fallbackLine, noteText, mem);
                return;
            }
            int ticket = revisionSupplier.getAsInt();
            inFlight = true;
            String context = mem != null ? mem.context(stateSnapshot) : stateSnapshot;
            CompletableFuture.supplyAsync(() -> Nim.callout(model, context, eventPrompt))
                .thenCompose(f -> f)
                .whenComplete((reply, error) -> server.execute(() -> {
                    inFlight = false;
                    if (p.isRemoved() || !v.isAlive() || revisionSupplier.getAsInt() != ticket) return;
                    String text = (error == null && reply != null && !reply.isBlank()) ? reply : fallbackLine;
                    deliverCallout(p, text, noteText, mem);
                }));
        }

        private static void deliverCallout(ServerPlayer p, String text, String noteText, Conversation mem) {
            Kai.say(p, text);
            if (mem != null) {
                mem.remember("(noticed nearby) " + noteText, text);
                mem.note(noteText);
            }
        }

        String tryHandleFollowUp(MinecraftServer server, ServerPlayer p, Villager v, Atlas atlas, Path worldRoot,
                                 SimpleContainer bag, Survey survey, Conversation mem, String rawPrompt, int now) {
            if (p == null || v == null || rawPrompt == null) return null;
            if (pendingDiscovery != null && now <= pendingDiscoveryUntil && isFollowUpMarkRequest(rawPrompt)) {
                Discovery d = pendingDiscovery;
                pendingDiscovery = null;
                pendingDiscoveryUntil = 0;
                var spot = new Atlas.Spot(pendingDiscoveryDim, d.pos());
                atlas.point(now, spot, d.kind());
                String res = atlas.command(worldRoot, now, spot, "mark", d.markSlug(), spot);
                String reply = "Marked " + d.summary() + " as '" + d.markSlug() + "' and pointed your compass "
                    + cardinalDirection(p.blockPosition(), d.pos()) + ".";
                if (res.startsWith("Use ")) reply = "Pointed your compass to " + d.summary() + " at " + d.pos().toShortString() + ".";
                if (mem != null) mem.note("Marked " + d.summary() + " at " + d.pos().toShortString() + ".");
                return reply;
            }
            if (now <= pendingDuskUntil) {
                if (isFollowUpHomeRequest(rawPrompt)) {
                    pendingDuskUntil = 0;
                    var here = new Atlas.Spot(p.level().dimension().identifier().toString(), p.blockPosition());
                    String res = atlas.command(worldRoot, now, here, "guide", "home", here);
                    return res.startsWith("No saved")
                        ? "We don't have a home landmark yet—say 'Kai, set home here' or tell me to dig a quick shelter!"
                        : "Guiding us back home—stay close!";
                }
                if (isFollowUpShelterRequest(rawPrompt)) {
                    pendingDuskUntil = 0;
                    return digQuickShelter(p, v, bag, survey);
                }
            }
            return null;
        }

        static String digQuickShelter(ServerPlayer p, Villager v, SimpleContainer bag, Survey survey) {
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            BlockPos start = p.blockPosition();
            var world = Miner.serverWorld(level);
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos step1 = start.relative(dir);
                BlockPos step2 = step1.relative(dir);
                if (!level.hasChunkAt(step2) || !Wood.permitted(p, level, step1) || !Wood.permitted(p, level, step2)) continue;
                List<BlockPos> carve = List.of(step1.above(), step1, step2.above(), step2);
                boolean safe = true;
                for (BlockPos bp : carve) {
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir() || st.canBeReplaced()) continue;
                    if (!Miner.isSafeToBreak(world, bp, start) || Tooling.inspect(st).minTier() > Tooling.maxPickaxeTier(bag)) {
                        safe = false;
                        break;
                    }
                }
                BlockPos floor2 = step2.below();
                if (!safe || !Miner.hasSolidFloor(world, floor2)) continue;

                int broke = 0;
                for (BlockPos bp : carve) {
                    if (!level.getBlockState(bp).isAir() && level.destroyBlock(bp, true, v, 512)) {
                        broke++;
                        if (survey != null) survey.invalidate(bp);
                    }
                }
                if (broke > 0 || level.isEmptyBlock(step2)) {
                    if (bag.countItem(Items.TORCH) > 0 && level.isEmptyBlock(step2)) {
                        var spot = Survival.chooseLiveTorchPlacement(level, step2);
                        if (spot != null && Miner.consumeScaffoldItem(bag, Items.TORCH)) {
                            level.setBlockAndUpdate(spot.pos(), spot.state());
                            if (survey != null) survey.invalidate(spot.pos());
                        }
                    }
                    v.swing(InteractionHand.MAIN_HAND);
                    return "Carved and lit a quick shelter nook right " + dir.getName() + " of us at " + step2.toShortString() + "!";
                }
            }
            return "Couldn't safely carve a shelter wall right here—let's step up to higher dirt or head home.";
        }

        private static boolean hasAnyBedNear(ServerLevel level, BlockPos center) {
            for (BlockPos pos : BlockPos.withinManhattan(center, 10, 4, 10)) {
                if (!level.hasChunkAt(pos)) continue;
                if (level.getBlockState(pos).getBlock() instanceof BedBlock) return true;
            }
            return false;
        }
    }
}
