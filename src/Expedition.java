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
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.*;

final class Expedition {
    private final Forest.Memory memory;
    private final Survey survey;
    private final Planner planner;
    private final SimpleContainer bag;
    private final Forest.Replanter replanter;
    private final Doors.PassageController doors;
    private final Order order;
    private final Order.Delivery delivery;
    private boolean logDelivery() {return delivery.total()>0 && order.product().equals("logs");}
    private int logTotal() {return logDelivery()?delivery.total():requested;}
    private int logHeld() {return gathered+(logDelivery()?delivery.stocked():0);}
    private Planner.Plan plan;
    private final List<Planner.CraftStep> pendingSteps = new ArrayList<>();
    private final Deque<Planner.GatherTask> pendingGathers = new ArrayDeque<>();
    private Planner.GatherTask activeGather;
    private BlockQuery blockQuery;
    private final String dimension;
    private final BlockPos origin;
    private int requested, gathered, gatherBaselineCount, maxRange, deadline;
    private int lastProgress=-1;
    private final int started;
    static int afterProgress(int previous,int started,int now) {
        // Two more minutes after a verified step. Never shorten an existing deadline.
        return Math.max(previous,Math.min(now+2400,started+24000));
    }
    private void progressed(int now) {
        lastProgress=now;
        deadline=afterProgress(deadline,started,now);
    }
    int lastProgress() {return lastProgress;}
    private final Deque<BlockPos> route = new ArrayDeque<>();
    private final Set<BlockPos> visited = new HashSet<>();
    private final Map<Item, Integer> cargo = new LinkedHashMap<>();
    private final Set<Item> preservedTargetDrops = new HashSet<>();
    private final Wood axe = new Wood();
    private final Survival.CombatState combat = new Survival.CombatState();
    private final Survival.TorchState torches = new Survival.TorchState();
    private final Set<BlockPos> surveyedRoots = new HashSet<>();
    private Forest.Tree tree;
    private BlockPos targetBlock, lastMinedPos, placedStationPos;
    private Item placedStationItem;
    private int index, nextScan, nextMove, giveUp, retraceUntil;
    private BlockPos waypoint;
    private Miner.StepPlan activeStep;
    private BlockPos excavatingPos, branchAnchor, quenchPos;
    private int excavateProgress, excavationDuration, stepStartTick, moveStepWait, toolReplans, quenchDeadline;
    private int branchTargetY, branchLegSteps, branchLegLimit = 8, branchTurns, branchTotalSteps, branchStuckTurns;
    private Direction branchDir = Direction.EAST;
    private final Set<BlockPos> blockedSteps = new HashSet<>();
    private final Deque<BlockPos> recentTunnelFeet = new ArrayDeque<>();
    private boolean returning, announced, emptyResults, branchMining, deliverToPlayer = true;
    private String failureReason = "";
    private String backReason = "";
    private String outcome;
    private int handedOver;
    int handedOver() {return handedOver;}
    private final Deque<BlockPos> trail = new ArrayDeque<>();

    Expedition(Forest.Memory memory, ServerPlayer p, Villager v, int now, Order order) {
        this(memory, null, null, p, v, now, order);
    }

    Expedition(Forest.Memory memory, Survey survey, ServerPlayer p, Villager v, int now, Order order) {
        this(memory, survey, null, p, v, now, order);
    }

    Expedition(Forest.Memory memory, Survey survey, Planner planner, ServerPlayer p, Villager v, int now, Order order) {
        this(memory, survey, planner, v.getInventory(), p, v, now, order);
    }

    Expedition(Forest.Memory memory, Survey survey, Planner planner, SimpleContainer bag, ServerPlayer p, Villager v, int now, Order order) {
        this(memory, survey, planner, bag, null, null, p, v, now, order);
    }

    Expedition(Forest.Memory memory, Survey survey, Planner planner, SimpleContainer bag,
               Forest.Replanter replanter, Doors.PassageController doors,
               ServerPlayer p, Villager v, int now, Order order) {
        this(memory,survey,planner,bag,replanter,doors,p,v,now,new Order.Delivery(order,Map.of(),0));
    }

    Expedition(Forest.Memory memory, Survey survey, Planner planner, SimpleContainer bag,
               Forest.Replanter replanter, Doors.PassageController doors,
               ServerPlayer p, Villager v, int now, Order.Delivery delivery) {
        this.started=now;
        this.order = delivery.work();
        this.delivery=delivery;
        cargo.putAll(delivery.held());
        preservedTargetDrops.addAll(cargo.keySet());
        this.memory = memory;
        this.survey = survey;
        this.bag = bag != null ? bag : v.getInventory();
        this.replanter = replanter != null ? replanter : new Forest.Replanter();
        this.doors = doors != null ? doors : new Doors.PassageController();
        ServerLevel initLevel = ChunkAnchor.levelOf(v, p);
        this.dimension = initLevel.dimension().identifier().toString();
        this.origin = v.blockPosition().immutable();
        if (survey != null) axe.onBreak = survey::invalidate;

        Planner activePlanner = planner != null ? planner : Planner.fromLevel(initLevel);
        this.planner = activePlanner;
        if (delivery.ready()) {
            returning=true;
            giveUp=now+1800;
            maxRange=66;
            deadline=giveUp;
            trail.push(origin);
            return;
        }
        BlockQuery initialBlockQ = order.product().equals("block") ? BlockQuery.parse(order.blockQuery()) : null;
        Planner.Plan resolvedPlan = null;
        String planTargetLabel = "";
        if (order.product().equals("craft")) {
            Item target = Order.resolveCraftItem(order.blockQuery());
            boolean table=hasNearbyWorldBlock(initLevel,origin,Blocks.CRAFTING_TABLE);
            boolean furnace=hasNearbyWorldBlock(initLevel,origin,Blocks.FURNACE);
            resolvedPlan = activePlanner.solve(this.bag,target,order.amount(),table,furnace);
            // Only rely on nearby stations if we can finish without leaving.
            if ((table || furnace) && !resolvedPlan.gatherTasks().isEmpty())
                resolvedPlan=activePlanner.solve(this.bag,target,order.amount());
            planTargetLabel = target != null ? target.getName(new ItemStack(target)).getString() : order.blockQuery();
        } else if (initialBlockQ != null) {
            resolvedPlan = activePlanner.solveForBlockGather(this.bag, initialBlockQ.label, initialBlockQ.blocks, order.amount());
            planTargetLabel = initialBlockQ.label;
        }

        if (resolvedPlan != null) {
            this.plan = resolvedPlan;
            if (!plan.possible()) {
                this.emptyResults = true;
                this.failureReason = plan.failureReason();
                this.maxRange = 66;
                this.deadline = now + 4800;
                trail.push(origin);
                return;
            }
            this.pendingSteps.addAll(plan.steps());
            this.pendingGathers.addAll(plan.gatherTasks());

            Survey activeSurvey = survey != null ? survey : new Survey();
            var reader = Survey.serverReader(initLevel);
            double furthest = 0;
            for (var task : pendingGathers) {
                double dist = verifyTaskAvailability(initLevel, activeSurvey, reader, origin, task, now);
                if (dist < 0) {
                    this.emptyResults = true;
                    this.failureReason = "I need " + task.needed() + " " + task.label() + " for " + planTargetLabel
                        + ", but I couldn't find any within 16 chunks.";
                    this.maxRange = 66;
                    this.deadline = now + 4800;
                    trail.push(origin);
                    return;
                }
                furthest = Math.max(furthest, dist);
            }
            int range = (int) Math.ceil(Math.max(96, Math.min(256, furthest + 32)));
            this.maxRange = range;
            this.deadline = now + Math.max(9600, range * 80 + pendingGathers.size() * 1400);
            trail.push(origin);
            if (!pendingGathers.isEmpty()) {
                startNextGather(initLevel, v, now);
            }
            return;
        }

        this.plan = null;
        this.blockQuery = initialBlockQ;
        this.requested = order.needed(this.bag);
        if (requested == 0 && !order.product().equals("explore")) {
            returning = true;
            giveUp = now + 1800;
            maxRange=66;
            deadline=giveUp;
            trail.push(origin);
            return;
        }

        var combined = new LinkedHashSet<BlockPos>();
        double furthest = 0;
        var level = initLevel;
        Survey activeSurvey = survey != null ? survey : new Survey();
        var reader = Survey.serverReader(level);

        if (blockQuery != null) {
            seedBlockRoute(level, activeSurvey, reader, origin, blockQuery, now, combined);
            for (BlockPos pos : combined) furthest = Math.max(furthest, Forest.distance(origin, pos));
            if (combined.isEmpty()) {
                if (Geology.supportsBranchMining(blockQuery, dimension)
                        && Tooling.requiredToolForBlocks(this.bag, blockQuery.blocks) == null) {
                    enterBranchMining(level, v, blockQuery, now);
                    furthest = Math.max(80.0, Math.abs(v.getBlockY() - branchTargetY) + 32.0);
                } else {
                    emptyResults = true;
                    failureReason = "I couldn't find any " + blockQuery.label + " within 16 chunks.";
                }
            }
        } else {
            if (survey != null) {
                for (var found : survey.findTrees(reader, origin, Survey.CHUNK_RADIUS, 8)) {
                    combined.add(found.root());
                    surveyedRoots.add(found.root());
                    furthest = Math.max(furthest, Forest.distance(origin, found.root()));
                }
            }
            combined.addAll(Forest.route(origin, memory.nearby(dimension)));
        }

        route.addAll(combined);
        int range = (int) Math.ceil(Math.max(66, Math.min(256, furthest + 24)));
        maxRange = range;
        deadline = now + Math.max(6000, range * 70);
        trail.push(origin);
    }

