package companion;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.*;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.storage.LevelResource;
import java.nio.file.*;
import java.util.*;
import java.io.IOException;

public final class Kai {
    public static final String TAG="companion_nim_kai";

    public static boolean blocksZombification(java.util.Set<String> tags) {
        return tags.contains(TAG);
    }
    private static final Map<MinecraftServer,Kai> sessions=Collections.synchronizedMap(new WeakHashMap<>());
    private UUID id;
    private String model=Nim.MODEL;
    private Autonomy autonomy;
    private boolean hold;
    private boolean selfPlay=true;
    private int nextFreePlay=100;
    private boolean deliveryChecked;
    private boolean independent() { return autonomy!=null && autonomy.mind.active; }

    private void pausePlan(ServerPlayer p,Villager v,String reason) {
        if (!independent()) return;
        try { autonomy.interrupt(v,reason); }
        catch(IOException e) { say(p,"Plan paused. I could not save the interruption."); }
    }

    private void controlMind(ServerPlayer p,String action,String focus) {
        var server=p.level().getServer();
        try {
            if (autonomy==null) autonomy=new Autonomy(server.getWorldPath(LevelResource.ROOT));
            if(action.equals("mind")) {say(p,autonomy.status());return;}
            if(action.equals("resume") && autonomy.playerMind.direction.isBlank()) {
                say(p,"I have no saved player goal. Tell me what to work on.");
                return;
            }
            if(independent()) pausePlan(p,find(p),"New player direction.");
            if (action.equals("forgetgoal")) {
                autonomy.playerMind.clear();
                say(p,"Cleared my saved goal and planning history.");
                return;
            }
            var v=find(p);
            if (v==null || !v.isAlive() || v.level()!=p.level()) { say(p,"I need to be loaded in this dimension."); return; }
            // Explicit mode changes take priority. The idle starter only enters here with no pending task.
            if(builder.active()) builder.cancel(v);
            if(trip!=null) abortTrip(v);
            if(wood.job!=null) wood.cancel(v);
            errand=null;
            busy=false;
            boolean offline=!Nim.ready();
            revision++;
            following=false;
            cancelHelper();
            depositor.cancel();
            selfPlay=true;
            String direction=action.equals("resume")?"":focus.isBlank()?DecisionLoop.FREE:focus;
            var root=server.getWorldPath(LevelResource.ROOT);
            var bp=backpack(server);
            var vLevel=ChunkAnchor.levelOf(v,p);
            if (planner==null) planner=Planner.fromLevel(vLevel);
            if (forests==null) forests=new Forest.Memory(root);
            boolean hasHomeChest=Autonomy.hasStoreChest(vLevel,v.blockPosition(),atlas.loadSpot(root,"home"));
            boolean nearbyTable=Autonomy.hasWorldTable(vLevel,v.blockPosition());
            autonomy.startGoalDriven(direction,server.getTickCount(),v,offline,bp,planner,kaiSurvey,atlas,hasHomeChest,nearbyTable);
            hold=false;
            if(direction.equals(DecisionLoop.FREE))
                say(p,offline?"Playing independently offline. Say 'Kai, follow me' or 'Kai, stop'.":
                    "Playing independently. I'll plan with NVIDIA at most once per minute. Say 'Kai, follow me' or 'Kai, stop'.");
            else say(p,"Working on "+autonomy.mind.direction+". Say 'Kai, stop' to pause.");
        } catch(IOException error) { say(p,"I could not access kai-goal.json. Planning paused."); }
    }
    private Atlas.Spot lastSeen;
    private final Atlas atlas=new Atlas();
    private BaseTask errand;

    public static void dug(ServerPlayer p) {
        var server=p.level().getServer();
        var kai=sessions.get(server);
        if (kai!=null && server.isSingleplayerOwner(p.nameAndId()) && kai.conversation!=null && kai.conversation.isEnabled())
            kai.atlas.dug(p,server.getTickCount());
    }

    private final Wood wood=new Wood();
    private final Survey survey=new Survey();
    private final Survey kaiSurvey=new Survey();
    private final ChunkAnchor.Tracker chunkAnchor=new ChunkAnchor.Tracker();
    private final Set<net.minecraft.world.item.Item> pendingDelivery=new HashSet<>();
    { wood.onBreak=pos->{ survey.invalidate(pos); kaiSurvey.invalidate(pos); }; }
    private boolean loaded, disabled, following=true, busy;
    private int revision, nextRequest, nextWarning, languageTicket;
    private String sighting="none";
    private boolean pendingTeleport;
    private int pendingTeleportDeadline;
    private Atlas.Spot pendingTeleportSpot;
    private String pendingTeleportRaw="";

    public static boolean isStaleDuplicate(Villager v) {
        if (v == null || v.level().isClientSide() || !v.entityTags().contains(TAG)) return false;
        var server = ((net.minecraft.server.level.ServerLevel) v.level()).getServer();
        var kai = sessions.get(server);
        return kai != null && kai.loaded && kai.id != null && !v.getUUID().equals(kai.id);
    }

    private Forest.Memory forests;
    private Planner planner;
    private Expedition trip;
    private Conversation conversation;
    private Backpack backpack;
    private final Survival.CombatState combat=new Survival.CombatState();
    private final Survival.TorchState torches=new Survival.TorchState();
    private final Survival.HealState healer=new Survival.HealState();
    private final Survival.ShieldState shielder=new Survival.ShieldState();
    private final HomeChest.DepositState depositor=new HomeChest.DepositState();
    private final Doors.PassageController doors=new Doors.PassageController();
    private final Forest.Replanter replanter=new Forest.Replanter();
    private final ProactiveGear.AutoCrafter crafter=new ProactiveGear.AutoCrafter();
    private final Travel.CatchUpController travel=new Travel.CatchUpController();
    private final Loot.Buddy loot=new Loot.Buddy();
    private final Homestead.Controller homestead=new Homestead.Controller();
    private final Wingman.Controller wingman=new Wingman.Controller();
    private final Curiosity.Controller curiosity=new Curiosity.Controller();
    private final Builder.Job builder=new Builder.Job();

    private Backpack backpack(MinecraftServer server) {
        if (backpack == null) {
            backpack = Backpack.open(server.getWorldPath(LevelResource.ROOT), server.registryAccess());
        }
        return backpack;
    }

    public static void interact(ServerPlayer p, Villager v) {
        var server = p.level().getServer();
        if (!server.isSingleplayer() || !server.isSingleplayerOwner(p.nameAndId())) return;
        var kai = sessions.computeIfAbsent(server, k -> new Kai());
        if (kai.find(p) != v) return;
        var bp = kai.backpack(server);
        bp.migrateLegacy(v.getInventory());
        bp.syncToEntity(v);
        bp.openMenu(p, v, kai.trackTransfer(p,v,bp));
    }

    private Runnable trackTransfer(ServerPlayer p,Villager v,Backpack bp) {
        var server=p.level().getServer();
        var memory=memory(server);
        var order=memory.pendingDelivery();
        if(order==null) return ()->{};
        if(planner==null) planner=Planner.fromLevel(ChunkAnchor.levelOf(v,p));
        int held=Autonomy.countTarget(order,bp.storage(),bp.gear(),planner);
        int owned=Autonomy.countTarget(order,p.getInventory(),null,planner);
        return ()->{
            if(memory.pendingDelivery()!=order) return;
            int taken=Conversation.transferred(held,Autonomy.countTarget(order,bp.storage(),bp.gear(),planner),
                owned,Autonomy.countTarget(order,p.getInventory(),null,planner));
            if(taken==0) return;
            memory.handedOver(taken);
            if (trip!=null) {
                abortTrip(v);
                if(memory.pendingDelivery()!=null && v.isAlive() && !p.isRemoved() && p.level()==v.level()) {
                    say(p,begin(server,p,v,memory.pendingDelivery(),"resume delivery"));
                    return;
                }
            }
            if(!p.isRemoved()) say(p,memory.pendingDelivery()==null?"You've got the whole order.":memory.unfinished());
        };
    }

    public static boolean tryShieldBlock(Villager v, net.minecraft.server.level.ServerLevel level,
                                         net.minecraft.world.damagesource.DamageSource source, float amount) {
        var server = level.getServer();
        var kai = sessions.get(server);
        if (kai == null) return false;
        var bp = kai.backpack(server);
        boolean blocked = kai.shielder.tryBlock(bp, v, level, source, amount);
        if (blocked) bp.flushIfDirty();
        return blocked;
    }

    public static Villager findTargetableKai(net.minecraft.server.level.ServerLevel level, Mob mob,
                                             double maxRange, boolean requireLineOfSight) {
        return Survival.findTargetableKai(level, mob, maxRange, requireLineOfSight);
    }

