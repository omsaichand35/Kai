package companion;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.nio.file.*;
import com.google.gson.JsonParser;

final class MindChecks {
    static void run() throws Exception {
        assert Speech.spoken("Do your own thing!").action().equals("independent");
        assert Speech.spoken("work independently on finding a forest").prompt().equals("finding a forest");
        assert Speech.spoken("resume your goal").action().equals("resume");
        assert Speech.spoken("stop").action().equals("stop");
        assert Speech.spoken("what's your goal?").action().equals("mind");
        Path root=Files.createTempDirectory("kai-mind");
        var saved=Conversation.open(root);
        var bag=new net.minecraft.world.SimpleContainer(12);
        var planner=Planner.forTests();
        var logs=net.minecraft.world.item.Items.OAK_LOG;
        bag.addItem(new net.minecraft.world.item.ItemStack(logs,1));
        var fetch=Order.parse("get me 64 logs");
        saved.track(fetch.delivery(bag,planner,"get me 64 logs"));
        assert saved.pendingDelivery().amount()==64;
        bag.addItem(new net.minecraft.world.item.ItemStack(logs,53));
        var reloaded=Conversation.open(root);
        assert reloaded.unfinished().contains("64");
        assert reloaded.pendingDelivery().delivery(bag,planner,"resume delivery").work().amount()==10;
        assert Speech.spoken("Finish the delivery").action().equals("resumeDelivery");
        assert Speech.spoken("Cancel delivery").action().equals("cancelDelivery");
        assert !Speech.spoken("don't finish the delivery").action().equals("resumeDelivery");
        assert Conversation.transferred(54,40,2,16)==14;
        assert Conversation.transferred(54,40,2,2)==0;
        assert Conversation.transferred(54,54,2,16)==0;
        bag.removeItem(0,14);
        reloaded.handedOver(14);
        reloaded=Conversation.open(root);
        assert reloaded.pendingDelivery().amount()==50;
        assert reloaded.pendingDelivery().delivery(bag,planner,"resume delivery").work().amount()==10;
        var activeDelivery=reloaded.pendingDelivery().delivery(bag,planner,"resume delivery");
        var manifest=new HashMap<net.minecraft.world.item.Item,Integer>();
        assert activeDelivery.refreshLogs(bag,manifest)==40;
        bag.addItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BIRCH_LOG,7));
        assert activeDelivery.refreshLogs(bag,manifest)==47;
        bag.addItem(new net.minecraft.world.item.ItemStack(logs,9));
        assert activeDelivery.refreshLogs(bag,manifest)==50;
        assert Forest.deliver(bag,manifest,stack->stack.setCount(0))==50;
        assert bag.countItem(logs)+bag.countItem(net.minecraft.world.item.Items.BIRCH_LOG)==6;
        reloaded.handedOver(50);
        assert Conversation.open(root).pendingDelivery()==null;
        reloaded.track(new Order("planks",4).delivery(bag,planner,"get me 4 planks"));
        reloaded.handedOver(3);
        assert Conversation.open(root).pendingDelivery().delivery(bag,planner,"resume delivery").total()==1;
        reloaded.cancelDelivery();
        assert Conversation.open(root).pendingDelivery()==null;
        reloaded.track(fetch.delivery(bag,planner,"get me 64 logs"));
        reloaded.control("clear");
        assert Conversation.open(root).pendingDelivery()==null;
        reloaded.control("off");
        reloaded.track(fetch.delivery(bag,planner,"get me 64 logs"));
        assert Conversation.open(root).pendingDelivery()==null;
        assert !Conversation.validDelivery(new Order("logs",65));
        assert !Conversation.validDelivery(new Order("block",1,"/stop"));
        assert !Conversation.validDelivery(new Order("craft",1,"minecraft:bedrock"));
        assert !Conversation.validDelivery(new Order("explore",1));
        System.out.println("Interrupted wood order, reload, manual transfer, partial delivery, cancel and memory controls passed");
        Mind m=new Mind(root);
        assert !m.active;
        m.start("explore near home",10);
        var options=new HashMap<>(Map.of("WALK_N","north","WALK_E","east","END","end"));
        var payload=JsonParser.parseString(Nim.payload(Nim.LIGHTNING,Mind.INSTRUCTIONS+m.context("daylight",options))).getAsJsonObject();
        assert payload.toString().contains("daylight") && payload.toString().contains("explore near home");
        int token=m.issue(10);
        assert !m.ready(900);
        String first="{\"goal\":\"Look for a forest\",\"skill\":\"WALK_N\"}";
        var plan=Mind.decode(Nim.answer(Checks.envelope(first)),options.keySet());
        m.accept(token,plan);
        m.result(false,"No walkable path north",30);
        assert !m.ready(409) && m.ready(410);
        m.excludeFailed(options);
        assert !options.containsKey("WALK_N");
        assert m.context("night",options).contains("No walkable path north");
        for (var bad:List.of(first,"{}","{\"goal\":\"oops\",\"skill\":\"BREAK\"}",
                "{\"goal\":\"/op\",\"skill\":\"WALK_E\"}",
                "{\"goal\":\"ok\",\"skill\":\"WALK_E\",\"command\":\"run\"}")) {
            try { Mind.decode(bad,options.keySet()); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {}
        }
        m.accept(m.issue(410),Mind.decode(first.replace("WALK_N","WALK_E"),options.keySet()));
        var restored=new Mind(root);
        assert !restored.active && restored.goal.equals("Look for a forest");
        assert restored.history.getLast().evidence().contains("World closed");
        restored.start("",0);
        int stale=restored.issue(0);
        restored.pause("stop");
        assert !restored.current(stale);
        try { restored.accept(stale,plan); throw new AssertionError(); } catch(IllegalStateException expected) {}
        restored.start("",0);
        assert restored.goal.equals("Look for a forest");
        for(int i=0;i<Mind.BUDGET;i++) {
            restored.accept(restored.issue(i*400),plan);
            restored.result(true,"Reached waypoint",i*400+10);
        }
        assert !restored.active && !restored.ready(10000) && restored.history.size()==6;
        restored.clear();
        assert new Mind(root).goal.isEmpty();
        assert Speech.spoken("play your own game").equals(new Speech.Intent("independent",""));
        assert Speech.spoken("follow my goal gather 8 iron").equals(new Speech.Intent("independent","gather 8 iron"));
        assert Speech.spoken("follow my goal").action().equals("resume");
        assert Speech.spoken("follow me").action().equals("follow");
        var gate=new DecisionLoop.Gate();
        assert gate.claim(15) && !gate.claim(16) && !gate.claim(60014) && gate.claim(60015);
        var a=new Autonomy(root);
        a.playerMind.start("find iron",0);
        a.playerMind.pause("player follow");
        var life=a.life;
        life.continuous=true;
        life.start(DecisionLoop.FREE,0);
        String proposals="""
            {"options":[{"skill":"WALK_N","goal":"Explore north","question":"Explore the forest?"},
            {"skill":"MINE_IRON","goal":"mine 6 iron ore","question":"Mine exposed iron?"},
            {"skill":"OP","goal":"invalid","question":"unavailable?"}]}
            """;
        var allowed=Set.of("WALK_N","MINE_IRON");
        for(int i=0;i<42;i++) {
            int now=i*1200;
            int t=life.issue(now);
            var result=DecisionLoop.run("daylight, hungry, pickaxe",allowed,
                prompt->{assert prompt.contains("pickaxe");return java.util.concurrent.CompletableFuture.completedFuture(proposals);},
                new DecisionLoop.Selector(body->{
                    var request=JsonParser.parseString(body).getAsJsonObject();
                    assert request.get("model").getAsString().equals(DecisionLoop.MODEL);
                    var criteria=request.getAsJsonObject("questions").getAsJsonObject("next_action").getAsJsonObject("criteria");
                    assert criteria.size()==2 && criteria.get("action_1").getAsString().contains("Mine exposed iron?");
                    return java.util.concurrent.CompletableFuture.completedFuture("{\"answers\":{\"next_action\":{\"choice\":\"action_1\"}}}");
                },body->{throw new AssertionError();},()->0),()->false).join();
            assert result.plan().skill().equals("MINE_IRON") && result.source().equals("Decision 8B");
            life.accept(t,result.plan());
            assert !life.ready(now+1800);
            life.result(true,"six ore collected",now+50);
            assert life.status().contains("six ore collected") && !life.status().contains("Mine exposed iron?");
            assert !life.ready(now+1199) && life.ready(now+1200);
        }
        assert life.history.size()==6 && life.active;
        life.pause("follow");
        assert new Autonomy(root).playerMind.direction.equals("find iron");
        var clock=new java.util.concurrent.atomic.AtomicLong();
        var attempts=new java.util.concurrent.atomic.AtomicInteger();
        var votes=new java.util.concurrent.atomic.AtomicInteger();
        DecisionLoop.Call main=q->CompletableFuture.completedFuture(proposals);
        var selector=new DecisionLoop.Selector(body->{
            if(attempts.incrementAndGet()==1)
                return CompletableFuture.failedFuture(new IllegalStateException("Decision service degraded"));
            return CompletableFuture.completedFuture("{\"answers\":{\"next_action\":{\"choice\":\"action_0\"}}}");
        },body->{
            votes.incrementAndGet();
            var req=JsonParser.parseString(body).getAsJsonObject();
            assert req.get("model").getAsString().equals(Nim.BOLT);
            var prompt=req.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString();
            assert prompt.contains("storm") && prompt.contains("Mine exposed iron?") && prompt.contains("action_1");
            return CompletableFuture.completedFuture("{\"choices\":[{\"message\":{\"content\":\"action_1\"}}]}");
        },clock::get);
        for(long time:new long[]{0,299999}) {
            clock.set(time);
            var result=DecisionLoop.run("storm",allowed,main,selector,()->false).join();
            assert result.plan().skill().equals("MINE_IRON") && result.source().equals("Bolt E4B");
        }
        assert attempts.get()==1 && votes.get()==2;
        clock.set(300000);
        assert DecisionLoop.run("storm",allowed,main,selector,()->false).join().source().equals("Decision 8B");
        assert attempts.get()==2 && votes.get()==2;
        var invalid=new DecisionLoop.Selector(body->CompletableFuture.completedFuture("{}"),
            body->CompletableFuture.completedFuture("{\"choices\":[{\"message\":{\"content\":\"action_99\"}}]}"),clock::get);
        var fallback=DecisionLoop.run("storm",allowed,main,invalid,()->false).join();
        assert fallback.plan().skill().equals("WALK_N") && fallback.source().equals("main model fallback");
        var late=new CompletableFuture<String>();
        var interrupted=new java.util.concurrent.atomic.AtomicBoolean();
        var waiting=new DecisionLoop.Selector(body->late,body->{throw new AssertionError();},clock::get);
        var active=DecisionLoop.run("day",allowed,main,waiting,interrupted::get);
        interrupted.set(true);
        late.completeExceptionally(new IllegalStateException());
        assert active.isCompletedExceptionally();
        System.out.println("Bolt failover, cooldown, recovery, invalid choice and interruption passed");
        var firstReply=new java.util.concurrent.CompletableFuture<String>();
        var stopped=new java.util.concurrent.atomic.AtomicBoolean(false);
        var pending=DecisionLoop.run("day",allowed,q->firstReply,selector,stopped::get);
        stopped.set(true);
        firstReply.complete(proposals);
        assert pending.isCompletedExceptionally();
        System.out.println("42 two-model cycles, one-minute gate, interruption, fallback and separate goal memory passed");
        System.out.println("NIM planning, feedback, changed route, interrupted reload, cancellation and call cap passed");
    }
}