    private double verifyTaskAvailability(ServerLevel level, Survey activeSurvey, Survey.ChunkReader reader,
                                          BlockPos from, Planner.GatherTask task, int now) {
        if (task.anyLog()) {
            var trees = activeSurvey.findTrees(reader, from, Survey.CHUNK_RADIUS, 4);
            if (!trees.isEmpty()) return Forest.distance(from, trees.getLast().root());
            var q = BlockQuery.ofBlocks("logs", task.blocks(), false);
            var res = activeSurvey.findNearest(reader, from, q, now, 4);
            return res.matches().isEmpty() ? -1 : res.matches().getFirst().distance();
        }
        var q = BlockQuery.ofBlocks(task.label(), task.blocks(), true);
        var res = activeSurvey.findNearest(reader, from, q, now, 6);
        if (res.matches().isEmpty()) {
            res = activeSurvey.findNearest(reader, from, BlockQuery.ofBlocks(task.label(), task.blocks(), false), now, 6);
        }
        for (var m : res.matches()) {
            if (Wood.mineable(level, m.pos(), level.getBlockState(m.pos()))) return m.distance();
        }
        if (Geology.supportsBranchMining(BlockQuery.ofBlocks(task.label(), task.blocks(), false), dimension)) {
            var profile = Geology.profileFor(task.blocks(), dimension);
            int ty = Geology.clampTargetY(profile, level.getMinY(), level.getMaxY());
            return Math.max(64.0, Math.abs(from.getY() - ty) * 1.5);
        }
        return -1;
    }

    private void seedBlockRoute(ServerLevel level, Survey activeSurvey, Survey.ChunkReader reader,
                                BlockPos from, BlockQuery query, int now, Collection<BlockPos> out) {
        var matchesByPos = new LinkedHashMap<BlockPos, Survey.Match>();
        if (!query.exposedOnly) {
            for (var m : activeSurvey.findNearest(reader, from, query, now, 24).matches()) {
                matchesByPos.putIfAbsent(m.pos(), m);
            }
        }
        var exposedQ = BlockQuery.ofBlocks(query.label, query.blocks, true);
        for (var m : activeSurvey.findNearest(reader, from, exposedQ, now, 16).matches()) {
            matchesByPos.put(m.pos(), m);
        }
        var ranked = new ArrayList<>(matchesByPos.values());
        ranked.sort(Comparator.comparingDouble(m ->
            m.distance() + (m.exposed() ? 0 : 8.0) + Math.abs(m.pos().getY() - from.getY()) * 0.5));
        var world = Miner.serverWorld(level);
        var fallback = new ArrayList<BlockPos>();
        boolean stoneFallbackForbidden = query.matches(Blocks.STONE) || query.matches(Blocks.COBBLESTONE);
        for (var m : ranked) {
            if (!visited.contains(m.pos()) && Wood.mineable(level, m.pos(), level.getBlockState(m.pos()))) {
                if (!Miner.hasAdjacentFluidOrHazard(world, m.pos())) {
                    out.add(m.pos());
                } else if (!stoneFallbackForbidden && !Miner.hasAdjacentLava(world, m.pos())) {
                    fallback.add(m.pos());
                }
            }
        }
        if (out.isEmpty() && !fallback.isEmpty()) {
            out.addAll(fallback);
        }
    }

    private void startNextGather(ServerLevel level, Villager v, int now) {
        pickupStation(level, v);
        if (pendingGathers.isEmpty()) {
            activeGather = null;
            return;
        }
        BlockPos from = v.blockPosition();
        activeGather = pendingGathers.removeFirst();
        if (plan != null && plan.target() == null && pendingGathers.isEmpty()) {
            cargo.keySet().retainAll(preservedTargetDrops);
        }
        gathered = 0;
        requested = activeGather.needed();
        gatherBaselineCount = activeGather.expectedDrop() != Items.AIR
            ? bag.countItem(activeGather.expectedDrop())
            : 0;
        visited.clear();
        route.clear();
        waypoint = null;
        tree = null;
        targetBlock = null;
        searchProgress.reset();
        oreProgress.reset();
        lastMinedPos = null;
        blockedSteps.clear();
        recentTunnelFeet.clear();
        activeStep = null;
        excavatingPos = null;
        excavateProgress = 0;
        branchMining = false;
        branchAnchor = null;
        surveyedRoots.clear();
        announced = false;
        nextScan = now;

        Survey activeSurvey = survey != null ? survey : new Survey();
        var reader = Survey.serverReader(level);
        if (activeGather.anyLog()) {
            blockQuery = null;
            var combined = new LinkedHashSet<BlockPos>();
            for (var found : activeSurvey.findTrees(reader, from, Survey.CHUNK_RADIUS, 8)) {
                combined.add(found.root());
                surveyedRoots.add(found.root());
            }
            combined.addAll(Forest.route(from, memory.nearby(dimension)));
            route.addAll(combined);
        } else {
            blockQuery = BlockQuery.ofBlocks(activeGather.label(), activeGather.blocks(), false);
            seedBlockRoute(level, activeSurvey, reader, from, blockQuery, now, route);
        }
    }

    private boolean fieldWork;
    void finishInField() { fieldWork=!deliverToPlayer; }

    Expedition keepInBag() {
        this.deliverToPlayer = false;
        return this;
    }

    boolean emptySearch() { return emptyResults; }
    String failureMessage() { return failureReason; }
    String planSummary() { return plan != null ? plan.describe() : ""; }
    boolean hasPlan() { return plan != null; }
    boolean isBranchMining() { return branchMining; }
    int branchTargetY() { return branchTargetY; }
    String craftTargetName() {
        if (plan == null) return "";
        if (plan.target() != null) return plan.target().getName(new ItemStack(plan.target())).getString();
        return order.blockQuery() != null ? order.blockQuery() : "items";
    }
    String targetLabel() {
        if (plan != null) return craftTargetName();
        if (blockQuery==null && order.blockQuery()!=null) return order.blockQuery().replace("minecraft:","").replace('_',' ');
        return blockQuery != null ? blockQuery.label : order.product();
    }
    String outcome() { return outcome; }
    Map<Item, Integer> remainingCargo() { return Map.copyOf(cargo); }

    String status() {
        if (branchMining && !returning && blockQuery != null) {
            return "branch-mining Y=" + branchTargetY + " (" + gathered + "/" + requested + " " + blockQuery.label + ")";
        }
        if (plan != null && !returning) {
            if (activeGather != null) {
                return "gathering " + gathered + "/" + requested + " " + activeGather.label();
            }
            return "crafting " + craftTargetName();
        }
        if (logDelivery()) return (returning?"returning with ":"gathering ")+logHeld()+"/"+logTotal()+" logs";
        String noun = plan != null ? craftTargetName() : (blockQuery != null ? blockQuery.label : "logs");
        String phase = returning ? "returning" : (tree != null || targetBlock != null) ? "gathering" : "exploring";
        return phase + " " + gathered + "/" + requested + " " + noun + ", " + visited.size() + " checked";
    }

    void cancel(Villager v) {
        axe.cancel(v);
        clearExcavation(v);
        combat.disarm(v);
        if (v != null && v.level() instanceof ServerLevel sl) {
            pickupStation(sl, v);
            if (quenchPos != null) {
                if (sl.dimension().identifier().toString().equals(dimension))
                    Wingman.reclaimWaterBlock(sl, v, bag, quenchPos, true);
                quenchPos = null;
                quenchDeadline = 0;
            }
        }
        if (v != null) v.getNavigation().stop();
    }

    private void clearExcavation(Villager v) {
        if (excavatingPos != null && v != null) {
            v.level().destroyBlockProgress(v.getId(), excavatingPos, -1);
            v.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        }
        excavatingPos = null;
        excavateProgress = 0;
        activeStep = null;
        stepStartTick = 0;
        moveStepWait = 0;
    }