    public static boolean shouldMobPreferKai(double mobToKaiDistSq, double mobToCurrentPlayerDistSq) {
        return Survival.shouldMobPreferKai(mobToKaiDistSq, mobToCurrentPlayerDistSq);
    }

    private Conversation memory(MinecraftServer server) {
        if (conversation == null) {
            conversation = Conversation.open(server.getWorldPath(LevelResource.ROOT));
        }
        return conversation;
    }

    private void abortTrip(Villager v) {
        if (trip!=null) {
            pendingDelivery.addAll(trip.remainingCargo().keySet());
            if (v!=null) trip.cancel(v);
        }
        trip=null;
    }

    private void cancelHelper() {
        helper.stop();
    }
    private final Skills.Helper helper=new Skills.Helper();
    static void say(ServerPlayer p,String msg) {
        p.sendSystemMessage(Component.literal("<Kai> "+msg));
    }

    public static void tick(MinecraftServer server) {
        if (!server.isSingleplayer()) return;
        for (var p:server.getPlayerList().getPlayers()) {
            if (server.isSingleplayerOwner(p.nameAndId()) && p.isAlive() && !p.isSpectator()) {
                sessions.computeIfAbsent(server,k->new Kai()).step(server,p);
                return;
            }
        }
    }

    private Villager find(ServerPlayer p) {
        var server=p.level().getServer();
        return travel.locateOrRecover(server,p,id,lastSeen,false,server.getTickCount());
    }

    private boolean readyForFrames;
    private final Body body=new Body();
    private static volatile UUID renderedId;
    public static boolean isCompanion(Entity entity) { return entity.getUUID().equals(renderedId); }

    public static void hear(net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.gameevent.GameEvent event,net.minecraft.world.phys.Vec3 pos,Entity source) {
        var session=sessions.get(level.getServer());
        if (session==null) return;
        var v=session.body.current();
        if (v!=null && v.level()==level) session.body.hear(event,pos,source,level.getServer().getTickCount());
    }

    private boolean physical(ServerPlayer p,Villager v,Backpack bp,int now,boolean slow) {
        boolean free=!builder.active() && errand==null && (independent()?autonomy.betweenSteps(now):following) && trip==null && wood.job==null && !hold && !depositor.active()
            && !helper.active(now) && sighting.equals("none");
        if (body.tick(p,v,bp,now,slow,free)) {
            healer.cancel(v);
            return true;
        }
        if (hold || wood.job!=null || v.isPassenger() || v.hurtTime>0 || !sighting.equals("none")) {
            healer.cancel(v);
            return false;
        }
        if (!slow && !healer.eating()) return false;
        var reserved=trip!=null?trip.reservedForPlanAndCargo():independent()?autonomy.reservations():Map.<net.minecraft.world.item.Item,Integer>of();
        boolean busyEating=healer.tickHeal(v,bp.storage(),now,reserved);
        if (busyEating && !healer.eating()) bp.flushIfDirty();
        return busyEating;
    }

    private void fastStep(MinecraftServer server,ServerPlayer p,int now) {
        Villager v=body.current();
        if (!readyForFrames || disabled || v==null || !v.isAlive() || v.isRemoved() || !v.getUUID().equals(id)
                || backpack==null || backpack.isMenuOpen()) return;
        loot.touch(v,backpack.storage(),autonomy);
        if (physical(p,v,backpack,now,false)) return;
        if (independent()) {
            if (autonomy.expeditionDefends() || !combat.tickDefense(server,p,v,backpack.storage(),true,doors,true)) {
                if(autonomy.betweenSteps(now)) wingman.advance(v,now,true,false);
                else autonomy.fastTick(p,v,backpack,kaiSurvey,now);
            }
            return;
        }
        if (builder.active()) {
            if (!combat.tickDefense(server,p,v,backpack.storage(),true,doors,true)) {
                builder.fastTick(p,v,backpack,survey,kaiSurvey,now);
            }
            return;
        }
        if (trip!=null) { trip.fastTick(p,v,now); return; }
        if (wood.job!=null) {
            if (!combat.tickDefense(server,p,v,backpack.storage(),true,doors,true)) wood.advance(v);
            return;
        }

        if (hold || v.isPassenger()) return;
        boolean follow=following && p.level()==v.level();
        if (combat.tickDefense(server,p,v,backpack.storage(),false,doors,follow)) {
            body.idle=false;
            return;
        }
        if (errand!=null) return;
        if (wingman.advance(v,now,follow,depositor.active() || helper.active(now) || !sighting.equals("none"))) return;
        if (body.idle && follow) {
            double distance=v.distanceTo(p);
            var nav=v.getNavigation();
            if (distance<=3) nav.stop();
            else if (!nav.isDone()) nav.setSpeedModifier(Travel.followSpeed(distance));
            else if (now%5==0) nav.moveTo(p,Travel.followSpeed(distance));
        }
    }