    private void headBack(ServerPlayer p, Villager v, int now, String why) {
        cancel(v);
        blockedSteps.clear();
        recentTunnelFeet.clear();
        returning = true;
        lastProgress=now;
        searchProgress.reset();
        backReason = why;
        giveUp = now + 2400;
        nextMove = now;
        if(fieldWork) return;
        if (plan != null) {
            Kai.say(p, why + " I'm heading back.");
        } else {
            String unit = blockQuery != null ? " " + blockQuery.label + " block(s)." : " log(s).";
            Kai.say(p, why + " I'm heading back with " + logHeld() + unit);
        }
    }

    private Forest.Tree scan(Villager v) {
        var level = v.level();
        if (waypoint != null && surveyedRoots.contains(waypoint) && Forest.distance(v.blockPosition(), waypoint) <= 10
            && !visited.contains(waypoint) && level.hasChunksAt(waypoint.offset(-2, 0, -2), waypoint.offset(2, 0, 2))) {
            var direct = Forest.tree(waypoint, level::getBlockState);
            visited.add(waypoint);
            if (direct != null) return direct;
        }
        var eye = v.getEyePosition();
        for (var spot : BlockPos.withinManhattan(v.blockPosition(), 10, 4, 10)) {
            if (!level.hasChunkAt(spot) || !Wood.RECIPES.containsKey(level.getBlockState(spot).getBlock())) continue;
            Vec3 center = Vec3.atCenterOf(spot);
            if (eye.distanceTo(center) > 10) continue;
            var root = spot.immutable();
            var block = level.getBlockState(root).getBlock();
            for (int i = 0; i < 8 && level.getBlockState(root.below()).getBlock() == block; i++) root = root.below();
            if (visited.contains(root) || Forest.distance(root, origin) > maxRange
                || !level.hasChunksAt(root.offset(-2, 0, -2), root.offset(2, 0, 2))) continue;
            var hit = level.clip(new ClipContext(eye, center, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, v));
            if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(spot)) continue;
            var found = Forest.tree(root, level::getBlockState);
            visited.add(root);
            if (found != null) return found;
        }
        return null;
    }

    private BlockPos scanBlockNear(ServerPlayer p, Villager v, BlockPos anchor) {
        var level = ChunkAnchor.levelOf(v, p);
        var world = Miner.serverWorld(level);
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        BlockPos underFeet = v.blockPosition().below();
        for (var pos : BlockPos.withinManhattan(anchor, 8, 7, 8)) {
            if (visited.contains(pos) || pos.equals(underFeet) || !level.hasChunkAt(pos)) continue;
            var state = level.getBlockState(pos);
            if (!blockQuery.matchesState(state) || !Wood.mineable(level, pos, state)) continue;
            if (!Wood.permitted(p, level, pos) || Miner.hasAdjacentFluidOrHazard(world, pos)) continue;
            double score = pos.distSqr(v.blockPosition()) + (isExposedBlock(level, pos) ? 0 : 6);
            if (score < bestScore) {
                bestScore = score;
                best = pos.immutable();
            }
        }
        return best;
    }

    private static boolean isExposedBlock(ServerLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            var s = level.getBlockState(pos.relative(d));
            if (s.isAir() || s.canBeReplaced() || !s.getFluidState().isEmpty()) return true;
        }
        return false;
    }

    // Walking in a circle is motion, but it does not bring us closer to a target.
    static final class Approach {
        private BlockPos goal;
        private double best;
        private int improved;

        boolean stalled(BlockPos target, BlockPos feet, int now, int patience) {
            double distance=Math.sqrt(feet.distSqr(target));
            if (!target.equals(goal) || distance<=best-0.5) {
                goal=target.immutable();
                best=distance;
                improved=now;
            }
            return now-improved>=patience;
        }
        void reset() { goal=null; }
    }
    private final Approach searchProgress=new Approach(), treeProgress=new Approach(), oreProgress=new Approach();
    private final Approach homeProgress=new Approach();
    private int nextTreePath, nextTreeReport;
    private final Set<BlockPos> triedFeet=new HashSet<>();
    private BlockPos approachFeet;

    // Walk to a reachable place beside the trunk before starting the short block-breaking timer.
    private boolean approachTree(ServerLevel level,Villager v,BlockPos trunk,int now) {
        var nav=v.getNavigation();
        if (treeProgress.stalled(trunk,v.blockPosition(),now,100)) {
            if (approachFeet==null || triedFeet.size()>=2) return false;
            triedFeet.add(approachFeet);
            treeProgress.reset();
            nav.stop();
        }
        if (!nav.isDone() && now<nextTreePath) return true;
        var feet=new HashSet<BlockPos>();
        for (var candidate:BlockPos.withinManhattan(trunk,2,1,2)) {
            if (candidate.getX()==trunk.getX() && candidate.getZ()==trunk.getZ()) continue;
            if (triedFeet.contains(candidate) || !level.hasChunkAt(candidate)
                    || !level.getWorldBorder().isWithinBounds(candidate)
                    || !level.getFluidState(candidate).isEmpty() || !level.getFluidState(candidate.below()).isEmpty()
                    || !level.getBlockState(candidate.below()).isFaceSturdy(level,candidate.below(),Direction.UP)
                    || !level.getBlockState(candidate).getCollisionShape(level,candidate).isEmpty()
                    || !level.getBlockState(candidate.above()).getCollisionShape(level,candidate.above()).isEmpty()) continue;
            var eye=Vec3.atBottomCenterOf(candidate).add(0,v.getEyeHeight(),0);
            var center=Vec3.atCenterOf(trunk);
            if (eye.distanceTo(center)>3.5) continue;
            var hit=level.clip(new ClipContext(eye,center,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,v));
            if (hit.getType()==HitResult.Type.BLOCK && hit.getBlockPos().equals(trunk)) feet.add(candidate.immutable());
        }
        if (feet.isEmpty()) return false;
        var path=nav.createPath(feet,0);
        if (path==null || !path.canReach() || !nav.moveTo(path,0.85)) return false;
        approachFeet=path.getTarget();
        nextTreePath=now+60;
        return true;
    }

    private void walk(ServerPlayer p, Villager v, int now) {
        var here = v.blockPosition();
        if (waypoint != null && Forest.distance(here, waypoint) < 3) waypoint = null;
        if (waypoint!=null && activeStep==null && searchProgress.stalled(waypoint,here,now,140)) {
            visited.add(waypoint);
            waypoint=null;
            v.getNavigation().stop();
        }
        if (activeStep == null && waypoint != null && now < nextMove && !v.getNavigation().isDone()) return;
        nextMove = now + 40;
        if (waypoint == null) {
            clearExcavation(v);
            blockedSteps.clear();
            recentTunnelFeet.clear();
            while (!route.isEmpty()) {
                var next = route.removeFirst();
                if (!visited.contains(next) && Forest.distance(here, next) > 3 && v.level().hasChunkAt(next)
                    && v.level().getWorldBorder().isWithinBounds(next)) { waypoint = next; break; }
            }
        }
        if (waypoint == null) return;
        boolean moved = v.level().canSeeSky(here.above()) && approach(v, waypoint);
        if (!moved && !navigateOrExcavate(p, v, waypoint, now, false)) {
            visited.add(waypoint);
            waypoint = null;
        }
    }

    // Short legs keep long trips within the villager's path planner range.
    private boolean approach(Villager v, BlockPos goal) {
        var here = v.blockPosition();
        if (!(v.level() instanceof ServerLevel level)) return false;
        if (Forest.distance(here, goal) <= 14) {
            var direct = v.getNavigation().createPath(goal, 1);
            if (canUseDirectMiningPath(level, v, here, direct, goal) && v.getNavigation().moveTo(direct, 0.72)) return true;
        }
        double factor = Math.min(1, 11 / Math.max(1, Forest.distance(here, goal)));
        int x = (int) Math.round((goal.getX() - here.getX()) * factor);
        int z = (int) Math.round((goal.getZ() - here.getZ()) * factor);
        for (int offset : new int[]{0, 2, -2, 4, -4}) {
            var probe = here.offset(x + offset * Integer.signum(z), 0, z - offset * Integer.signum(x));
            if (!level.hasChunkAt(probe) || !level.getWorldBorder().isWithinBounds(probe)) continue;
            var feet = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, probe);
            if (Math.abs(feet.getY() - here.getY()) > 7 || !level.getFluidState(feet.below()).isEmpty()
                || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                || !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
                || Wood.RECIPES.containsKey(level.getBlockState(feet.below()).getBlock())) continue;
            var path = v.getNavigation().createPath(feet, 1);
            if (path != null && path.canReach() && v.getNavigation().moveTo(path, 0.72)) return true;
        }
        return false;
    }

    private boolean hasNearbyWorldBlock(ServerLevel level, BlockPos center, Block target) {
        for (var pos : BlockPos.withinManhattan(center, 4, 2, 4)) {
            if (level.getBlockState(pos).getBlock() == target) return true;
        }
        return false;
    }

    private boolean tryPlaceStation(ServerPlayer p, Villager v, Block block, Item item) {
        if (placedStationPos != null || bag.countItem(item) <= 0) return false;
        var level = ChunkAnchor.levelOf(v, p);
        var here = v.blockPosition();
        var candidates = new ArrayList<BlockPos>();
        for (var dir : Direction.Plane.HORIZONTAL) {
            candidates.add(here.relative(dir));
        }
        for (var pos : BlockPos.withinManhattan(here, 2, 1, 2)) {
            if (!pos.equals(here) && !pos.equals(here.above()) && !candidates.contains(pos)) {
                candidates.add(pos.immutable());
            }
        }
        for (var pos : candidates) {
            if (!level.hasChunkAt(pos)) continue;
            BlockPos floor = pos.below();
            var cur = level.getBlockState(pos);
            boolean clearSpace = level.isEmptyBlock(pos) || (cur.canBeReplaced() && cur.getFluidState().isEmpty());
            if (!Wood.permitted(p, level, pos) || !clearSpace) continue;
            if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) continue;
            for (int i = 0; i < bag.getContainerSize(); i++) {
                if (bag.getItem(i).getItem() == item) {
                    bag.removeItem(i, 1);
                    level.setBlockAndUpdate(pos, block.defaultBlockState());
                    HandVisual.show(v,item);
                    v.swing(InteractionHand.MAIN_HAND);
                    v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                    if (survey != null) survey.invalidate(pos);
                    placedStationPos = pos.immutable();
                    placedStationItem = item;
                    return true;
                }
            }
        }
        return false;
    }

    private void pickupStation(ServerLevel level, Villager v) {
        if (placedStationPos == null || placedStationItem == null) return;
        Block placed = Block.byItem(placedStationItem);
        if (level.hasChunkAt(placedStationPos) && level.getBlockState(placedStationPos).getBlock() == placed) {
            level.destroyBlock(placedStationPos, false, v, 512);
            bag.addItem(new ItemStack(placedStationItem));
            if (survey != null) survey.invalidate(placedStationPos);
        }
        placedStationPos = null;
        placedStationItem = null;
    }

    static boolean gatherSatisfied(int gathered, int requested, boolean hasPlan, Item expectedDrop,
                                   int taskNeeded, int bagCount, int baselineCount) {
        if (gathered >= requested) return true;
        return hasPlan && expectedDrop != Items.AIR && bagCount - baselineCount >= taskNeeded;
    }

    static boolean shouldPlaceStationBeforeStep(SimpleContainer bag, Planner.CraftStep step,
                                                boolean hasTable, boolean hasFurnace) {
        if (bag == null || step == null) return false;
        var station = step.recipe().station();
        if (station == Planner.Station.CRAFTING_TABLE && !hasTable) {
            return bag.countItem(Items.CRAFTING_TABLE) > 0 && Planner.canCraftNow(bag, step, true, hasFurnace);
        }
        if (station == Planner.Station.FURNACE && !hasFurnace) {
            return bag.countItem(Items.FURNACE) > 0 && Planner.canCraftNow(bag, step, hasTable, true);
        }
        return false;
    }

    private void executeReadyCraftSteps(ServerPlayer p, Villager v) {
        var level = ChunkAnchor.levelOf(v, p);
        while (!pendingSteps.isEmpty()) {
            var step = pendingSteps.getFirst();
            var station = step.recipe().station();
            boolean hasTable = hasNearbyWorldBlock(level, v.blockPosition(), Blocks.CRAFTING_TABLE);
            boolean hasFurnace = hasNearbyWorldBlock(level, v.blockPosition(), Blocks.FURNACE);

            if (placedStationPos != null && ((station == Planner.Station.CRAFTING_TABLE && placedStationItem == Items.CRAFTING_TABLE && !hasTable)
                    || (station == Planner.Station.FURNACE && placedStationItem == Items.FURNACE && !hasFurnace))) {
                pickupStation(level, v);
            }

            if (station == Planner.Station.CRAFTING_TABLE && !hasTable) {
                if (!shouldPlaceStationBeforeStep(bag, step, false, hasFurnace)) break;
                if (placedStationPos != null && placedStationItem != Items.CRAFTING_TABLE) pickupStation(level, v);
                if (tryPlaceStation(p, v, Blocks.CRAFTING_TABLE, Items.CRAFTING_TABLE)) {
                    hasTable = true;
                    Kai.say(p, "Placed Crafting Table.");
                }
            } else if (station == Planner.Station.FURNACE && !hasFurnace) {
                if (!shouldPlaceStationBeforeStep(bag, step, hasTable, false)) break;
                if (placedStationPos != null && placedStationItem != Items.FURNACE) pickupStation(level, v);
                if (tryPlaceStation(p, v, Blocks.FURNACE, Items.FURNACE)) {
                    hasFurnace = true;
                    Kai.say(p, "Placed Furnace.");
                }
            }

            if (!Planner.canCraftNow(bag, step, hasTable, hasFurnace)) break;
            if (!Planner.executeStep(bag, step, hasTable, hasFurnace)) break;

            HandVisual.show(v,step.output());
            v.swing(InteractionHand.MAIN_HAND);
            String stepName = step.recipe().anyLog() ? "Planks" : step.output().getName(new ItemStack(step.output())).getString();
            Kai.say(p, "Crafted " + step.totalOutput() + " x " + stepName + ".");
            pendingSteps.removeFirst();
            progressed(level.getServer().getTickCount());
        }

        if (placedStationPos != null) {
            Planner.Station neededNext = pendingSteps.stream()
                .map(s -> s.recipe().station())
                .filter(s -> s != Planner.Station.INVENTORY)
                .findFirst().orElse(null);
            if ((placedStationItem == Items.CRAFTING_TABLE && neededNext != Planner.Station.CRAFTING_TABLE)
                    || (placedStationItem == Items.FURNACE && neededNext != Planner.Station.FURNACE)) {
                pickupStation(level, v);
            }
        }
    }

    // Reconcile planned output with actual holdings, including interrupted trips.
    static int reconcile(net.minecraft.world.SimpleContainer bag, Map<Item,Integer> manifest, Item target, int requested) {
        if (target != null) {
            manifest.clear();
            manifest.put(target, requested);
        }
        manifest.replaceAll((item, n) -> Math.min(n, bag.countItem(item)));
        manifest.values().removeIf(n -> n <= 0);
        return manifest.values().stream().mapToInt(Integer::intValue).sum();
    }

    private boolean back(ServerPlayer p, Villager v, int now) {
        if (fieldWork) {
            cancel(v);
            pickupStation(ChunkAnchor.levelOf(v,p),v);
            outcome=order.prepare(bag,cargo)?backReason:"Missing ingredients for "+targetLabel()+".";
            return true;
        }
        if (p.level() != v.level()) {
            cancel(v);
            order.prepare(bag, cargo);
            Item target = plan == null ? null : plan.target();
            int wanted = target == null ? 0 : plan.targetCount();
            reconcile(bag, cargo, target, wanted);
            outcome = "Finished " + targetLabel() + " and kept it in my bag while you're away.";
            Kai.say(p, outcome);
            return true;
        }
        if (v.distanceTo(p) <= 3.5 && v.hasLineOfSight(p)) {
            cancel(v);
            if (order.product().equals("explore")) {
                outcome = "Explored for trees nearby.";
                Kai.say(p, "I'm back. Ask 'Kai, where are the trees?'");
                return true;
            }
            if (logDelivery()) delivery.refreshLogs(bag,cargo);
            if (!order.prepare(bag, cargo)) {
                outcome = "Couldn't finish " + targetLabel() + "; kept supplies in bag.";
                Kai.say(p, "I couldn't finish the " + order.product() + ". Right-click me to access my backpack.");
                return true;
            }
            Item target = plan == null ? null : plan.target();
            int wanted = target == null ? 0 : plan.targetCount();
            int total = reconcile(bag, cargo, target, wanted);
            if (total == 0) {
                outcome = "I returned without " + targetLabel() + ". Any remaining supplies are in my bag.";
                Kai.say(p, outcome);
                return true;
            }
            if (!deliverToPlayer) {
                cargo.clear();
                outcome = "Prepared " + total + " x " + targetLabel() + " and kept it in my backpack.";
                Kai.say(p, outcome);
                return true;
            }
            var inv = p.getInventory();
            int sent = Forest.deliver(bag, cargo, stack -> {
                while (!stack.isEmpty()) {
                    int slot = inv.getSlotWithRemainingSpace(stack);
                    if (slot < 0) {
                        slot = inv.getFreeSlot();
                        if (slot < 0) break;
                        inv.setItem(slot, stack.split(stack.getCount()));
                    } else {
                        var existing = inv.getItem(slot);
                        int n = Math.min(stack.getCount(), existing.getMaxStackSize() - existing.getCount());
                        if (n <= 0) break;
                        existing.grow(n);
                        stack.shrink(n);
                        inv.setChanged();
                    }
                }
            });
            handedOver=sent;
            String label = targetLabel();
            cargo.values().removeIf(n -> n <= 0);
            outcome = "Delivered " + sent + " of " + Math.max(delivery.total(),Math.max(wanted,total)) + " " + label + "."
                + (total < wanted ? " I could only make " + total + "." : "")
                + (sent < total ? " Right-click me to take remaining items from my backpack." : "");
            Kai.say(p, outcome);
            return true;
        }
        if (now >= giveUp) {
            cancel(v);
            outcome = "Got stuck returning with supplies for " + targetLabel() + ".";
            Kai.say(p, "I'm stuck at " + v.blockPosition().toShortString() + ". I kept the supplies. Say 'Kai, guide me to you'.");
            return true;
        }
        boolean popped = false;
        while (!trail.isEmpty() && v.blockPosition().distSqr(trail.peek()) < 9) {
            trail.pop();
            popped = true;
        }
        if (popped) blockedSteps.clear();
        if (activeStep != null) {
            if (!stepExcavate3D(p, v, !trail.isEmpty() ? trail.peek() : p.blockPosition(), now)) {
                blockedSteps.add(v.blockPosition());
            }
            return false;
        }
        if (now >= nextMove || v.getNavigation().isDone()) {
            nextMove = now + 20;
            if (now>=retraceUntil) {
                if (homeProgress.stalled(p.blockPosition(),v.blockPosition(),now,160)) {
                    v.getNavigation().stop();
                    homeProgress.reset();
                    retraceUntil=now+160;
                } else {
                    var direct = v.getNavigation().createPath(p, 1);
                    if (direct != null && direct.canReach() && v.getNavigation().moveTo(direct, 0.78)) return false;
                }
            }
            BlockPos dest = !trail.isEmpty() ? trail.peek() : p.blockPosition();
            if (!trail.isEmpty() && searchProgress.stalled(dest,v.blockPosition(),now,140)) {
                trail.pop();
                searchProgress.reset();
                v.getNavigation().stop();
                return false;
            }
            if (!navigateOrExcavate(p, v, dest, now, true)) {
                if (!trail.isEmpty()) trail.pop();
                blockedSteps.clear();
            }
        }
        return false;
    }

    static boolean isDirectMiningPathUseful(BlockPos here, BlockPos endPos, BlockPos goal,
                                            boolean hasClearLineOfSight, double eyeDistFromEnd) {
        if (endPos == null || goal == null) return false;
        if (endPos.below().equals(goal)) return false;
        if (hasClearLineOfSight && eyeDistFromEnd <= 3.5) return true;
        return !endPos.equals(here) && endPos.distSqr(here) >= 2
            && Forest.distance(endPos, goal) + 0.5 < Forest.distance(here, goal);
    }

    private static boolean canUseDirectMiningPath(ServerLevel level, Villager v, BlockPos here,
                                                  net.minecraft.world.level.pathfinder.Path direct, BlockPos goal) {
        if (direct == null || !direct.canReach()) return false;
        BlockPos endPos = direct.getEndNode() != null ? direct.getEndNode().asBlockPos() : direct.getTarget();
        if (endPos == null || endPos.below().equals(goal)) return false;
        Vec3 eyeAtEnd = Vec3.atBottomCenterOf(endPos).add(0.0, v.getEyeHeight(), 0.0);
        Vec3 goalCenter = Vec3.atCenterOf(goal);
        double eyeDist = eyeAtEnd.distanceTo(goalCenter);
        var hit = level.clip(new ClipContext(eyeAtEnd, goalCenter, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, v));
        boolean clearLos = hit.getType() == HitResult.Type.MISS
            || (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(goal));
        return isDirectMiningPathUseful(here, endPos, goal, clearLos, eyeDist);
    }

    private boolean shouldRetireWaypoint(ServerLevel level, Villager v, BlockPos here, BlockPos wp) {
        if (here.distSqr(wp) <= 2) return true;
        if (blockQuery == null) return here.distSqr(wp) <= 9;
        return Math.abs(wp.getY() - here.getY()) <= 1 && here.distSqr(wp) <= 9 && !blockedByOwnFloor(level, v, wp);
    }

    private void walkToBlock(ServerPlayer p, Villager v, int now) {
        var level = ChunkAnchor.levelOf(v, p);
        var here = v.blockPosition();
        if (waypoint != null && shouldRetireWaypoint(level, v, here, waypoint)) waypoint = null;
        if (waypoint!=null && activeStep==null && searchProgress.stalled(waypoint,here,now,140)) {
            visited.add(waypoint);
            waypoint=null;
            v.getNavigation().stop();
        }
        if (activeStep == null && waypoint != null && now < nextMove && !v.getNavigation().isDone()) return;
        nextMove = now + 30;
        if (waypoint == null) {
            clearExcavation(v);
            blockedSteps.clear();
            recentTunnelFeet.clear();
            while (!route.isEmpty()) {
                var next = route.removeFirst();
                if (!visited.contains(next) && here.distSqr(next) > 2 && level.hasChunkAt(next)
                    && level.getWorldBorder().isWithinBounds(next)) { waypoint = next; break; }
            }
        }
        if (waypoint == null) return;
        if (!navigateOrExcavate(p, v, waypoint, now, false)) {
            visited.add(waypoint);
            waypoint = null;
        }
    }

    private boolean navigateOrExcavate(ServerPlayer p, Villager v, BlockPos goal, int now, boolean returningHome) {
        var here = v.blockPosition();
        var level = ChunkAnchor.levelOf(v, p);
        if (activeStep != null) {
            return stepExcavate3D(p, v, goal, now);
        }
        double horiz = Forest.distance(here, goal);
        int dy = Math.abs(goal.getY() - here.getY());
        boolean onSurface = level.canSeeSky(here.above());
        if (returningHome) {
            doors.preparePath(p, v, goal, now);
            var direct = v.getNavigation().createPath(goal, 1);
            if (direct != null && direct.canReach() && v.getNavigation().moveTo(direct, 0.78)) return true;
            if (onSurface && horiz > 14 && approach(v, goal)) return true;
        } else if (onSurface && horiz > Math.max(12.0, dy + 8.0)) {
            doors.preparePath(p, v, goal, now);
            if (approach(v, goal)) return true;
        } else if (v.getEyePosition().distanceTo(Vec3.atCenterOf(goal)) <= 12.0) {
            doors.preparePath(p, v, goal, now);
            var direct = v.getNavigation().createPath(goal, 1);
            if (canUseDirectMiningPath(level, v, here, direct, goal) && v.getNavigation().moveTo(direct, 0.72)) return true;
        }
        return stepExcavate3D(p, v, goal, now);
    }

    Map<Item, Integer> reservedForPlanAndCargo() {
        var reserved = new HashMap<Item, Integer>(cargo);
        if (plan!=null && plan.target()!=null)
            reserved.merge(plan.target(),plan.targetCount(),Math::max);
        if (pendingSteps != null) {
            for (var step : pendingSteps) {
                for (var g : step.recipe().inputs()) {
                    for (Item opt : g.options()) {
                        if (Miner.scaffoldDropFor(Block.byItem(opt)) != null || opt == Items.COBBLESTONE || opt == Items.DIRT
                                || opt.components().has(net.minecraft.core.component.DataComponents.FOOD)) {
                            reserved.merge(opt, g.count() * step.times(), Integer::sum);
                        }
                    }
                }
            }
        }
        return reserved;
    }

    private boolean stepExcavate3D(ServerPlayer p, Villager v, BlockPos goal, int now) {
        ServerLevel level = ChunkAnchor.levelOf(v, p);
        BlockPos here = v.blockPosition();
        Miner.World world = Miner.serverWorld(level);

        if (activeStep == null) {
            if (blockedSteps.size() >= 12) return false;
            var reserved = reservedForPlanAndCargo();
            boolean hasScaffold = Miner.availableScaffold(bag, reserved) > 0;
            Miner.StepPlan next = Miner.planStep(world, here, goal, blockedSteps, recentTunnelFeet,
                hasScaffold, Tooling.maxPickaxeTier(bag));
            if (next.kind() == Miner.StepKind.BLOCKED) {
                if (!returning && blockQuery != null) {
                    Item missing = Tooling.requiredToolForBlocks(bag, blockQuery.blocks);
                    if (missing == null && Tooling.maxPickaxeTier(bag) == 0
                            && Miner.planStep(world, here, goal, blockedSteps, recentTunnelFeet, hasScaffold, 1).kind() != Miner.StepKind.BLOCKED) {
                        missing = Items.WOODEN_PICKAXE;
                    }
                    if (missing != null && tryReplanMissingTool(p, v, missing, now)) return true;
                }
                return false;
            }
            activeStep = next;
            stepStartTick = now;
            moveStepWait = 0;
        }

        if (now - stepStartTick > 400) {
            blockedSteps.add(activeStep.stepFeet());
            clearExcavation(v);
            return true;
        }

        // Phase 1: clear any obstructing tunnel/staircase blocks top-down safely.
        for (BlockPos bpos : activeStep.breakBlocks()) {
            if (Miner.isPassable(world, bpos)) continue;
            var bstate = level.getBlockState(bpos);
            if ((p.level()==level && bpos.equals(p.blockPosition().below())) || !Wood.permitted(p, level, bpos) || !Wood.mineable(level, bpos, bstate) || !Miner.isSafeToBreak(world, bpos, here)) {
                blockedSteps.add(activeStep.stepFeet());
                clearExcavation(v);
                return true;
            }
            int slot = Tooling.bestSlot(bag, bstate);
            ItemStack tool = slot >= 0 ? bag.getItem(slot) : ItemStack.EMPTY;
            if (!Tooling.canHarvest(tool.getItem(), bstate)) {
                int reqTier = Tooling.inspect(bstate).minTier();
                Item needed = Tooling.minimumPickaxeForTier(reqTier);
                if (!returning && needed != null && Tooling.maxPickaxeTier(bag) < reqTier
                        && tryReplanMissingTool(p, v, needed, now)) {
                    return true;
                }
                blockedSteps.add(activeStep.stepFeet());
                clearExcavation(v);
                return true;
            }
            if (!bpos.equals(excavatingPos)) {
                if (excavatingPos != null) level.destroyBlockProgress(v.getId(), excavatingPos, -1);
                excavatingPos = bpos.immutable();
                excavateProgress = 0;
            }
            v.getNavigation().stop();
            var center = Vec3.atCenterOf(excavatingPos);
            v.getLookControl().setLookAt(center.x, center.y, center.z);
            v.setItemSlot(EquipmentSlot.MAINHAND, tool.isEmpty() ? ItemStack.EMPTY : tool.copy());
            v.swing(InteractionHand.MAIN_HAND);
            int steps = excavationDuration = Tooling.breakSteps(tool, bstate, bstate.getDestroySpeed(level, excavatingPos));
            level.destroyBlockProgress(v.getId(), excavatingPos, Math.min(9, excavateProgress * 9 / Math.max(1, steps - 1)));
            if (++excavateProgress < steps) return true;

            BlockPos broken = excavatingPos;
            level.destroyBlockProgress(v.getId(), broken, -1);
            v.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            excavatingPos = null;
            excavateProgress = 0;
            if (level.destroyBlock(broken, false, v, 512)) {
                Tooling.mined(bag,slot,v,bstate,broken);
                if (survey != null) survey.invalidate(broken);
                Miner.maybeCollectScaffold(bag, bstate.getBlock());
                searchProgress.reset();
                oreProgress.reset();
                homeProgress.reset();
            }
            return true;
        }

        // Phase 2: place scaffold floor/bridge/pillar if needed.
        if (activeStep.placeFloorPos() != null) {
            BlockPos fp = activeStep.placeFloorPos();
            if (activeStep.kind() == Miner.StepKind.PILLAR_UP) {
                if (!Miner.isPassable(world, here.above()) || !Miner.isPassable(world, here.above(2))
                        || !tryPlaceScaffoldAt(p, v, level, fp)) {
                    blockedSteps.add(activeStep.stepFeet());
                    clearExcavation(v);
                    return true;
                }
                v.snapTo(here.getX() + 0.5, here.getY() + 1.0, here.getZ() + 0.5);
                v.setDeltaMovement(Vec3.ZERO);
                v.getNavigation().stop();
                recordRecentTunnelStep(here);
                clearExcavation(v);
                return true;
            }
            if (!Miner.hasSolidFloor(world, fp)
                    && (!world.isReplaceable(fp) || !tryPlaceScaffoldAt(p, v, level, fp))) {
                blockedSteps.add(activeStep.stepFeet());
                clearExcavation(v);
                return true;
            }
        }

        // Phase 3: walk/jump smoothly into the cleared stepFeet (opening doors/gates cleanly).
        BlockPos dest = activeStep.stepFeet();
        doors.openAt(p, v, dest, now);
        doors.openAt(p, v, dest.above(), now);
        if (v.blockPosition().equals(dest) || Vec3.atBottomCenterOf(dest).distanceToSqr(v.position()) < 0.35) {
            recordRecentTunnelStep(dest);
            clearExcavation(v);
            return true;
        }
        v.getLookControl().setLookAt(dest.getX() + 0.5, dest.getY() + 1.0, dest.getZ() + 0.5);
        v.getNavigation().moveTo(dest.getX() + 0.5, dest.getY(), dest.getZ() + 0.5, 0.75);
        v.getMoveControl().setWantedPosition(dest.getX() + 0.5, dest.getY(), dest.getZ() + 0.5, 0.78);
        if (dest.getY() > v.getBlockY()) v.getJumpControl().jump();
        if (++moveStepWait >= 4) {
            if (Miner.isPassable(world, dest) && Miner.isPassable(world, dest.above()) && Miner.hasSolidFloor(world, dest.below())) {
                v.snapTo(dest.getX() + 0.5, dest.getY(), dest.getZ() + 0.5);
                v.setDeltaMovement(Vec3.ZERO);
                recordRecentTunnelStep(dest);
            } else {
                blockedSteps.add(dest);
            }
            clearExcavation(v);
        }
        return true;
    }

    private boolean tryPlaceScaffoldAt(ServerPlayer p, Villager v, ServerLevel level, BlockPos pos) {
        if (!Wood.permitted(p, level, pos)) return false;
        Item scaf = Miner.pollScaffoldItem(bag, reservedForPlanAndCargo());
        if (scaf == null || !Miner.consumeScaffoldItem(bag, scaf)) return false;
        level.setBlockAndUpdate(pos, Block.byItem(scaf).defaultBlockState());
        HandVisual.show(v,scaf);
        v.swing(InteractionHand.MAIN_HAND);
        if (survey != null) survey.invalidate(pos);
        return true;
    }

    private void recordRecentTunnelStep(BlockPos pos) {
        recentTunnelFeet.addLast(pos.immutable());
        while (recentTunnelFeet.size() > 10) recentTunnelFeet.removeFirst();
    }

    private static boolean blockedByOwnFloor(ServerLevel level, Villager v, BlockPos targetPos) {
        var hit = level.clip(new ClipContext(v.getEyePosition(), Vec3.atCenterOf(targetPos),
            ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, v));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(v.blockPosition().below());
    }

    private boolean tickBlock(ServerPlayer p, Villager v, int now) {
        var level = ChunkAnchor.levelOf(v, p);
        if (targetBlock == null && activeStep == null && now >= nextScan) {
            nextScan = now + 10;
            if (waypoint != null && !visited.contains(waypoint) && v.blockPosition().distSqr(waypoint) <= 64
                && level.hasChunkAt(waypoint)) {
                var ws = level.getBlockState(waypoint);
                if (blockQuery.matchesState(ws) && Wood.mineable(level, waypoint, ws)
                        && Wood.permitted(p, level, waypoint) && !Miner.hasAdjacentFluidOrHazard(Miner.serverWorld(level), waypoint)) {
                    targetBlock = waypoint;
                }
            }
            if (targetBlock == null) {
                BlockPos anchor = lastMinedPos != null ? lastMinedPos : v.blockPosition();
                targetBlock = scanBlockNear(p, v, anchor);
                if (targetBlock == null && lastMinedPos != null) targetBlock = scanBlockNear(p, v, v.blockPosition());
            }
            if (targetBlock != null) {
                oreProgress.reset();
                if (!announced) {
                    announced = true;
                    Kai.say(p, "Found " + blockQuery.label + " at " + targetBlock.toShortString() + ".");
                }
            }
        }
        if (targetBlock == null) {
            if (branchMining) {
                tickBranchMine(p, v, now);
                return false;
            }
            walkToBlock(p, v, now);
            if (waypoint == null && route.isEmpty() && activeStep == null) {
                if (survey != null) {
                    seedBlockRoute(level, survey, Survey.serverReader(level), v.blockPosition(), blockQuery, now, route);
                }
                if (route.isEmpty()) {
                    if (tryStartBranchMining(p, v, now)) {
                        return false;
                    }
                    if (plan != null) {
                        axe.cancel(v);
                        clearExcavation(v);
                        activeGather = null;
                        return false;
                    }
                    headBack(p, v, now, "No more reachable " + blockQuery.label + ".");
                }
            }
            return false;
        }
        BlockPos hereNow = v.blockPosition();
        if (excavateProgress>0 || axe.isBreaking()) oreProgress.reset();
        else if (oreProgress.stalled(targetBlock,hereNow,now,160)) {
            axe.cancel(v);
            clearExcavation(v);
            visited.add(targetBlock);
            targetBlock = null;
            blockedSteps.clear();
            recentTunnelFeet.clear();
            nextScan = now;
            return false;
        }
        if (axe.job == null) {
            var state = level.getBlockState(targetBlock);
            if (!blockQuery.matchesState(state) || !Wood.mineable(level, targetBlock, state) || !Wood.permitted(p, level, targetBlock)) {
                visited.add(targetBlock);
                targetBlock = null;
                return false;
            }
        }
        if (v.getEyePosition().distanceTo(Vec3.atCenterOf(targetBlock)) > (axe.job != null ? 3.8 : 3.5)
                || blockedByOwnFloor(level, v, targetBlock)) {
            if (axe.job != null) axe.cancel(v);
            if (!navigateOrExcavate(p, v, targetBlock, now, false)) {
                visited.add(targetBlock);
                targetBlock = null;
            }
            return false;
        }
        if (axe.job == null) {
            clearExcavation(v);
            var state = level.getBlockState(targetBlock);
            axe.job = new Wood.Job(targetBlock, state.getBlock(), now, false, true);
        }
        String result = axe.tick(p, v, bag, now, true);
        if (result == null) return false;
        if (!axe.lastDrops.isEmpty()) {
            for (var d : axe.lastDrops) cargo.merge(d.getItem(), d.getCount(), Integer::sum);
            lastMinedPos = targetBlock;
            visited.add(targetBlock);
            targetBlock = null;
            gathered++;
            progressed(now);
            Item expDrop = activeGather != null ? activeGather.expectedDrop() : Items.AIR;
            int taskNeed = activeGather != null ? activeGather.needed() : requested;
            if (gatherSatisfied(gathered, requested, plan != null, expDrop, taskNeed,
                    expDrop != Items.AIR ? bag.countItem(expDrop) : 0, gatherBaselineCount)) {
                if (plan != null) {
                    activeGather = null;
                    return false;
                }
                headBack(p, v, now, "Got the requested " + blockQuery.label + ".");
                return false;
            }
            nextScan = now;
            return false;
        }
        if ("My inventory is full.".equals(result)) {
            if (plan != null) {
                executeReadyCraftSteps(p, v);
                return false;
            }
            headBack(p, v, now, "My bag is full.");
            return false;
        }
        if (result.startsWith("I need at least ")) {
            Item missing = Tooling.requiredToolForBlocks(bag, blockQuery != null ? blockQuery.blocks : List.of());
            if (missing == null && targetBlock != null) {
                missing = Tooling.minimumPickaxeForTier(Tooling.inspect(level.getBlockState(targetBlock)).minTier());
            }
            if (tryReplanMissingTool(p, v, missing, now)) return false;
            headBack(p, v, now, result);
            return false;
        }
        visited.add(targetBlock);
        targetBlock = null;
        nextScan = now;
        return false;
    }

    private boolean tryReplanMissingTool(ServerPlayer p, Villager v, Item neededTool, int now) {
        if (toolReplans >= 2 || neededTool == null) return false;
        ServerLevel level = ChunkAnchor.levelOf(v, p);
        Planner.Plan replan;
        if (plan != null && plan.target() != null) {
            replan = planner.solve(bag, plan.target(), plan.targetCount());
        } else {
            int remaining = Math.max(1, requested - gathered);
            if (blockQuery != null) {
                preservedTargetDrops.addAll(cargo.keySet());
                for (Block b : blockQuery.blocks) {
                    if (b.asItem() != Items.AIR) preservedTargetDrops.add(b.asItem());
                    for (var drop : Block.getDrops(b.defaultBlockState(), level, v.blockPosition(), null, v, new ItemStack(neededTool))) {
                        if (!drop.isEmpty()) preservedTargetDrops.add(drop.getItem());
                    }
                }
            }
            replan = blockQuery != null
                ? planner.solveForBlockGather(bag, blockQuery.label, blockQuery.blocks, remaining)
                : null;
            if (replan == null && blockQuery != null && !blockQuery.blocks.isEmpty()) {
                Planner.Plan toolOnly = planner.solve(bag, neededTool, 1);
                if (!toolOnly.possible()) return false;
                var combinedTasks = new ArrayList<>(toolOnly.gatherTasks());
                Item expectedDrop = activeGather != null ? activeGather.expectedDrop() : blockQuery.blocks.iterator().next().asItem();
                combinedTasks.add(new Planner.GatherTask(blockQuery.label, blockQuery.blocks, expectedDrop, remaining, false));
                replan = new Planner.Plan(true, "", null, remaining, List.copyOf(combinedTasks), toolOnly.steps(),
                    toolOnly.needsTable(), toolOnly.needsFurnace());
            }
        }
        if (replan == null || !replan.possible()) return false;

        Survey activeSurvey = survey != null ? survey : new Survey();
        var reader = Survey.serverReader(level);
        for (var task : replan.gatherTasks()) {
            if (verifyTaskAvailability(level, activeSurvey, reader, v.blockPosition(), task, now) < 0) {
                return false;
            }
        }

        toolReplans++;
        axe.cancel(v);
        clearExcavation(v);
        blockedSteps.clear();
        recentTunnelFeet.clear();
        targetBlock = null;
        waypoint = null;
        tree = null;
        this.plan = replan;
        this.pendingSteps.clear();
        this.pendingSteps.addAll(replan.steps());
        this.pendingGathers.clear();
        this.pendingGathers.addAll(replan.gatherTasks());
        this.deadline = Math.max(this.deadline, now + 4800);
        String toolName = neededTool.getName(new ItemStack(neededTool)).getString();
        Kai.say(p, "My pickaxe broke! Re-planning to craft a replacement " + toolName + ".");
        startNextGather(level, v, now);
        return true;
    }

    private void enterBranchMining(ServerLevel level, Villager v, BlockQuery query, int now) {
        var profile = Geology.profileFor(query.blocks, dimension);
        enterBranchMiningAtY(v, Geology.clampTargetY(profile, level.getMinY(), level.getMaxY()), now);
    }

    private void enterBranchMiningAtY(Villager v, int targetY, int now) {
        branchMining = true;
        branchTargetY = targetY;
        branchLegSteps = 0;
        branchLegLimit = 8;
        branchTurns = 0;
        branchTotalSteps = 0;
        branchStuckTurns = 0;
        int dx = v.getBlockX() - origin.getX();
        int dz = v.getBlockZ() - origin.getZ();
        if (Math.abs(dx) >= Math.abs(dz) && dx != 0) branchDir = dx > 0 ? Direction.EAST : Direction.WEST;
        else if (dz != 0) branchDir = dz > 0 ? Direction.SOUTH : Direction.NORTH;
        else branchDir = Direction.EAST;
        branchAnchor = null;
        deadline = Math.max(deadline, now + 9600);
    }

    private boolean tryStartBranchMining(ServerPlayer p, Villager v, int now) {
        if (branchMining || blockQuery == null) return false;
        if (Tooling.requiredToolForBlocks(bag, blockQuery.blocks) != null) return false;
        ServerLevel level = ChunkAnchor.levelOf(v, p);
        if (Geology.supportsBranchMining(blockQuery, dimension)) {
            enterBranchMining(level, v, blockQuery, now);
        } else if (!blockQuery.exposedOnly && "minecraft:overworld".equals(dimension)
                && (blockQuery.matches(Blocks.STONE) || blockQuery.matches(Blocks.COBBLESTONE))) {
            int stoneTargetY = Math.max(level.getMinY() + 10, Math.min(v.getBlockY() - 6, 56));
            enterBranchMiningAtY(v, stoneTargetY, now);
        } else {
            return false;
        }
        visited.clear();
        blockedSteps.clear();
        recentTunnelFeet.clear();
        Kai.say(p, "No more mapped " + blockQuery.label + " nearby. Digging to Y=" + branchTargetY + " to mine.");
        return true;
    }

    private void tickBranchMine(ServerPlayer p, Villager v, int now) {
        if (branchTotalSteps >= 160) {
            headBack(p, v, now, "Branch-mined at Y=" + branchTargetY + " without finding enough " + blockQuery.label + ".");
            return;
        }
        BlockPos here = v.blockPosition();
        if (activeStep == null && (branchAnchor == null || here.distSqr(branchAnchor) <= 2)) {
            if (here.getY() != branchTargetY) {
                branchAnchor = new BlockPos(
                    here.getX() + branchDir.getStepX() * 4,
                    branchTargetY,
                    here.getZ() + branchDir.getStepZ() * 4);
            } else {
                if (branchLegSteps >= branchLegLimit) {
                    branchDir = branchDir.getClockWise();
                    branchLegSteps = 0;
                    branchTurns++;
                    if (branchTurns % 2 == 0) branchLegLimit = Math.min(28, branchLegLimit + 4);
                }
                branchLegSteps += 3;
                branchAnchor = here.relative(branchDir, 3).atY(branchTargetY);
            }
        }

        BlockPos beforePos = here;
        if (stepExcavate3D(p, v, branchAnchor, now)) {
            if (!v.blockPosition().equals(beforePos)) {
                branchTotalSteps++;
                branchStuckTurns = 0;
            }
            return;
        }
        branchDir = branchDir.getClockWise();
        branchLegSteps = 0;
        branchAnchor = null;
        blockedSteps.clear();
        branchStuckTurns++;
        if (branchStuckTurns >= 4) {
            headBack(p, v, now, "Blocked while branch-mining at Y=" + branchTargetY + ".");
        }
    }

    void fastTick(ServerPlayer p, Villager v, int now) {
        if (returning || !v.level().dimension().identifier().toString().equals(dimension)) return;
        if (combat.tickDefense(p.level().getServer(), p, v, bag, true, doors, true, reservedForPlanAndCargo())) {
            if (axe.job != null) axe.cancel(v);
            if (activeStep != null) stepStartTick = now;
            return;
        }
        if (axe.job != null) axe.advance(v);
        else if (excavatingPos != null)
            excavateProgress = Body.advance(v, excavatingPos, excavateProgress, excavationDuration);
    }

    // True means control should return to the ordinary follow routine.
    boolean tick(ServerPlayer p, Villager v, int now) {
        ServerLevel kaiLevel = ChunkAnchor.levelOf(v, p);
        if (!kaiLevel.dimension().identifier().toString().equals(dimension)) { cancel(v); return true; }
        boolean sameDim = p.level() == kaiLevel;
        if (quenchPos != null && ((!v.isOnFire() && !v.isInLava()) || now >= quenchDeadline)) {
            Wingman.reclaimWaterBlock(kaiLevel, v, bag, quenchPos, false);
            quenchPos = null;
            quenchDeadline = 0;
        }
        if ((v.isOnFire() || v.isInLava()) && quenchPos == null) {
            BlockPos placed = Wingman.trySelfQuench(p, v, bag, dimension);
            if (placed != null) {
                quenchPos = placed;
                quenchDeadline = now + 22;
            }
        }
        if (v.isInWater() || v.isUnderWater()) {
            if (v.getAirSupply() < 220) v.getJumpControl().jump();
        }
        if (!returning && logDelivery()) {
            int held=delivery.refreshLogs(bag,cargo);
            int current=held-delivery.stocked();
            if(current>gathered) progressed(now);
            gathered=current;
            if(held>=delivery.total()) {
                if(tree!=null && index>0) replanter.recordStump(dimension,tree.root(),tree.log(),now);
                headBack(p,v,now,"I have the full order.");
            }
        }
        if (!returning && delivery.total()>0 && plan!=null && plan.target()!=null
                && bag.countItem(plan.target())>=delivery.total()) {
            pickupStation(kaiLevel,v);
            headBack(p,v,now,"I've got all "+delivery.total()+" "+craftTargetName()+".");
        }
        if (!returning && (now >= deadline || Forest.distance(v.blockPosition(), origin) > maxRange + 24
                || v.getHealth() <= 5.0f
                || Wingman.shouldAbortExpeditionForLiquid(v.isInLava(), v.isOnFire(), v.isUnderWater(),
                    v.getAirSupply(), bag.countItem(Items.WATER_BUCKET) > 0 || quenchPos != null,
                    "minecraft:the_nether".equals(dimension)))) {
            if (tree != null && index > 0) replanter.recordStump(dimension, tree.root(), tree.log(), now);
            headBack(p, v, now, v.isInLava() ? "Hit lava!" : "Ending the search.");
        }
        doors.tick(p, v, returning ? (sameDim ? p.blockPosition() : origin) : (targetBlock != null ? targetBlock : waypoint), now);
        if (returning) return back(p, v, now);
        if ((deadline - now) % 100 == 0) {
            String distText = sameDim ? Math.round(v.distanceTo(p)) + " blocks away" : "working away";
            p.sendOverlayMessage(net.minecraft.network.chat.Component.literal("Kai | " + status() + " | " + distText));
        }
        if (trail.isEmpty() || v.blockPosition().distSqr(trail.peek()) >= 9) trail.push(v.blockPosition().immutable());

        var reserved = reservedForPlanAndCargo();
        boolean keepTorches = plan != null && plan.target() == Items.TORCH;
        torches.tick(p, v, bag, now, reserved, keepTorches, survey);
        replanter.tick(p, v, bag, doors, survey, now, false, true);
        if (combat.tickDefense(kaiLevel.getServer(), p, v, bag, true, doors, true, reserved)) {
            if (axe.job != null) axe.cancel(v);
            if (activeStep != null) stepStartTick = now;
            return false;
        }

        if (plan != null) {
            executeReadyCraftSteps(p, v);
            if (plan.target() != null && pendingSteps.isEmpty()
                    && (bag.countItem(plan.target())>=plan.targetCount()
                        || (activeGather==null && pendingGathers.isEmpty()))) {
                pickupStation(kaiLevel, v);
                cargo.clear();
                int count = Math.min(plan.targetCount(), bag.countItem(plan.target()));
                if (count > 0) cargo.put(plan.target(), count);
                headBack(p, v, now, "I have " + count + " of " + plan.targetCount() + " requested " + craftTargetName() + ".");
                return false;
            }
            if (plan.target() == null && pendingSteps.isEmpty() && activeGather == null && pendingGathers.isEmpty()) {
                pickupStation(kaiLevel, v);
                headBack(p, v, now, "Got the requested " + craftTargetName() + ".");
                return false;
            }
            if (activeGather == null) {
                if (!pendingGathers.isEmpty()) {
                    startNextGather(kaiLevel, v, now);
                } else {
                    pickupStation(kaiLevel, v);
                    headBack(p, v, now, "Couldn't finish all steps for " + craftTargetName() + ".");
                    return false;
                }
            }
            if (activeGather != null && !activeGather.anyLog()) {
                return tickBlock(p, v, now);
            }
        } else if (blockQuery != null) {
            return tickBlock(p, v, now);
        }

        if (tree == null && now >= nextScan) {
            nextScan = now + 20;
            tree = scan(v);
            if (tree != null) {
                cancel(v);
                index = 0;
                waypoint=null;
                searchProgress.reset();
                treeProgress.reset();
                approachFeet=null;
                triedFeet.clear();
                nextTreePath=now;
                if (!memory.remember(dimension, tree.root())) Kai.say(p, "I couldn't save this tree location to disk.");
                if (requested==0) Kai.say(p, "Found a tree at " + tree.root().toShortString() + ".");
                else if (nextTreeReport==0) {
                    Kai.say(p,"Found a tree. Moving into chopping range.");
                    nextTreeReport=now+400;
                }
                if (requested == 0) { headBack(p, v, now, "Scouting complete."); return false; }
            } else if (!announced) {
                announced = true;
                Kai.say(p, "No suitable tree in sight. I'll check remembered spots and explore further.");
            }
        }
        if (tree == null) {
            walk(p, v, now);
            if (waypoint == null && route.isEmpty()) {
                if (plan != null) {
                    activeGather = null;
                    return false;
                }
                headBack(p, v, now, "No more reachable search points.");
            }
            return false;
        }
        var pos = tree.root().above(index);
        if (index==0 && axe.job==null && v.getEyePosition().distanceTo(Vec3.atCenterOf(pos))>3.5) {
            if (approachTree(kaiLevel,v,pos,now)) return false;
            v.getNavigation().stop();
            tree=null;
            nextScan=now;
            if (now>=nextTreeReport) {
                Kai.say(p,"I couldn't reach that trunk. Trying another tree ("+gathered+"/"+requested+" logs).");
                nextTreeReport=now+400;
            }
            return false;
        }
        if (axe.job == null) {
            if (!Wood.permitted(p, kaiLevel, pos)) {
                headBack(p, v, now, "Building, mob griefing and block drops must be enabled.");
                return false;
            }
            if (!bag.canAddItem(new ItemStack(tree.log()))) {
                headBack(p, v, now, "My bag is full.");
                return false;
            }
            axe.job = new Wood.Job(pos, tree.log(), now, false);
        }
        int before = bag.countItem(tree.log().asItem());
        String result = axe.tick(p, v, bag, now, true);
        if (result == null) return false;
        if (bag.countItem(tree.log().asItem()) > before) {
            cargo.merge(tree.log().asItem(), 1, Integer::sum);
            gathered++;
            progressed(now);
            index++;
            if (gathered<requested && (gathered==1 || now>=nextTreeReport)) {
                Kai.say(p,"Have "+logHeld()+"/"+logTotal()+" logs.");
                nextTreeReport=now+400;
            }
            if (gathered >= requested) {
                replanter.finishTree(p, v, bag, tree.root(), tree.log(), survey, now);
                if (plan != null) {
                    activeGather = null;
                    tree = null;
                    return false;
                }
                headBack(p, v, now, "Got the requested wood.");
                return false;
            }
            if (index < Math.min(4, tree.height())) return false;
        }
        if (tree != null && index > 0) {
            replanter.finishTree(p, v, bag, tree.root(), tree.log(), survey, now);
        }
        tree = null;
        nextScan = now;
        return false;
    }
}