    private void step(MinecraftServer server,ServerPlayer p) {
        int now=server.getTickCount();
        if (pendingTeleport) tickPendingTeleport(server,p,now);
        if (now%Body.INTERVAL!=0) { fastStep(server,p,now); return; }
        body.idle=false;
        readyForFrames=false;
        atlas.tick(now,p);
        if (!disabled && memory(server).isEnabled()) atlas.observe(server.getWorldPath(LevelResource.ROOT),p,now);
        if (disabled) { chunkAnchor.release(server); return; }
        if (pendingTeleport) return;
        var root=server.getWorldPath(LevelResource.ROOT);
        var file=root.resolve("kai.uuid");
        try {
            survey.maintain(Survey.serverReader(p.level()),p.blockPosition(),now,36);
            if (!loaded) {
                if (Files.exists(file)) id=UUID.fromString(Files.readString(file).strip());
                if (lastSeen==null) lastSeen=atlas.loadSpot(root,"kai");
                loaded=true;
            }
            var v=id==null?null:travel.locateOrRecover(server,p,id,lastSeen,true,now);
            if (id==null) {
                chunkAnchor.release(server);
                if (!p.onGround()) return;
                v=spawnKaiNear(server,p,false);
                if (v!=null) {
                    say(p,"Hey! Right-click me for my 36-slot backpack & armor slots, or ask me in chat (e.g. 'Kai, get me 6 iron ore').");
                }
                return;
            }
            if (v==null) {
                errand=null;
                pausePlan(p,null,"Lost track of companion.");
                chunkAnchor.release(server);
                if (trip!=null) {
                    abortTrip(null);
                    say(p,"Expedition interrupted. Say 'Kai, guide me to you' to find me.");
                }
                return;
            }
            var bp=backpack(server);
            bp.migrateLegacy(v.getInventory());
            bp.autoEquipFromStorage(v);
            bp.syncToEntity(v);
            if (!v.isAlive()) {
                errand=null;
                pausePlan(p,v,"Companion died.");
                abortTrip(v);
                wood.cancel(v);
                combat.disarm(v);
                depositor.cancel();
                homestead.reset(p.level(),v,bp.storage(),kaiSurvey);
                wingman.reset(p.level(),v,bp.storage(),kaiSurvey);
                doors.reset();
                loot.reset();
                if (v.isPassenger()) v.stopRiding();
                chunkAnchor.release(server);
                survey.invalidate(v.blockPosition());
                kaiSurvey.invalidate(v.blockPosition());
                Files.deleteIfExists(file);
                cancelHelper();
                bp.flushIfDirty();
                memory(server).note("Kai died and respawned.");
                id=null;
                revision++;
                following=true;
                return;
            }
            if (bp.isMenuOpen()) {
                healer.cancel(v);
                chunkAnchor.keepActive(server,v);
                v.getNavigation().stop();
                v.getLookControl().setLookAt(p,30,30);
                bp.flushIfDirty();
                return;
            }
            final var active=travel.tickCatchUp(server,p,v,doors,now,following,
                errand!=null || trip!=null || wood.job!=null || depositor.active(),bp.isMenuOpen(),
                moved->{ id=moved.getUUID(); bp.syncToEntity(moved); });
            if (active==null || !active.isAlive()) { chunkAnchor.release(server); return; }

            chunkAnchor.keepActive(server,active);
            var kaiLevel=ChunkAnchor.levelOf(active,p);
            int kaiRadius=ChunkAnchor.kaiSurveyRadius(server.getPlayerList().getSimulationDistance(),trip!=null);
            kaiSurvey.maintain(Survey.serverReader(kaiLevel),active.blockPosition(),now,28,kaiRadius);

            String dim=kaiLevel.dimension().identifier().toString();
            boolean sameDim=p.level()==kaiLevel;
            lastSeen=new Atlas.Spot(dim,active.blockPosition());
            atlas.record(root,now,lastSeen);

            wood.onTreeBaseBreak=(pos,log)->replanter.recordStump(dim,pos,log,now);
            sighting="none";
            if (sameDim && active.distanceTo(p)<16) {
                var nearest=kaiLevel.getEntitiesOfClass(Mob.class,p.getBoundingBox().inflate(10),
                    mob -> mob.distanceTo(p)<=10 && Survival.isHostileThreat(mob,p,active))
                    .stream().min(Comparator.comparingDouble(mob -> mob.distanceTo(p)));
                if (nearest.isPresent()) {
                    var mob=nearest.get();
                    sighting=mob.getType().getDescription().getString()+" about "+Math.round(mob.distanceTo(p))+" blocks away";
                    if (now>=nextWarning) {
                        say(p,"Heads up! "+sighting+".");
                        nextWarning=now+400;
                    }
                }
            }
            body.bind(active);
            loot.touch(active,bp.storage(),autonomy);
            readyForFrames=true;
            renderedId=active.getUUID();
            boolean between=independent() && autonomy.betweenSteps(now) && sameDim && active.distanceTo(p)<=12;
            if (wingman.isBreaking() && (!sameDim || (!following && !between) || hold || active.isPassenger()
                    || p.isSleeping() || helper.active(now) || depositor.active() || !sighting.equals("none")))
                wingman.cancelBreak(active);
            if (physical(p,active,bp,now,true)) { bp.flushIfDirty(); return; }
            if(!deliveryChecked && sameDim && !busy) {
                deliveryChecked=true;
                var memory=memory(server);
                if (memory.pendingDelivery()!=null && trip==null && !independent() && !builder.active()) {
                    nextFreePlay=Math.max(nextFreePlay,now+1200);
                    say(p,memory.unfinished());
                }
            }
            if (!hold && sameDim && active.distanceTo(p)<=3.6 && sighting.equals("none")
                    && (trip!=null || independent() && !autonomy.mind.running.equals("SHARE_FOOD"))
                    && (p.getFoodData().getFoodLevel()<=8 || p.getHealth()<=6)) {
                var reserved=trip!=null?trip.reservedForPlanAndCargo():autonomy.reservations();
                homestead.tryFeedHungryPlayer(p,active,bp,doors,now,false,reserved);
            }
            if(selfPlay && !independent() && !busy && now>=nextFreePlay && !builder.active()
                    && errand==null && trip==null && wood.job==null && !pendingTeleport
                    && !depositor.active() && !helper.active(now) && sameDim && !active.isPassenger()
                    && !active.isUnderWater() && active.getHealth()>6 && !p.isSleeping() && p.isAlive()
                    && !p.isSpectator() && sighting.equals("none")) {
                nextFreePlay=now+1200;
                controlMind(p,"independent","");
            }
            if (independent()) {
                if(!between) wingman.reset(kaiLevel,active,bp.storage(),kaiSurvey);
                if (!autonomy.expeditionDefends() && combat.tickDefense(server,p,active,bp.storage(),true,doors,true)) {
                    bp.flushIfDirty();
                    return;
                }
                if(between && sighting.equals("none")) {
                    var home=atlas.loadSpot(root,"home");
                    var pos=home!=null && home.dimension().equals(dim)?home.pos():null;
                    if(homestead.tryFeedHungryPlayer(p,active,bp,doors,now,true)
                        || wingman.tick(p,active,bp,doors,pos,replanter,kaiSurvey,now,true,false)) {
                        bp.flushIfDirty();
                        return;
                    }
                }
                if (planner==null) planner=Planner.fromLevel(kaiLevel);
                if (forests==null) forests=new Forest.Memory(root);
                try {
                    autonomy.tick(p,active,bp,planner,kaiSurvey,forests,depositor,homestead,crafter,
                        atlas,root,doors,replanter,now,model,()->buildState(server,p,active));
                } catch(IOException | RuntimeException error) {
                    pausePlan(p,active,"Execution interrupted.");
                    active.getNavigation().stop();
                    say(p,"Independent run paused after "+error.getClass().getSimpleName()+".");
                }
                bp.flushIfDirty();
                return;
            }
            if (trip!=null) {
                homestead.reset(kaiLevel,active,bp.storage(),kaiSurvey);
                wingman.reset(kaiLevel,active,bp.storage(),kaiSurvey);
                combat.disarm(active);
                depositor.cancel();
                if (trip.tick(p,active,now)) {
                    pendingDelivery.addAll(trip.remainingCargo().keySet());
                    var memory=memory(server);
                    memory.handedOver(trip.handedOver());
                    if (trip.outcome()!=null) memory.note(trip.outcome());
                    if (memory.pendingDelivery()!=null) say(p,memory.unfinished());
                    trip=null;
                }
                bp.flushIfDirty();
                return;
            }
            if (wood.job!=null) {
                wingman.reset(kaiLevel,active,bp.storage(),kaiSurvey);
                depositor.cancel();
                if (combat.tickDefense(server,p,active,bp.storage(),true,doors,true)) {
                    bp.flushIfDirty();
                    return;
                }
                doors.tick(p,active,wood.job.pos(),now);
                String result=wood.tick(p,active,bp.storage(),now,false);
                if (result!=null) say(p,result);
                bp.flushIfDirty();
                return;
            }
            if (builder.active()) {
                wingman.reset(kaiLevel,active,bp.storage(),kaiSurvey);
                depositor.cancel();
                if (planner==null) planner=Planner.fromLevel(kaiLevel);
                if (forests==null) forests=new Forest.Memory(root);
                if (combat.tickDefense(server,p,active,bp.storage(),true,doors,true)) {
                    bp.flushIfDirty();
                    return;
                }
                combat.disarm(active);
                String res=builder.tick(p,active,bp,planner,forests,survey,kaiSurvey,atlas,root,doors,replanter,now);
                if (res!=null) {
                    say(p,res);
                    memory(server).note(res);
                }
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }

            if (hold) {
                wingman.reset(kaiLevel,active,bp.storage(),kaiSurvey);
                active.getNavigation().stop();
                bp.flushIfDirty();
                return;
            }
            var homeSpot=atlas.loadSpot(root,"home");
            var homePos=(homeSpot!=null && homeSpot.dimension().equals(dim)) ? homeSpot.pos() : null;


            if (errand==null && sameDim && travel.tickBoatPassenger(p,active,doors,now,following)) {
                combat.disarm(active);
                depositor.cancel();
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            if (combat.tickDefense(server,p,active,bp.storage(),false,doors,sameDim && following)) {
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            if (errand!=null) {
                String result=errand.tick(p,active,bp,doors,homestead,kaiSurvey,now);
                if (result!=null) {
                    if (errand.arrived && errand.request.verb().equals("visit")) {
                        following=false;
                        hold=true;
                    }
                    errand=null;
                    active.getNavigation().stop();
                    say(p,result);
                    memory(server).note(result);
                }
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            depositor.maybeAutoStart(p,active,atlas,root,bp.storage(),pendingDelivery,now);
            if (depositor.tick(p,active,bp.storage(),pendingDelivery,now,bp,doors)) {
                bp.flushIfDirty();
                return;
            }
            if (sameDim && following && !p.isSleeping() && !helper.active(now) && sighting.equals("none")
                    && homestead.tryFeedHungryPlayer(p,active,bp,doors,now,true)) {
                bp.flushIfDirty();
                return;
            }
            if (sameDim && following && !helper.active(now) && sighting.equals("none")
                    && wingman.tick(p,active,bp,doors,homePos,replanter,kaiSurvey,now,true,false)) {
                if (p.isSleeping()) body.bedPlaced(now);
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            if (replanter.tick(p,active,bp.storage(),doors,kaiSurvey,now,following,false)) {
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            if (loot.tick(p,active,bp.storage(),doors,now,following)) {
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            if (torches.tickProactive(p,active,bp.storage(),doors,homePos,now,Map.of(),kaiSurvey,following)) {
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            if (planner==null) planner=Planner.fromLevel(kaiLevel);
            if (sighting.equals("none") && crafter.tick(p,active,bp,planner,pendingDelivery,kaiSurvey,now)) {
                bp.flushIfDirty();
                return;
            }
            if (sighting.equals("none") && homestead.tick(p,active,bp,doors,homePos,kaiSurvey,now,following,false)) {
                doors.closeCleared(p,active,now);
                bp.flushIfDirty();
                return;
            }
            if (sameDim && !hold) {
                curiosity.tick(server,p,active,kaiSurvey,homePos,model,
                    ()->buildState(server,p,active),memory(server),()->revision,now,
                    helper.active(now) || depositor.active() || !sighting.equals("none") || p.isSleeping());
            }
            bp.flushIfDirty();
            if (sameDim && helper.active(now)) doors.preparePath(p,active,p.blockPosition(),now);
            if (sameDim && helper.tick(now,p,active,bp.storage(),!sighting.equals("none"))) {
                doors.closeCleared(p,active,now);
                return;
            }
            double followDist=sameDim?active.distanceTo(p):Double.POSITIVE_INFINITY;
            if (following && sameDim && followDist>3) {
                doors.tick(p,active,p.blockPosition(),now);
                active.getNavigation().moveTo(p,Travel.followSpeed(followDist));
            } else {
                doors.tick(p,active,null,now);
                active.getNavigation().stop();
            }
            body.idle=true;
        } catch(IOException | IllegalArgumentException e) {
            chunkAnchor.release(server);
            disabled=true;
            say(p,"Cannot read or save kai.uuid. Companion paused to avoid duplicates.");
        }
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("kai")
            .executes(ctx->command(ctx.getSource().getPlayerOrException(),"help","","help"))
            .then(Commands.argument("message",StringArgumentType.greedyString()).executes(ctx->{
                String raw=StringArgumentType.getString(ctx,"message");
                var intent=Speech.slash(raw);
                return command(ctx.getSource().getPlayerOrException(),intent.action(),intent.prompt(),raw);
            })));
    }

    public static void chat(ServerPlayer p,String text) {
        var intent=Speech.spoken(text);
        command(p,intent.action(),intent.prompt(),text);
    }

    private static int command(ServerPlayer p,String action,String prompt,String rawInput) {
        var server=p.level().getServer();
        if (!server.isSingleplayer() || !server.isSingleplayerOwner(p.nameAndId())) return 0;
        if (action.equals("limit")) { say(p,"I can carry out a request for 1 to 16 logs at a time."); return 0; }
        if (action.equals("help")) {
            say(p,"Say Kai, start direct chat to send normal chat to Kai (may use NVIDIA). Say end direct chat to exit.");
            say(p,"Talk to me naturally. Try 'Kai, could you rustle up half a dozen logs?' or 'Kai, two more like those.'");
            say(p,"Try 'Kai, this is the smithy', 'Kai, put the iron in the smithy', or 'Kai, what do we still need?'.");
            say(p,"I play independently by default. Try 'Kai, follow me', 'Kai, goal gather iron', 'Kai, do your own thing' or 'Kai, stop'.");
            say(p,"Right-click me to open my 36-slot backpack & armor/shield slots, or talk to me in chat!");
            say(p,"Try 'Kai, tp', 'Kai, build a 9x7x11 glass greenhouse with a front doorway', 'Kai, mine 6 iron ore', 'Kai, store extras', or 'Kai, find diamond ore'.");
            say(p,"On my own: I catch up & ride boats, use bow+sword combat, grab loot drops, open doors & gates, replant saplings, craft gear, and light dark corners.");
            return 1;
        }
        var kai=sessions.computeIfAbsent(server,k->new Kai());
        var mem=kai.memory(server);
        // Understand the utterance before touching the active task. Chat and clarification
        // must not interrupt navigation, crafting or an independent run.
        if(action.equals("cancelDelivery")) {
            if(mem.pendingDelivery()==null) {say(p,"I have no saved delivery.");return 0;}
            mem.cancelDelivery();
            if(kai.trip!=null) kai.abortTrip(kai.find(p));
            say(p,"Delivery cancelled. I'll keep the supplies in my bag.");
            return 1;
        }
        if(action.equals("resumeDelivery")) {
            var order=mem.pendingDelivery();
            if (order==null) {say(p,"I have no saved delivery.");return 0;}
            if (kai.trip!=null) {say(p,"I'm already "+kai.trip.status()+".");return 1;}
            var active=kai.find(p);
            if(active==null || !active.isAlive() || active.level()!=p.level() || kai.disabled) {
                say(p,"Call me over first so I can finish the delivery.");return 0;
            }
            if(kai.builder.active() || kai.errand!=null || kai.backpack(server).isMenuOpen()) {
                say(p,"Let me finish the current task or close my backpack first.");return 0;
            }
            if (kai.independent()) kai.pausePlan(p,active,"Resuming your delivery.");
            if (kai.forests==null) kai.forests=new Forest.Memory(server.getWorldPath(LevelResource.ROOT));
            kai.busy=false;
            String reply=kai.begin(server,p,active,order,"resume delivery");
            if(kai.trip!=null) mem.referTo(order);
            say(p,reply);
            mem.remember(rawInput,reply);
            return 1;
        }
        if (action.equals("ask")) return kai.understand(server,p,prompt,rawInput);
        if (kai.busy && !List.of("status","bag","mind","home","recap","marks","place").contains(action)) {
            kai.revision++;
            kai.busy=false;
        }
        if (action.equals("checklist")) { say(p,mem.checklist(prompt)); return 1; }
        if (action.equals("place")) {
            var spot=kai.atlas.loadSpot(server.getWorldPath(LevelResource.ROOT),prompt);
            say(p,spot==null?"I haven't learned "+prompt+" yet. Say 'Kai, mark this as "+prompt+"' there.":prompt+" is "+spot.serialize()+".");
            return 1;
        }
        if(List.of("follow","wait","stop","auto").contains(action)) kai.selfPlay=false;
        if (kai.errand!=null && List.of("follow","wait","stop").contains(action)) {
            kai.errand=null;
            var active=kai.find(p);
            if (active!=null) active.getNavigation().stop();
        }
        if (List.of("independent","resume","mind","forgetgoal").contains(action)) {
            if (action.equals("forgetgoal") && kai.independent()) kai.pausePlan(p,kai.find(p),"Cleared by player.");
            kai.controlMind(p,action,prompt);
            return 1;
        }
        if (kai.independent()) {
            if (action.equals("status")) { say(p,kai.autonomy.status()); return 1; }
            if (!List.of("bag","locate","recap","forest","marks","home","scan","memory","tool","find","guide","scout").contains(action)) {
                boolean hadGoal=kai.autonomy.mind==kai.autonomy.playerMind;
                kai.pausePlan(p,kai.find(p),"Player took over.");
                if (hadGoal && !action.equals("stop")) say(p,"Paused my goal. Say Kai, resume your goal to continue.");
            }
        }
        if (action.equals("recap")) {
            for (String event:mem.recap()) say(p,event);
            return 1;
        }
        if (action.equals("scan")) {
            String reply=kai.scanChunks(p,server.getTickCount());
            say(p,reply);
            mem.remember(rawInput,reply);
            return 1;
        }
        if (action.equals("find")) {
            var current=kai.find(p);
            var center=current!=null && current.level()==p.level()?current.blockPosition():p.blockPosition();
            String reply=kai.findBlocks(p,center,server.getTickCount(),prompt);
            say(p,reply);
            mem.remember(rawInput,reply);
            if (reply.startsWith("Found ")) mem.note("Located " + prompt + " nearby.");
            return 1;
        }
        if (action.equals("tool")) {
            String reply=describeTool(prompt);
            say(p,reply);
            mem.remember(rawInput,reply);
            return 1;
        }
        if (action.equals("memory")) {
            if (!prompt.equals("status")) kai.revision++;
            say(p,mem.control(prompt));
            if ((prompt.equals("off") || prompt.equals("clear"))
                    && !kai.atlas.clearLearned(server.getWorldPath(LevelResource.ROOT)))
                say(p,"I couldn't remove all automatically learned places from disk.");
            return 1;
        }
        if (kai.forests==null) kai.forests=new Forest.Memory(server.getWorldPath(LevelResource.ROOT));
        if (action.equals("forest")) {
            var known=kai.forests.nearby(p.level().dimension().identifier().toString());
            String reply=known.isEmpty()
                ? "No trees remembered here yet. Say 'Kai, find a tree'."
                : "Recent tree sightings: "+String.join(" | ",known.stream().limit(3).map(pos->pos.toShortString()).toList());
            say(p,reply);
            mem.remember(rawInput,reply);
            return 1;
        }
        if (action.equals("compassoff")) {
            kai.atlas.stop();
            say(p,"Compass off.");
            mem.remember(rawInput,"Compass off.");
            return 1;
        }
        if (List.of("sethome","home","guide","mark","marks","locate").contains(action)) {
            var here=new Atlas.Spot(p.level().dimension().identifier().toString(),p.blockPosition());
            String reply=kai.atlas.command(server.getWorldPath(LevelResource.ROOT),server.getTickCount(),here,action,prompt,kai.lastSeen);
            say(p,reply);
            mem.remember(rawInput,reply);
            noteSavedLandmark(mem,action,prompt,here,reply);
            return 1;
        }
        if (action.equals("stop")) {
            kai.clearPendingTeleport(server);
            mem.referTo(null);
            mem.cancelDelivery();
            kai.hold=true;
            kai.atlas.stop();
            kai.revision++;
            kai.cancelHelper();
            kai.depositor.cancel();
            kai.following=false;
            var current=kai.find(p);
            boolean hadTrip=kai.trip!=null || kai.builder.active();
            kai.abortTrip(current);
            kai.builder.cancel(current);
            if (current!=null) {
                kai.wingman.cancelBreak(current);
                kai.wood.cancel(current);
                kai.combat.disarm(current);
                current.getNavigation().stop();
            } else kai.wood.job=null;
            String reply="Stopped. Say 'Kai, follow me' to resume.";
            say(p,reply);
            mem.remember(rawInput,reply);
            if (hadTrip) mem.note("Stopped previous expedition.");
            return 1;
        }
        if (action.equals("teleport")) {
            // Give the player time to interact before another independent expedition.
            kai.nextFreePlay=server.getTickCount()+1200;
            return kai.teleportToPlayer(server,p,rawInput);
        }
        if (kai.disabled || kai.find(p)==null) {
            say(p,"I'm not loaded nearby. Try 'Kai, tp' to teleport me directly to you, or return to where you last saw me.");
            return 0;
        }
        return kai.handle(server,p,action,prompt,rawInput);
    }

    private void clearPendingTeleport(MinecraftServer server) {
        if (pendingTeleportSpot!=null && server!=null) {
            Travel.removeRecoveryTicket(Travel.findDimension(server,pendingTeleportSpot.dimension()),pendingTeleportSpot);
        }
        pendingTeleport=false;
        pendingTeleportDeadline=0;
        pendingTeleportSpot=null;
        pendingTeleportRaw="";
    }

    private static void saveUuid(Path file,UUID uuid) throws IOException {
        Files.writeString(file,uuid.toString(),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);
    }

    private Villager spawnKaiNear(MinecraftServer server,ServerPlayer p,boolean allowMidair) throws IOException {
        var root=server.getWorldPath(LevelResource.ROOT);
        var file=root.resolve("kai.uuid");
        Villager v=EntityType.VILLAGER.create(p.level(),EntitySpawnReason.COMMAND);
        if (v==null) return null;

        var openBoat=Travel.joinablePlayerBoat(p);
        var landing=Travel.findLiveLanding(p.level(),v,p.blockPosition());
        net.minecraft.world.phys.Vec3 spawnPos=null;
        if (openBoat!=null) {
            spawnPos=new net.minecraft.world.phys.Vec3(openBoat.getX(),openBoat.getY()+0.25,openBoat.getZ());
        } else if (landing!=null) {
            spawnPos=new net.minecraft.world.phys.Vec3(landing.getX()+0.5,landing.getY(),landing.getZ()+0.5);
        } else {
            for (var dir:Direction.Plane.HORIZONTAL) {
                var pos=p.blockPosition().relative(dir,2);
                var floor=pos.below();
                if (!p.level().getWorldBorder().isWithinBounds(pos)
                        || !p.level().getBlockState(floor).isFaceSturdy(p.level(),floor,Direction.UP)
                        || !p.level().isEmptyBlock(pos) || !p.level().isEmptyBlock(pos.above())) continue;
                v.snapTo(pos.getX()+0.5,pos.getY(),pos.getZ()+0.5);
                if (p.level().noCollision(v)) {
                    spawnPos=v.position();
                    break;
                }
            }
            if (spawnPos==null && allowMidair) {
                spawnPos=new net.minecraft.world.phys.Vec3(p.getX(),p.getY(),p.getZ());
            }
        }
        if (spawnPos==null) return null;

        v.snapTo(spawnPos.x,spawnPos.y,spawnPos.z,p.getYRot(),0.0f);
        v.setCustomName(Component.literal("Kai"));
        v.setCustomNameVisible(true);
        v.setPersistenceRequired();
        v.setCanPickUpLoot(false);
        v.addTag(TAG);
        if (!p.level().addFreshEntity(v)) return null;

        id=v.getUUID();
        saveUuid(file,id);
        var bp=backpack(server);
        bp.migrateLegacy(v.getInventory());
        bp.autoEquipFromStorage(v);
        bp.syncToEntity(v);
        bp.flushIfDirty();
        if (openBoat!=null) v.startRiding(openBoat);
        lastSeen=new Atlas.Spot(p.level().dimension().identifier().toString(),v.blockPosition());
        atlas.record(root,server.getTickCount(),lastSeen);
        chunkAnchor.keepActive(server,v);
        return v;
    }

    private int teleportToPlayer(MinecraftServer server,ServerPlayer p,String rawInput) {
        if (disabled) { say(p,"Cannot read or save kai.uuid. Companion paused to avoid duplicates."); return 0; }
        var root=server.getWorldPath(LevelResource.ROOT);
        var file=root.resolve("kai.uuid");
        int now=server.getTickCount();
        try {
            if (!loaded) {
                if (Files.exists(file)) id=UUID.fromString(Files.readString(file).strip());
                if (lastSeen==null) lastSeen=atlas.loadSpot(root,"kai");
                loaded=true;
            }
            clearPendingTeleport(server);
            Villager loadedKai=id==null?null:travel.locateOrRecover(server,p,id,lastSeen,false,now);
            if (loadedKai!=null) {
                if (!loadedKai.isAlive()) {
                    Files.deleteIfExists(file);
                    id=null;
                    chunkAnchor.release(server);
                } else {
                    finishTeleportWithEntity(server,p,loadedKai,rawInput);
                    return 1;
                }
            }
            if (id==null) {
                hold=false;
                following=true;
                revision++;
                Villager spawned=spawnKaiNear(server,p,true);
                if (spawned==null) { say(p,"Could not find clear space to summon Kai beside you."); return 0; }
                String reply="Summoned Kai right beside you!";
                say(p,reply);
                memory(server).remember(rawInput,reply);
                return 1;
            }

            Atlas.Spot spot=lastSeen!=null?lastSeen:atlas.loadSpot(root,"kai");
            if (spot!=null) {
                var targetDim=Travel.addRecoveryTicket(server,spot);
                Entity imm=targetDim!=null?targetDim.getEntity(id):null;
                if (imm instanceof Villager mv && mv.entityTags().contains(TAG)) {
                    Travel.removeRecoveryTicket(targetDim,spot);
                    if (mv.isAlive()) {
                        finishTeleportWithEntity(server,p,mv,rawInput);
                        return 1;
                    }
                    Files.deleteIfExists(file);
                    id=null;
                    chunkAnchor.release(server);
                    hold=false;
                    following=true;
                    revision++;
                    Villager spawned=spawnKaiNear(server,p,true);
                    String reply=spawned!=null?"Summoned Kai right beside you!":"Could not summon Kai here.";
                    say(p,reply);
                    memory(server).remember(rawInput,reply);
                    return spawned!=null?1:0;
                }
                hold=false;
                following=true;
                revision++;
                cancelHelper();
                depositor.cancel();
                errand=null;
                pausePlan(p,null,"Teleporting to player.");
                abortTrip(null);
                builder.cancel(null);
                pendingTeleport=true;
                pendingTeleportDeadline=now+30;
                pendingTeleportSpot=spot;
                pendingTeleportRaw=rawInput;
                say(p,"Kai is in an unloaded area — loading chunk to teleport directly to you...");
                return 1;
            }

            Files.deleteIfExists(file);
            id=null;
            chunkAnchor.release(server);
            hold=false;
            following=true;
            revision++;
            Villager spawned=spawnKaiNear(server,p,true);
            String reply=spawned!=null?"Teleported Kai right beside you!":"Could not find clear space to teleport Kai here.";
            say(p,reply);
            memory(server).remember(rawInput,reply);
            return spawned!=null?1:0;
        } catch(IOException | IllegalArgumentException error) {
            say(p,"Cannot read or save kai.uuid while teleporting.");
            return 0;
        }
    }

    private void tickPendingTeleport(MinecraftServer server,ServerPlayer p,int now) {
        if (!pendingTeleport) return;
        try {
            Villager recovered=null;
            if (id!=null) {
                Entity found=p.level().getEntityInAnyDimension(id);
                if (found==null && pendingTeleportSpot!=null) {
                    var td=Travel.findDimension(server,pendingTeleportSpot.dimension());
                    if (td!=null) found=td.getEntity(id);
                }
                if (found instanceof Villager mv && mv.entityTags().contains(TAG)) {
                    recovered=mv;
                }
            }
            if (recovered!=null) {
                String raw=pendingTeleportRaw;
                clearPendingTeleport(server);
                if (recovered.isAlive()) {
                    finishTeleportWithEntity(server,p,recovered,raw);
                    return;
                }
                var root=server.getWorldPath(LevelResource.ROOT);
                Files.deleteIfExists(root.resolve("kai.uuid"));
                id=null;
                chunkAnchor.release(server);
                Villager spawned=spawnKaiNear(server,p,true);
                if (spawned!=null) {
                    String reply="Summoned Kai right beside you!";
                    say(p,reply);
                    memory(server).remember(raw,reply);
                }
                return;
            }
            if (now>=pendingTeleportDeadline) {
                String raw=pendingTeleportRaw;
                clearPendingTeleport(server);
                var root=server.getWorldPath(LevelResource.ROOT);
                Files.deleteIfExists(root.resolve("kai.uuid"));
                id=null;
                chunkAnchor.release(server);
                Villager spawned=spawnKaiNear(server,p,true);
                String reply=spawned!=null?"Teleported Kai right beside you!":"Could not summon Kai right here.";
                say(p,reply);
                memory(server).remember(raw,reply);
            }
        } catch(IOException ignored) {
            clearPendingTeleport(server);
        }
    }

    private void finishTeleportWithEntity(MinecraftServer server,ServerPlayer p,Villager v,String rawInput) throws IOException {
        var root=server.getWorldPath(LevelResource.ROOT);
        var file=root.resolve("kai.uuid");
        int now=server.getTickCount();
        hold=false;
        following=true;
        revision++;
        errand=null;
        cancelHelper();
        depositor.cancel();
        pausePlan(p,v,"Teleported to player.");
        abortTrip(v);
        builder.cancel(v);
        wood.cancel(v);
        healer.cancel(v);
        combat.disarm(v);
        homestead.reset(ChunkAnchor.levelOf(v,p),v,backpack(server).storage(),kaiSurvey);
        wingman.reset(ChunkAnchor.levelOf(v,p),v,backpack(server).storage(),kaiSurvey);

        Villager moved=Travel.CatchUpController.warpDirect(server,p,v,doors,mv->{
            id=mv.getUUID();
            try { saveUuid(file,id); } catch(IOException ignored) {}
        });
        if (moved==null) moved=v;
        var bp=backpack(server);
        bp.migrateLegacy(moved.getInventory());
        bp.autoEquipFromStorage(moved);
        bp.syncToEntity(moved);
        bp.flushIfDirty();
        lastSeen=new Atlas.Spot(p.level().dimension().identifier().toString(),moved.blockPosition());
        atlas.record(root,now,lastSeen);
        chunkAnchor.keepActive(server,moved);
        readyForFrames=true;
        renderedId=moved.getUUID();
        body.bind(moved);
        String reply="Teleported right to you!";
        say(p,reply);
        if (rawInput!=null && !rawInput.isBlank()) memory(server).remember(rawInput,reply);
    }

    private void offline(ServerPlayer p,Villager v,String rawInput,String message) {
        var d=Local.respond(message);
        if (d.action()==Nim.Action.FOLLOW || d.action()==Nim.Action.WAIT) {
            cancelHelper();
            wood.cancel(v);
            selfPlay=false;
            pausePlan(p,v,"Player took over.");
            following=d.action()==Nim.Action.FOLLOW;
            if (!following) v.getNavigation().stop();
        }
        String reply=d.action()==Nim.Action.SCOUT?scoutWithSurvey(p,v,p.level().getServer().getTickCount()):d.reply();
        say(p,"[Offline] "+reply);
        memory(p.level().getServer()).remember(rawInput,reply);
    }

    private String scoutWithSurvey(ServerPlayer p,Villager v,int now) {
        String local=Skills.scout(v);
        if (!local.startsWith("No visible logs")) return local;
        return findBlocks(p,v.blockPosition(),now,"wood");
    }

    private String findBlocks(ServerPlayer p,net.minecraft.core.BlockPos center,int now,String queryText) {
        var query=BlockQuery.parse(queryText);
        if (query.isEmpty()) {
            return "I don't recognize '"+queryText+"'. Try blocks like dirt, oak log, iron ore, diamond ore, chest or water.";
        }
        var res=survey.findNearest(Survey.serverReader(p.level()),center,query,now,3);
        if (res.matches().isEmpty()) {
            return "No "+query.label+" found across "+res.loadedChunksChecked()+" loaded chunks (up to 16 chunks away).";
        }
        String dim=p.level().dimension().identifier().toString();
        var best=res.matches().getFirst();
        atlas.point(now,new Atlas.Spot(dim,best.pos()),query.label);
        var parts=new ArrayList<String>();
        for (var m:res.matches()) {
            var spot=new Atlas.Spot(dim,m.pos());
            String dir=spot.guide(p.blockPosition());
            String size=m.largeCluster()?m.clusterSize()+"+":"x"+m.clusterSize();
            String exp=m.exposed()?"exposed":"buried";
            parts.add(m.block().getName().getString()+" ("+size+", "+exp+") "+dir+" at "+m.pos().toShortString());
        }
        return "Found "+query.label+" in 16-chunk scan ("+res.loadedChunksChecked()+" chunks checked, "
            +res.chunksPruned()+" pruned): "+String.join(" | ",parts)
            +". Compass set to nearest (say 'Kai, hide the compass' to clear).";
    }

    private String scanChunks(ServerPlayer p,int now) {
        var sum=survey.summarize(Survey.serverReader(p.level()),p.blockPosition(),now);
        var notable=new ArrayList<String>();
        var watch=new ArrayList<net.minecraft.world.level.block.Block>(Wood.RECIPES.keySet());
        watch.addAll(List.of(
            net.minecraft.world.level.block.Blocks.DIAMOND_ORE,net.minecraft.world.level.block.Blocks.DEEPSLATE_DIAMOND_ORE,
            net.minecraft.world.level.block.Blocks.IRON_ORE,net.minecraft.world.level.block.Blocks.DEEPSLATE_IRON_ORE,
            net.minecraft.world.level.block.Blocks.COAL_ORE,net.minecraft.world.level.block.Blocks.DEEPSLATE_COAL_ORE,
            net.minecraft.world.level.block.Blocks.COPPER_ORE,net.minecraft.world.level.block.Blocks.DEEPSLATE_COPPER_ORE,
            net.minecraft.world.level.block.Blocks.GOLD_ORE,net.minecraft.world.level.block.Blocks.DEEPSLATE_GOLD_ORE,
            net.minecraft.world.level.block.Blocks.CHEST,net.minecraft.world.level.block.Blocks.BARREL,
            net.minecraft.world.level.block.Blocks.DIRT,net.minecraft.world.level.block.Blocks.SAND,
            net.minecraft.world.level.block.Blocks.WATER,net.minecraft.world.level.block.Blocks.LAVA));
        for (var b:watch) {
            int n=sum.totals().getOrDefault(b,0);
            if (n>0) notable.add(b.getName().getString()+": "+n);
            if (notable.size()>=8) break;
        }
        return "16-chunk survey: "+sum.loadedChunksInRange()+" loaded chunks indexed ("+sum.totalBlocks()+" blocks)."
            +(notable.isEmpty()?"":" Top finds: "+String.join(", ",notable)+".")
            +" Ask 'Kai, find <block>' for exact coordinates.";
    }

    private static String describeTool(String queryText) {
        var query=BlockQuery.parse(queryText);
        if (query.isEmpty()) {
            return "I don't recognize block '"+queryText+"'. Try iron ore, diamond ore, obsidian, dirt or oak log.";
        }
        var lines=new ArrayList<String>();
        for (var block:query.blocks) {
            lines.add(Tooling.describe(block));
            if (lines.size()>=2) break;
        }
        return String.join(" ",lines);
    }

    private String begin(MinecraftServer server,ServerPlayer p,Villager v,Order order,String request) {
        if (!v.isAlive()) return "I can't start a trip right now.";
        hold=false;
        revision++;
        abortTrip(v);
        wood.cancel(v);
        depositor.cancel();
        cancelHelper();
        following=true;
        if (planner==null) planner=Planner.fromLevel(ChunkAnchor.levelOf(v,p));
        var bag=backpack(server).storage();
        var delivery=order.delivery(bag,planner,request);
        order=delivery.work();
        var nextTrip=new Expedition(forests,kaiSurvey,planner,bag,replanter,doors,p,v,server.getTickCount(),delivery);
        if (!nextTrip.emptySearch()) {
            deliveryChecked=true;
            memory(server).track(delivery);
        }
        if (delivery.ready()) {
            trip=nextTrip;
            return "I've already got "+delivery.total()+" x "+trip.targetLabel()+". Bringing it over.";
        }
        if (order.product().equals("craft")) {
            if (nextTrip.emptySearch()) {
                nextTrip.cancel(v);
                return nextTrip.failureMessage();
            }
            trip=nextTrip;
            if (delivery.stocked()>0)
                return "I have "+delivery.stocked()+" of "+delivery.total()+" "+trip.craftTargetName()+". I'll get the rest.";
            if (planner.hasRawSource(Order.resolveCraftItem(order.blockQuery())))
                return "I'll gather "+order.amount()+" x "+trip.craftTargetName()+".";
            return "I'll make "+order.amount()+" x "+nextTrip.craftTargetName()+": "+nextTrip.planSummary()+".";
        }
        if (order.product().equals("block")) {
            if (nextTrip.emptySearch()) {
                nextTrip.cancel(v);
                return nextTrip.failureMessage();
            }
            trip=nextTrip;
            if (nextTrip.hasPlan()) {
                return "I'll craft the needed tool and gather "+order.blockQuery()+": "+nextTrip.planSummary()+".";
            }
            if (nextTrip.isBranchMining()) {
                return "No mapped "+order.blockQuery()+" veins nearby, so I'll staircase to Y="+nextTrip.branchTargetY()+" and branch-mine "+order.amount()+".";
            }
            return "I'll search up to 16 chunks and collect "+order.amount()+" "+order.blockQuery()+" block(s). I'll bring them back.";
        }
        trip=nextTrip;
        int logs=order.needed(bag);
        if (order.product().equals("explore")) return "I'll look for a tree and return without cutting it.";
        if (logs==0) return "I have the materials. I'll make the "+order.product()+" and bring it over.";
        return "I'll find a tree and collect "+logs+" log(s)"+(order.product().equals("logs")?"":" for "+order.product())+". I'll bring the result back.";
    }

    private String buildState(MinecraftServer server,ServerPlayer p,Villager v) {
        var kaiLevel=ChunkAnchor.levelOf(v,p);
        String dim=kaiLevel.dimension().identifier().toString();
        boolean sameDim=p.level()==kaiLevel;
        var root=server.getWorldPath(LevelResource.ROOT);
        var here=new Atlas.Spot(dim,v.blockPosition());
        var bp=backpack(server);
        var bag=bp.storage();
        int bestPickTier=Tooling.maxPickaxeTier(bag);
        String pickCap=switch(bestPickTier) {
            case 1 -> "1 (wood - coal/stone)";
            case 2 -> "2 (stone - copper/iron)";
            case 3 -> "3 (iron - gold/diamond/emerald/redstone)";
            case 4 -> "4 (diamond/netherite - obsidian/all)";
            default -> "0 (hand only)";
        };
        boolean onSurface=kaiLevel.canSeeSky(v.blockPosition().above());
        int blockLight=kaiLevel.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,v.blockPosition());
        return "Goal="+(independent()?autonomy.mind.goal:builder.active()?builder.status():errand!=null?errand.status():trip!=null?trip.status():"none")
            +", mode="+(independent()?(autonomy.mind==autonomy.life?"FREE_PLAY":"PLAYER_GOAL"):following?"FOLLOW":"WAIT")
            +", distance="+(sameDim?Math.round(v.distanceTo(p)):"other-dim")
            +", kaiDim="+dim
            +", kaiChunks="+chunkAnchor.activeLoadedChunks()+"(r="+chunkAnchor.activeRadius()+")"
            +", kaiY="+v.getBlockY()
            +", playerY="+p.getBlockY()
            +", env="+(onSurface?"surface":"cave/underground")
            +", blockLight="+blockLight
            +", dark="+kaiLevel.isDarkOutside()
            +", playerHealth="+Math.round(p.getHealth())+"/20"
            +", kaiHealth="+Math.round(v.getHealth())+"/20"
            +", visibleEnemy="+sighting
            +", bag="+Wood.inventory(bag)
            +", gear="+Wood.inventory(bp.gear())
            +", freeSlots="+HomeChest.emptySlots(bag)
            +", ridingBoat="+(v.isPassenger())
            +", arrows="+Survival.countArrows(bag)
            +", replantsQueued="+replanter.pendingCount()
            +", tools="+Tooling.summarizeBagTools(bag)
            +", pickTier="+pickCap
            +", landmarks="+atlas.summary(root,here)+memory(server).teamContext()
            +(pendingDelivery.isEmpty()?"":", awaitingGive="+pendingDelivery.size())
            +", gathering="+(wood.job!=null)
            +", "+kaiSurvey.nimSummary(v.blockPosition())
            +", oreDepth=["+kaiSurvey.oreDepthHints(v.blockPosition(),kaiLevel.getMinSectionY())+"]"
            +", oreYTargets=["+Geology.targetsSummary(dim)+"]";
    }

    private int handle(MinecraftServer server,ServerPlayer p,String action,String prompt,String rawInput) {
        var v=find(p);
        var mem=memory(server);
        if (errand!=null && !List.of("status","bag","scout").contains(action)) {
            say(p,"I'm working on "+errand.status()+". Say 'Kai, stop' to cancel.");
            return 0;
        }
        if (builder.active() && !List.of("status","bag","scout","follow","wait").contains(action)) {
            say(p,"I'm currently "+builder.status()+". Say 'Kai, stop' to cancel.");
            return 0;
        }
        if (action.equals("build")) {
            String reply=beginBuild(server,p,v,prompt);
            say(p,reply);
            if (!reply.startsWith("I'm busy")) mem.remember(rawInput,reply);
            return reply.startsWith("I'm busy") ? 0 : 1;
        }
        if (action.equals("errand")) {
            var request=BaseTask.parse(prompt);
            if (request==null || !Atlas.valid(request.place())) { say(p,"I couldn't identify that place."); return 0; }
            var spot=atlas.loadSpot(server.getWorldPath(LevelResource.ROOT),request.place());
            if (spot==null) {
                say(p,"I don't know "+request.place()+" yet. Say 'Kai, mark this as "+request.place()+"' there.");
                return 0;
            }
            if (trip!=null || wood.job!=null || v.isPassenger() || !v.isAlive() || backpack(server).isMenuOpen()) {
                say(p,"I'm busy. Finish the current task or say 'Kai, stop' first.");
                return 0;
            }
            if (p.level()!=v.level() || !spot.dimension().equals(v.level().dimension().identifier().toString())) {
                say(p,"That errand needs us both in "+spot.dimension()+"."); return 0;
            }
            var item=BaseTask.resolve(request.item());
            if (item!=null && request.amount()!=Integer.MAX_VALUE && backpack(server).storage().countItem(item)<request.amount()) {
                say(p,"I don't have "+request.amount()+" "+request.item()+" in my backpack."); return 0;
            }
            if (request.verb().equals("store") && (item==null || request.amount()<=0 || backpack(server).storage().countItem(item)==0)) {
                say(p,"I couldn't match "+request.item()+" in my backpack."
                    +(request.item().equals("iron")?" Iron means ingots. Ask for raw iron separately.":""));
                return 0;
            }
            revision++;
            hold=false;
            depositor.cancel();
            cancelHelper();
            wingman.cancelBreak(v);
            v.getNavigation().stop();
            errand=new BaseTask(request,spot,item,server.getTickCount());
            String reply="Heading to "+request.place().replace('_',' ')+(request.verb().equals("visit")?"":" to "+request.verb()+(item==null?"":" "+request.item()))+".";
            say(p,reply);
            mem.remember(rawInput,reply);
            return 1;
        }
        if (List.of("follow","auto","store","deposit","target").contains(action)) hold=false;
        if (action.equals("talk") && !Understanding.cautious(prompt)) {
            var bp=backpack(server);
            String followUp=curiosity.tryHandleFollowUp(server,p,v,atlas,server.getWorldPath(LevelResource.ROOT),
                bp.storage(),kaiSurvey,mem,prompt,server.getTickCount());
            if (followUp!=null) {
                bp.flushIfDirty();
                say(p,followUp);
                mem.remember(rawInput,followUp);
                return 1;
            }
        }
        Order task=switch(action) {
            case "talk" -> Understanding.cautious(prompt)?null:Order.parse(prompt);
            case "wood" -> new Order("logs",4);
            case "make","planks" -> new Order("planks",1);
            case "sticks","chest","table" -> new Order(action,1);
            case "goal" -> new Order(prompt.toLowerCase(Locale.ROOT),1);
            case "explore" -> new Order("explore",0);
            case "gather" -> new Order("logs",Integer.parseInt(prompt));
            default -> null;
        };
        if (task!=null) {
            String reply=begin(server,p,v,task,rawInput);
            if (trip!=null) mem.referTo(task);
            say(p,reply);
            mem.remember(rawInput,reply);
            return 1;
        }
        if (builder.active() && (action.equals("follow") || action.equals("wait"))) builder.cancel(v);
        if (trip!=null) {
            if (action.equals("follow") || action.equals("wait")) abortTrip(v);
            else if (!List.of("status","bag","scout","ask","talk").contains(action)) {
                say(p,"I'm "+trip.status()+". Say 'Kai, come back' or 'Kai, stop'.");
                return 0;
            }
        }
        String state=buildState(server,p,v);
        if (action.equals("model")) {
            String choice=switch(prompt.strip()) {
                case "lightning" -> Nim.LIGHTNING;
                case "bolt" -> Nim.BOLT;
                case "default" -> Nim.MODEL;
                default -> null;
            };
            if (choice==null) { say(p,"Try /kai model lightning or /kai model bolt."); return 0; }
            revision++;
            model=choice;
            say(p,"Selected "+model+" for this session. Ask me something in chat.");
        } else if (action.equals("talk")) {
            revision++;
            offline(p,v,rawInput,prompt);
        } else if (action.equals("scout")) {
            String reply=scoutWithSurvey(p,v,server.getTickCount());
            say(p,reply);
            mem.remember(rawInput,reply);
        } else if (action.equals("bag")) {
            var bp=backpack(server);
            String reply="Bag ("+(31-HomeChest.emptySlots(bp.storage()))+"/31): "+Wood.inventory(bp.storage())+" | Gear: "+Wood.inventory(bp.gear());
            say(p,reply);
            mem.remember(rawInput,reply);
        } else if (action.equals("status")) {
            if (trip==null && mem.pendingDelivery()!=null) say(p,mem.unfinished());
            String reply="v0.26.0 auto="+helper.active(server.getTickCount())+" wingman="+wingman.status(errand==null && following && !hold && trip==null && !independent(),server.getTickCount())+" "+state+". NIM "+(Nim.ready()?model+" (key detected)":"offline, NVIDIA_API_KEY missing")+". "+mem.control("status");
            say(p,reply);
        } else {
            revision++;
            var bp=backpack(server);

            if (action.equals("auto")) {
                wood.cancel(v);
                depositor.cancel();
                helper.start(server.getTickCount());
                following=true;
                String reply="For 60 seconds I'll follow, scout logs and pick up loose wood supplies. Say 'Kai, stop' to cancel.";
                say(p,reply);
                mem.remember(rawInput,reply);
                return 1;
            }
            if (action.equals("target")) {
                depositor.cancel();
                String reply=wood.start(p,v,bp.storage(),server.getTickCount(),false);
                say(p,reply);
                mem.remember(rawInput,reply);
                return 1;
            }
            if (action.equals("give")) {
                var transfer=trackTransfer(p,v,bp);
                String reply=Wood.give(v,bp.storage(),p,pendingDelivery);
                transfer.run();
                pendingDelivery.removeIf(item->bp.storage().countItem(item)==0);
                bp.flushIfDirty();
                say(p,reply);
                mem.remember(rawInput,reply);
                return 1;
            }
            if (action.equals("store")) {
                wood.cancel(v);
                cancelHelper();
                String reply=depositor.requestManual(p,v,atlas,server.getWorldPath(LevelResource.ROOT),
                    bp.storage(),pendingDelivery,server.getTickCount());
                say(p,reply);
                mem.remember(rawInput,reply);
                return 1;
            }
            wood.cancel(v);
            depositor.cancel();
            cancelHelper();
            following=action.equals("follow");
            if (!following) v.getNavigation().stop();
            String reply=following?"Coming with you!":"I'll wait here.";
            say(p,reply);
            mem.remember(rawInput,reply);
        }
        return 1;
    }

    private int understand(MinecraftServer server,ServerPlayer p,String prompt,String raw) {
        if (prompt.isBlank() || prompt.length()>240) { say(p,"Please use 1 to 240 characters."); return 0; }
        var v=disabled?null:find(p);
        if (v==null || !v.isAlive()) { say(p,"I'm not loaded nearby."); return 0; }
        var mem=memory(server);
        var root=server.getWorldPath(LevelResource.ROOT);
        if (forests==null) forests=new Forest.Memory(root);
        if (!Understanding.cautious(prompt) && !builder.active() && errand==null && !independent()) {
            var bp=backpack(server);
            String followUp=curiosity.tryHandleFollowUp(server,p,v,atlas,root,bp.storage(),kaiSurvey,mem,prompt,server.getTickCount());
            if (followUp!=null) {
                revision++;
                busy=false;
                bp.flushIfDirty();
                say(p,followUp);
                mem.remember(raw,followUp);
                return 1;
            }
        }
        if (!Nim.ready()) {
            languageFallback(server,p,v,raw,prompt);
            return 1;
        }
        if (busy || server.getTickCount()<nextRequest) {
            say(p,"Give me a moment to finish the previous message.");
            return 0;
        }
        String context=mem.context(buildState(server,p,v)
            +", current task="+(independent()?autonomy.status():builder.active()?builder.status():
                errand!=null?errand.status():trip!=null?trip.status():hold?"stopped":"none"));
        String requested=model;
        int ticket=++revision;
        languageTicket=ticket;
        nextRequest=server.getTickCount()+10;
        busy=true;
        java.util.concurrent.CompletableFuture.supplyAsync(()->Nim.ask(requested,context,prompt))
            .thenCompose(f->f).whenComplete((decision,error)->server.execute(()->{
                if (languageTicket!=ticket) return;
                busy=false;
                if (ticket!=revision) return;
                if (p.isRemoved() || !p.isAlive() || !v.isAlive() || v.isRemoved() || find(p)!=v) return;
                if (error!=null) {
                    say(p,Nim.failure(error));
                    languageFallback(server,p,v,raw,prompt);
                    return;
                }
                applyMeaning(server,p,v,raw,Understanding.interpret(prompt,decision));
            }));
        return 1;
    }

    private void languageFallback(MinecraftServer server,ServerPlayer p,Villager v,String raw,String prompt) {
        var local=Understanding.local(prompt);
        if (local!=null) applyMeaning(server,p,v,raw,local);
        else offline(p,v,raw,prompt);
    }

    private void applyMeaning(MinecraftServer server,ServerPlayer p,Villager v,String raw,Understanding.Result result) {
        if (result.intent()!=null) {
            var intent=result.intent();
            command(p,intent.action(),intent.prompt(),raw);
            return;
        }
        String reply=result.reply();
        if (result.order()!=null) {
            if (builder.active() || errand!=null) reply="I'm still working. Say 'Kai, stop' to change tasks.";
            else {
                if (independent()) pausePlan(p,v,"Player requested a new task.");
                reply=begin(server,p,v,result.order(),raw);
                if (trip!=null) memory(server).referTo(result.order());
            }
        }
        say(p,reply);
        memory(server).remember(raw,reply);
    }

    private String beginBuild(MinecraftServer server,ServerPlayer p,Villager v,String buildPrompt) {
        if (trip!=null || wood.job!=null || independent()) return "I'm busy. Say 'Kai, stop' before starting a build.";
        hold=false;
        revision++;
        following=false;
        cancelHelper();
        depositor.cancel();
        wood.cancel(v);
        var root=server.getWorldPath(LevelResource.ROOT);
        var kaiLevel=ChunkAnchor.levelOf(v,p);
        if (planner==null) planner=Planner.fromLevel(kaiLevel);
        if (forests==null) forests=new Forest.Memory(root);
        String reply=builder.start(p,v,backpack(server),planner,forests,kaiSurvey,doors,replanter,buildPrompt,server.getTickCount(),model);
        if (builder.active()) memory(server).note("Planning a build for " + buildPrompt);
        return reply;
    }

    private static void noteSavedLandmark(Conversation mem,String action,String name,Atlas.Spot here,String reply) {
        if (!reply.startsWith("Saved ")) return;
        String label=action.equals("sethome")?"home":name.toLowerCase(Locale.ROOT).strip();
        if (!label.isEmpty()) mem.note("Saved landmark '"+label+"' at "+here.pos().toShortString()+".");
    }
}
