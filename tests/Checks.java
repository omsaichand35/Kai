package companion;
import com.google.gson.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.*;
import net.minecraft.world.item.*;
import net.minecraft.world.SimpleContainer;
public class Checks {
    static String envelope(String answer) {
        return new Gson().toJson(Map.of("choices", List.of(Map.of("message",Map.of("content",answer)))));
    }
    private static void testPlantHarvest() {
        var world=net.minecraft.world.level.EmptyBlockGetter.INSTANCE;
        var cane=Blocks.SUGAR_CANE.defaultBlockState();
        var pos=new BlockPos(0,64,0);
        var eye=new net.minecraft.world.phys.Vec3(-2,64.5,0.5);
        var center=net.minecraft.world.phys.Vec3.atCenterOf(pos);
        assert cane.getCollisionShape(world,pos).isEmpty();
        var plant=cane.getShape(world,pos).clip(eye,center,pos);
        assert plant!=null;
        var miss=net.minecraft.world.phys.BlockHitResult.miss(center,net.minecraft.core.Direction.WEST,pos);
        var barrier=Blocks.STONE.defaultBlockState().getCollisionShape(world,pos.west()).clip(eye,center,pos.west());
        assert barrier!=null;
        assert Wood.harvestHit(pos,miss,()->plant)==plant;
        assert Wood.harvestHit(pos,barrier,()->{throw new AssertionError();})==barrier;
        assert Wood.harvestHit(pos,miss,()->barrier)==miss;
        assert Wood.harvestHit(pos,miss,()->miss)==miss;
        System.out.println("Sugar cane outline, blocked line of sight and unrelated hits passed");
    }
    private static void testOrders() {
        assert Order.parse("Kai, could you please go get me some wood?").amount()==4;
        assert Order.parse("Go and chop down two logs").amount()==2;
        assert Order.parse("I need wood").product().equals("logs");
        assert Order.parse("can u go and collect some wood for me pls").amount()==4;
        assert Order.parse("I want you to bring 3 logs and come back").amount()==3;
        assert Order.promisesWood("I'll gather wood for you!");
        assert !Order.promisesWood("We have a lot of wood.");
        assert Order.parse("Please make me a crafting table").product().equals("table");
        assert Order.parse("bring me 16 logs").amount()==16;
        assert Order.parse("pls get me some wood.").equals(new Order("logs",4));
        assert Order.parse("Pls get me 10 blocks of wood.").equals(new Order("logs",10));
        assert Order.parse("get me some coal").equals(new Order("block",4,"coal"));
        assert Order.parse("get me 10 blocks of dirt").equals(new Order("block",10,"dirt"));
        assert Order.parse("mine 12 iron ore please").equals(new Order("block",12,"iron ore"));
        assert Order.parse("collect 6 sand").equals(new Order("block",6,"sand"));
        assert Order.parse("get me 3 oak logs").equals(new Order("block",3,"oak logs"));
        assert Order.parse("get me some bedrock")==null;
        assert Order.parse("get me some water")==null;
        assert Order.promisesAction("I'm on it! Chopping trees for wood.");
        assert Order.promisesAction("On it! Heading to the caves to find coal.");
        assert Order.authorizes("Pls get me 10 blocks of wood",Nim.Action.WOOD);
        assert Order.parse("make me a wooden pickaxe").equals(new Order("craft",1,"minecraft:wooden_pickaxe"));
        assert Order.parse("get me a wooden pickaxe").equals(new Order("craft",1,"minecraft:wooden_pickaxe"));
        assert Order.parse("craft a stone pickaxe").equals(new Order("craft",1,"minecraft:stone_pickaxe"));
        assert Order.parse("make me an iron pickaxe").equals(new Order("craft",1,"minecraft:iron_pickaxe"));
        assert Order.parse("make 4 torches").equals(new Order("craft",4,"minecraft:torch"));
        assert Order.parse("smelt 4 glass").equals(new Order("craft",4,"minecraft:glass"));
        assert Order.parse("make me 2 crafting tables").equals(new Order("craft",2,"minecraft:crafting_table"));
        assert Order.parse("make me a story")==null;
        assert Order.authorizes("bro go collect wood for our base",Nim.Action.WOOD);
        for (var text:List.of("Don't collect wood","how do I gather wood?", "bring me 80 logs","bring me food","go get wood without cutting trees")) {
            assert !Order.authorizes(text,Nim.Action.WOOD);
            assert Order.parse(text)==null;
        }
        for (var name:List.of("planks","chest","table","sticks")) {
            var order=new Order(name,1);
            var bag=new SimpleContainer(6);
            var manifest=new HashMap<Item,Integer>();
            int n=order.needed(bag);
            assert n==(name.equals("chest")?2:1);
            assert !order.prepare(bag,manifest);
            bag.addItem(new ItemStack(Items.BIRCH_LOG,n));
            manifest.put(Items.BIRCH_LOG,n);
            assert order.needed(bag)==0 && order.prepare(bag,manifest);
            assert !manifest.containsKey(Items.BIRCH_LOG);
            int count=name.equals("planks") || name.equals("sticks")?4:1;
            assert Forest.deliver(bag,manifest,s->s.setCount(0))==count;
            assert bag.countItem(Items.BIRCH_PLANKS)==(name.equals("sticks")?2:0);
        }
        var mixed=new SimpleContainer(3);
        mixed.addItem(new ItemStack(Items.OAK_PLANKS,4));
        assert new Order("chest",1).needed(mixed)==1;
        assert new Order("table",1).needed(mixed)==0;
        var approach=new Expedition.Approach();
        var trunk=new BlockPos(0,64,0);
        assert !approach.stalled(trunk,new BlockPos(8,64,0),10,100);
        assert !approach.stalled(trunk,new BlockPos(5,64,0),90,100);
        assert !approach.stalled(trunk,new BlockPos(-5,64,0),140,100);
        assert approach.stalled(trunk,new BlockPos(0,64,6),190,100);
        assert !approach.stalled(trunk.above(),new BlockPos(0,64,6),200,100);
        approach.reset();
        assert !approach.stalled(trunk.above(),new BlockPos(0,64,6),400,100);
        System.out.println("Navigation progress, circling, target changes and retry reset passed");
        checkDeliveries();
        checkJudgment();
        System.out.println("Hands-free requests, missing supplies, crafting and delivery tests passed");
    }
    private static void checkJudgment() {
        var planner=Planner.forTests();
        var bag=new SimpleContainer(12);
        var gear=new SimpleContainer(5);
        assert Autonomy.measurableGoal("gather 12 logs").amount()==12;
        assert Autonomy.measurableGoal("craft 1 iron pickaxe").amount()==1;
        assert Autonomy.measurableGoal("mine 5 fresh logs")==null;
        assert Autonomy.measurableGoal("explore near home")==null;
        var iron=Order.parse("mine 6 iron ore");
        bag.addItem(new ItemStack(Items.RAW_IRON,2));
        int initial=Autonomy.countTarget(iron,bag,gear,planner);
        assert initial==2;
        bag.addItem(new ItemStack(Items.DIRT,40));
        assert !Autonomy.verify(iron,initial,Autonomy.countTarget(iron,bag,gear,planner)).success();
        bag.addItem(new ItemStack(Items.RAW_IRON,4));
        var partial=Autonomy.verify(iron,initial,Autonomy.countTarget(iron,bag,gear,planner));
        assert !partial.success() && partial.evidence().contains("short 2");
        bag.addItem(new ItemStack(Items.RAW_IRON,2));
        assert Autonomy.verify(iron,initial,Autonomy.countTarget(iron,bag,gear,planner)).success();
        bag.addItem(new ItemStack(Items.TORCH,12));
        bag.addItem(new ItemStack(Items.COAL));
        bag.addItem(new ItemStack(Items.STICK));
        var torches=Autonomy.buildOrderForSkill("STOCK_TORCHES",bag,"","");
        assert torches.amount()==16 && !Autonomy.verify(torches,12,12).success();
        var plan=planner.solve(bag,Items.TORCH,torches.amount());
        assert plan.gatherTasks().isEmpty() && plan.steps().size()==1;
        assert Planner.executeStep(bag,plan.steps().getFirst(),false,false);
        assert Autonomy.verify(torches,12,Autonomy.countTarget(torches,bag,gear,planner)).success();
        gear.setItem(4,new ItemStack(Items.SHIELD));
        assert Autonomy.countTarget(Order.parse("craft 1 shield"),bag,gear,planner)==1;
        var options=DecisionLoop.parse("""
            {"options":[{"question":"Need torches?","goal":"craft 16 torches","skill":"CRAFT_GOAL"},
                {"question":"Gather coal?","goal":"mine 6 coal ore","skill":"MINE_GOAL"}]}
            """,Set.of("CRAFT_GOAL","MINE_GOAL"));
        var stale=new DecisionLoop.Pick(options.getFirst().plan(),"Need torches?","Decision 8B",options);
        var updated=stale.reconsider(o->Autonomy.useful(o,bag,gear,planner,DecisionLoop.FREE,true));
        assert updated!=null && updated.plan().skill().equals("MINE_GOAL");
        assert stale.reconsider(o->false)==null;
        assert !Autonomy.useful(new Mind.Plan("mine 5 oak planks","MINE_GOAL"),bag,gear,planner,DecisionLoop.FREE,true);
        for(var b:List.of(Blocks.FARMLAND,Blocks.WHEAT,Blocks.REDSTONE_WIRE,Blocks.CRAFTING_TABLE,
                Blocks.OAK_PLANKS,Blocks.TORCH,Blocks.GLASS,Blocks.OAK_STAIRS,Blocks.WHITE_BED))
            assert Miner.protectedStructure(b.defaultBlockState()):b;
        assert !Miner.protectedStructure(Blocks.STONE.defaultBlockState());
        assert Expedition.afterProgress(6000,0,5900)==8300;
        assert Expedition.afterProgress(6000,0,10)==6000;
        assert Expedition.afterProgress(6000,0,23900)==24000;
        System.out.println("Verified target counts, changed plans, torch stock, equipment, base protection and progress deadlines passed");
    }

    private static void checkDeliveries() {
        var planner=Planner.forTests();
        var bag=new SimpleContainer(36);
        bag.addItem(new ItemStack(Items.IRON_PICKAXE));
        bag.addItem(new ItemStack(Items.COAL,3));
        bag.addItem(new ItemStack(Items.OAK_LOG,2));
        bag.addItem(new ItemStack(Items.BIRCH_LOG,3));
        for(String text:List.of("get me an iron pickaxe","bring me 2 coal","get me 4 logs")) {
            var d=Order.parse(text).delivery(bag,planner,text);
            assert d.ready() : text;
            assert d.stocked()==d.total();
        }
        var logs=Order.parse("bring me 7 logs").delivery(bag,planner,"bring me 7 logs");
        assert logs.work().amount()==2 && logs.stocked()==5;
        assert Order.parse("chop 7 logs").delivery(bag,planner,"chop 7 logs").work().amount()==7;
        var coal=Order.parse("get me 5 coal").delivery(bag,planner,"get me 5 coal");
        assert coal.stocked()==3 && coal.work().product().equals("craft");
        var plan=planner.solve(bag,Order.resolveCraftItem(coal.work().blockQuery()),coal.total());
        assert plan.possible() && plan.gatherTasks().size()==1 && plan.gatherTasks().getFirst().needed()==2;
        bag.addItem(new ItemStack(Items.COAL,3));
        var cargo=new HashMap<Item,Integer>();
        assert Expedition.reconcile(bag,cargo,plan.target(),plan.targetCount())==5;
        assert Forest.deliver(bag,cargo,s->s.setCount(0))==5 && bag.countItem(Items.COAL)==1;
        bag.addItem(new ItemStack(Items.OAK_PLANKS,2));
        var boards=Order.parse("get me 5 planks");
        assert boards.needed(bag)==0 && boards.prepare(bag,cargo);
        assert Forest.deliver(bag,cargo,s->s.setCount(0))==5;
        var ingredients=new SimpleContainer(12);
        ingredients.addItem(new ItemStack(Items.COBBLESTONE,8));
        var furnace=Order.parse("get me a furnace").delivery(ingredients,planner,"get me a furnace");
        assert furnace.work().product().equals("craft") && furnace.total()==1;
        var local=planner.solve(ingredients,Order.resolveCraftItem(furnace.work().blockQuery()),1,true,false);
        assert local.possible() && local.gatherTasks().isEmpty() && local.steps().size()==1;
        assert Planner.executeStep(ingredients,local.steps().getFirst(),true,false);
        assert Order.parse("bring me a furnace").delivery(ingredients,planner,"bring me a furnace").ready();
        ingredients.addItem(new ItemStack(Items.CRAFTING_TABLE));
        ingredients.addItem(new ItemStack(Items.IRON_INGOT,3));
        ingredients.addItem(new ItemStack(Items.STICK,2));
        var pick=planner.solve(ingredients,Items.IRON_PICKAXE,1);
        assert pick.possible() && pick.gatherTasks().isEmpty();
        assert Planner.executeStep(ingredients,pick.steps().getFirst(),true,false);
        assert ingredients.countItem(Items.IRON_PICKAXE)==1;
        var mixedLogs=new SimpleContainer(10);
        mixedLogs.addItem(new ItemStack(Items.OAK_LOG));
        mixedLogs.addItem(new ItemStack(Items.BIRCH_LOG));
        var chest=planner.solve(mixedLogs,Items.CHEST,1,true,false);
        assert chest.possible() && chest.gatherTasks().isEmpty();
        for(var step:chest.steps()) assert Planner.executeStep(mixedLogs,step,true,false);
        assert mixedLogs.countItem(Items.CHEST)==1;
        mixedLogs.addItem(new ItemStack(Items.STICK));
        mixedLogs.addItem(new ItemStack(Items.SPRUCE_PLANKS));
        for(String text:List.of("get me a stick","get me one plank","get me a chest"))
            assert Order.parse(text).delivery(mixedLogs,planner,text).ready() : text;
        System.out.println("Backpack-first delivery, partial quantities, mixed wood, nearby stations and tool crafting passed");
    }


    private static void testUnderstanding() {
        var dialogue=new Speech.Dialogue();
        assert dialogue.accept("private chat",100)==null;
        assert dialogue.accept("Hey Kai, start direct chat",100).notice().contains("NVIDIA");
        assert dialogue.accept("just two more",200).prompt().equals("just two more");
        assert dialogue.accept("/say hello",210)==null;
        assert dialogue.accept("end direct chat",220).notice()!=null;
        assert dialogue.accept("private chat",221)==null;
        dialogue.accept("Kai, start direct chat",1000);
        assert dialogue.accept("private chat",301001)==null;
        assert Speech.addressed("@Kai, yo").equals("yo");
        var logs=Nim.decode(envelope("{\"action\":\"MINE\",\"target\":\"log\",\"amount\":6,\"reply\":\"Logs\"}"));
        var gathered=Understanding.interpret("Would you mind rustling up half a dozen logs?",logs);
        assert gathered.order().equals(new Order("logs",6));
        var craft=Nim.decode(envelope("{\"action\":\"CRAFT\",\"target\":\"stone_pickaxe\",\"amount\":2,\"reply\":\"Okay\"}"));
        var more=Understanding.interpret("Two more just like that",craft);
        assert more.order().amount()==2 && more.order().blockQuery().equals("minecraft:stone_pickaxe");
        var mem=new Conversation();
        mem.referTo(more.order());
        mem.remember("two more like that","Making two.");
        assert mem.context("now").contains("minecraft:stone_pickaxe");
        mem.control("clear");
        assert !mem.context("now").contains("stone_pickaxe");
        var deposit=Nim.decode(envelope("{\"action\":\"DEPOSIT\",\"target\":\"iron_ingot\",\"amount\":3,\"destination\":\"the forge\",\"reply\":\"Okay\"}"));
        var routed=Understanding.interpret("Can you stash three of those over at the forge?",deposit);
        var req=BaseTask.parse(routed.intent().prompt());
        assert req.place().equals("smithy") && req.item().equals("iron_ingot") && req.amount()==3;
        var farm=Understanding.interpret("Would you bring in the ripe wheat?",new Nim.Decision(Nim.Action.HARVEST,"Okay","north field",0));
        assert BaseTask.parse(farm.intent().prompt()).place().equals("north_field");
        var question=Understanding.interpret("Stash the ingots",new Nim.Decision(Nim.Action.DEPOSIT,"Okay","iron",0));
        assert question.intent()==null && question.order()==null && question.reply().contains("Where");
        for (String neg:List.of("Don't mine logs","What if we got some logs?","How can I get logs?","Please get 9 logs","Imagine mining logs")) {
            var blocked=Understanding.interpret(neg,logs);
            assert blocked.order()==null && blocked.intent()==null:neg;
        }
        var clarify=Understanding.interpret("That stuff there",new Nim.Decision(Nim.Action.CLARIFY,"Which item?"));
        assert clarify.reply().equals("Which item?") && clarify.order()==null;
        var chat=Understanding.interpret("just chatting",new Nim.Decision(Nim.Action.KEEP,"I'll gather wood.","logs",6));
        assert chat.intent()==null && chat.order()==null;
        assert Understanding.local("do not mine iron")==null;
        assert Understanding.local("get me four logs").order().amount()==4;
        for (String bad:List.of("{\"action\":\"DEPOSIT\",\"reply\":\"ok\",\"destination\":\"../escape\"}",
            "{\"action\":\"BUILD\",\"reply\":\"ok\",\"destination\":\"mine\"}")) {
            try { Nim.decode(envelope(bad)); throw new AssertionError(bad); } catch(IllegalArgumentException expected) {}
        }
        System.out.println("Natural language routing, simulated NIM decisions, direct chat privacy, references and clarification passed");
    }

    private static void testBaseMemory() throws Exception {
        var root=java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("build"),"team");
        var memory=Conversation.open(root);
        var need=Speech.spoken("We still need 12 more iron for your armor and an enchanting table.");
        assert need.action().equals("checklist"):need;
        String state=memory.checklist(need.prompt());
        assert state.contains("12 iron for your armor") && state.contains("1 enchanting table"):state;
        assert memory.checklist(need.prompt()).equals(state);
        for (int i=0;i<20;i++) memory.remember("hello "+i,"hi");
        memory=Conversation.open(root);
        assert memory.teamContext().contains("12 iron for your armor");
        assert memory.recap().getLast().contains("enchanting table");
        assert memory.checklist("we got 5 iron ingots").contains("7 iron for your armor");
        assert Conversation.open(root).checklist("what do we still need").contains("7 iron");
        memory.checklist("check off the enchanting table");
        assert !Conversation.open(root).teamContext().contains("enchanting table");
        assert Speech.spoken("What do we still need?").action().equals("checklist");
        assert Speech.spoken("go harvest the farm").action().equals("errand");
        assert Speech.spoken("where is the furnace room?").prompt().equals("smithy");
        assert Speech.spoken("this is the crop farm").prompt().equals("farm");
        assert Speech.spoken("go to the mine shaft").action().equals("errand");
        assert Speech.slash("put the iron in the smithy").action().equals("errand");
        assert BaseTask.parse("don't put iron in the smithy")==null;
        var request=BaseTask.parse("put the iron in the smithy");
        assert request.place().equals("smithy") && BaseTask.resolve(request.item())==Items.IRON_INGOT;
        assert BaseTask.resolve("raw iron")==Items.RAW_IRON;
        assert BaseTask.resolve("not an item")==null;
        var bag=new SimpleContainer(4);
        bag.setItem(0,new ItemStack(Items.RAW_IRON,8));
        bag.setItem(1,new ItemStack(Items.IRON_INGOT,3));
        bag.setItem(2,new ItemStack(Items.IRON_INGOT,12));
        var chest=new SimpleContainer(1);
        var selected=BaseTask.slots(bag,BaseTask.resolve(request.item()),7);
        var result=HomeChest.depositIntoContainer(bag,chest,selected);
        assert result.movedItems()==7 && chest.countItem(Items.IRON_INGOT)==7;
        assert bag.countItem(Items.RAW_IRON)==8 && bag.countItem(Items.IRON_INGOT)==8;
        var atlas=new Atlas();
        var point=new Atlas.Spot("minecraft:overworld",new BlockPos(3,64,4));
        var other=new Atlas.Spot("minecraft:overworld",new BlockPos(44,68,34));
        for (String role:List.of("smithy","farm","storage","mine")) {
            atlas.learn(root,role,point);
            assert new Atlas().loadSpot(root,role).equals(point);
            assert atlas.summary(root,other).contains(role);
            atlas.command(root,1,other,"mark",role,null);
            atlas.learn(root,role,point);
            assert new Atlas().loadSpot(root,role).equals(other);
        }
        assert atlas.loadSpot(root,"../escape")==null;
        assert atlas.clearLearned(root);
        assert !java.nio.file.Files.exists(root.resolve("kai-auto-farm.txt"));
        assert atlas.loadSpot(root,"farm").equals(other);
        assert Speech.spoken("stop").action().equals("stop");
        memory.control("clear");
        assert Conversation.open(root).teamContext().isEmpty();
        memory.checklist(need.prompt());
        memory.control("off");
        assert memory.checklist(need.prompt()).contains("off");
        assert Conversation.open(root).teamContext().isEmpty();
        System.out.println("Base names, targeted deposits, multi-item checklist, progress, reload and privacy passed");
    }

    private static void testBody() {
        var front=new net.minecraft.world.phys.Vec3(0,0,1);
        assert Body.eyeContact(front,front.scale(8));
        assert !Body.eyeContact(front,front.scale(-2));
        assert !Body.eyeContact(front,front.scale(11));
        assert !Body.eyeContact(front,new net.minecraft.world.phys.Vec3(1,0,1));
        var step=net.minecraft.world.level.gameevent.GameEvent.STEP.value();
        assert Body.earshot(step)==7;
        assert Body.earshot(net.minecraft.world.level.gameevent.GameEvent.CONTAINER_OPEN.value())==12;
        assert Body.earshot(net.minecraft.world.level.gameevent.GameEvent.EXPLODE.value())==32;
        assert Body.earshot(net.minecraft.world.level.gameevent.GameEvent.EAT.value())==0;
        int duration=Tooling.breakSteps(ItemStack.EMPTY,net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState(),2);
        assert duration==60;
        assert Tooling.breakSteps(ItemStack.EMPTY,Blocks.STONE.defaultBlockState(),1.5f)==150;
        assert Tooling.breakSteps(ItemStack.EMPTY,Blocks.DIRT.defaultBlockState(),.5f)==15;
        assert Body.stage(0,duration)==0 && Body.stage(duration-1,duration)==9;
        for (int i=1;i<duration;i++) assert Body.stage(i,duration)>=Body.stage(i-1,duration);
        var bag=new SimpleContainer(1);
        var food=new ItemStack(Items.BREAD);
        bag.setItem(0,food.copy());
        assert Survival.HealState.BITE_TICKS==32;
        assert Survival.HealState.available(bag,0,food,java.util.Map.of());
        assert !Survival.HealState.available(bag,0,food,java.util.Map.of(Items.BREAD,1));
        bag.setItem(0,new ItemStack(Items.APPLE));
        assert !Survival.HealState.available(bag,0,food,java.util.Map.of());
        System.out.println("Body gaze, event radii, mining cadence and meal reservations passed");
    }

    private static void testForest() throws Exception {
        var origin=new BlockPos(0,64,0);
        var destination=origin.offset(45,0,0);
        var route=Forest.route(origin,List.of(destination,origin.offset(90,0,0)));
        assert route.getFirst().equals(destination);
        assert new HashSet<>(route).size()==route.size();
        assert route.stream().allMatch(p->Forest.distance(origin,p)<=64);
        assert route.stream().anyMatch(p->p.getX() < -50);
        var folder=java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("build"),"forest");
        var memory=new Forest.Memory(folder);
        assert memory.remember("overworld",destination);
        memory.remember("overworld",destination.above());
        var restored=new Forest.Memory(folder);
        assert restored.nearby("overworld").equals(List.of(destination.above()));
        assert restored.nearby("nether").isEmpty();

        var cells=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        java.util.function.Function<BlockPos,net.minecraft.world.level.block.state.BlockState> read=
            pos->cells.getOrDefault(pos,Blocks.AIR.defaultBlockState());
        cells.put(origin.below(),Blocks.GRASS_BLOCK.defaultBlockState());
        for(int i=0;i<5;i++) cells.put(origin.above(i),Blocks.OAK_LOG.defaultBlockState());
        assert Forest.tree(origin,read)==null;
        for (boolean persistent:List.of(true,false)) {
            for(int x=-1;x<=1;x++) for(int z=-1;z<=1;z++)
                cells.put(origin.offset(x,5,z),Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT,persistent));
            assert (Forest.tree(origin,read)==null)==persistent;
        }
        assert Forest.tree(origin,read).height()==5;
        cells.put(origin.east(),Blocks.OAK_PLANKS.defaultBlockState());
        assert Forest.tree(origin,read)==null;
        cells.remove(origin.east());
        cells.put(origin.below(),Blocks.STONE.defaultBlockState());
        assert Forest.tree(origin,read)==null;
        var bag=new SimpleContainer(4);
        bag.addItem(new ItemStack(Items.OAK_LOG,8));
        bag.addItem(new ItemStack(Items.STICK,5));
        var cargo=new HashMap<Item,Integer>();
        cargo.put(Items.OAK_LOG,4);
        assert Forest.deliver(bag,cargo,s->{})==0;
        assert Forest.deliver(bag,cargo,s->s.shrink(1))==1;
        assert Forest.deliver(bag,cargo,s->s.setCount(0))==3;
        assert Forest.deliver(bag,cargo,s->s.setCount(0))==0;
        assert bag.countItem(Items.OAK_LOG)==4 && bag.countItem(Items.STICK)==5;
        System.out.println("Orders, bounded routes, tree filters, memory reload, partial and full delivery passed");
    }
    public static void main(String[] args) throws Exception {
        String prompt="Hello \"Kai\"";
        var payload=JsonParser.parseString(Nim.request("distance=3",prompt)).getAsJsonObject();
        assert payload.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString().endsWith(prompt);
        assert payload.getAsJsonArray("messages").size()==1;
        assert payload.get("model").getAsString().equals(Nim.MODEL);
        assert Nim.failure(new IllegalStateException("HTTP 410")).contains("unavailable");
        for (var a:Nim.Action.values()) {
            var d=Nim.decode(envelope("{\"action\":\""+a+"\",\"reply\":\"Hi!\"}"));
            assert d.action()==a && d.reply().equals("Hi!");
        }
        for (var bad:List.of("oops","{}","{\"action\":\"RUN\",\"reply\":\"ok\"}",
            "{\"action\":\"WAIT\",\"reply\":\"/op\"}","{\"action\":\"WAIT\",\"reply\":\"hi\",\"cmd\":1}",
            "{\"action\":\"MINE\",\"reply\":\"ok\",\"target\":\"iron\",\"amount\":65}",
            "{\"action\":\"CRAFT\",\"reply\":\"ok\",\"target\":\"/give\"}")) {
            try { Nim.decode(envelope(bad)); throw new AssertionError(bad); } catch(RuntimeException expected) {}
        }
        var craftDec=Nim.decode(envelope("{\"action\":\"CRAFT\",\"reply\":\"Making pickaxe!\",\"target\":\"iron_pickaxe\",\"amount\":1}"));
        assert craftDec.action()==Nim.Action.CRAFT && craftDec.target().equals("iron_pickaxe") && craftDec.amount()==1;
        var nullTargetDec=Nim.decode(envelope("{\"action\":\"FOLLOW\",\"reply\":\"Coming!\",\"target\":null,\"amount\":0}"));
        assert nullTargetDec.action()==Nim.Action.FOLLOW && nullTargetDec.target()==null && nullTargetDec.amount()==0;
        assert Nim.decode(envelope("```json\n{\"action\":\"WAIT\",\"reply\":\"Hi\"}\n```")).action()==Nim.Action.WAIT;
        assert Nim.decode(envelope("Sure!\n```json\n{\"action\":\"BUILD\",\"reply\":\"Designing fountain plaza!\",\"target\":\"fountain plaza\"}\n```")).action()==Nim.Action.BUILD;
        var designPayload=JsonParser.parseString(Nim.payload(Nim.LIGHTNING,"ctx",900)).getAsJsonObject();
        assert designPayload.get("max_tokens").getAsInt()==900;
        assert Nim.failure(new IllegalStateException("HTTP 429")).contains("quota");
        assert !Nim.failure(new RuntimeException("secret")).contains("secret");
        System.out.println("Offline NIM request and decision checks passed");
        assert Local.respond("Please follow me!").action()==Nim.Action.FOLLOW;
        assert Local.respond("find wood").action()==Nim.Action.SCOUT;
        assert Local.respond("do not follow me").action()==Nim.Action.KEEP;
        assert Local.respond("craft a chest").action()==Nim.Action.KEEP;
        var fast=JsonParser.parseString(Nim.request(Nim.LIGHTNING,"test","Hello")).getAsJsonObject();
        assert !fast.getAsJsonObject("chat_template_kwargs").get("enable_thinking").getAsBoolean();
        assert !fast.get("stream").getAsBoolean();
        assert Nim.failure(new IllegalStateException("HTTP 404")).contains("model bolt");
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
            .build(net.minecraft.data.registries.VanillaRegistries.createLookup()).forEach(c -> c.apply());
        var memory=new Conversation();
        assert memory.isEnabled();
        assert memory.context("state").equals("state");
        for(int n=0;n<10;n++) memory.remember("question"+n,"answer"+n);
        memory.note("Delivered 1 of 1 Iron Pickaxe.");
        String snapshot=memory.context("bag empty");
        assert !snapshot.contains("question0") && !snapshot.contains("question1");
        assert snapshot.indexOf("question2")>=0 && snapshot.indexOf("question2")<snapshot.indexOf("question9");
        assert snapshot.contains("Delivered 1 of 1 Iron Pickaxe.") && snapshot.endsWith("bag empty");
        var content=JsonParser.parseString(Nim.request(snapshot,"Current question")).getAsJsonObject()
            .getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString();
        assert content.contains("answer9") && content.endsWith("Player request: Current question");
        assert new Conversation().context("other").equals("other");
        memory.control("clear");
        assert memory.isEnabled() && memory.context("test").equals("test");
        memory.remember("more","yes");
        assert memory.context("test").contains("more");
        memory.control("off");
        assert !memory.isEnabled() && memory.context("test").equals("test");
        memory.remember("secret","hidden");
        assert memory.context("test").equals("test");
        memory.control("on");
        assert memory.isEnabled() && memory.context("test").equals("test");

        var memDir=java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("build"),"memory");
        var savedMem=Conversation.open(memDir);
        savedMem.remember("found diamonds yet?","Found diamond ore nearby.");
        savedMem.note("Located diamond ore nearby.");
        var reloadedMem=Conversation.open(memDir);
        assert reloadedMem.isEnabled() && reloadedMem.turnCount()==1 && reloadedMem.noteCount()==1;
        assert reloadedMem.context("now").contains("Found diamond ore nearby.");
        assert Speech.spoken("What did we do last time?").action().equals("recap");
        assert Speech.spoken("Please catch me up!").action().equals("recap");
        assert reloadedMem.recap().equals(List.of("Located diamond ore nearby."));
        assert reloadedMem.turnCount()==1 && reloadedMem.noteCount()==1;
        for (int i=0;i<9;i++) reloadedMem.note("Event "+i);
        var recap=Conversation.open(memDir);
        assert recap.recap().equals(List.of("Event 6","Event 7","Event 8"));
        recap.control("clear");
        assert recap.recap().getFirst().startsWith("No events");
        reloadedMem.control("off");
        assert Conversation.open(memDir).recap().getFirst().contains("off");
        System.out.println("Offline recap routing, reload, bounds, clear and disabled state passed");
        var reloadedOff=Conversation.open(memDir);
        assert !reloadedOff.isEnabled() && reloadedOff.turnCount()==0;
        System.out.println("Persistent default Conversation, notes, rolling window, clear and disable passed");
        assert Speech.addressed("Hey Kai, get me four logs!").equals("get me four logs!");
        assert Speech.addressed("KAI stop").equals("stop");
        for (var other:List.of("Kairos","I'm talking about Kai","hey Kai_123","hello there","/kai stop"))
            assert Speech.addressed(other)==null;
        assert Speech.spoken("Please come back!").action().equals("follow");
        assert Speech.spoken("Could you wait here?").action().equals("wait");
        assert Speech.spoken("stop").action().equals("stop");
        assert Speech.spoken("guide me home").prompt().equals("home");
        assert Speech.spoken("what are you carrying?").action().equals("bag");
        assert Speech.spoken("Can you tell me a story?").action().equals("ask");
        assert Speech.slash("goal chest").prompt().equals("CHEST");
        assert Speech.slash("gather 17").action().equals("limit");
        assert Speech.slash("memory on").prompt().equals("on");
        assert Speech.slash("mark camp").action().equals("mark");
        assert Speech.slash("ask hello").prompt().equals("hello");
        assert Speech.slash("follow me").action().equals("follow");
        assert Order.parse(Speech.spoken(Speech.addressed("Kai, get me four logs")).prompt()).amount()==4;
        var routes=new com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>();
        Kai.register(routes);
        assert routes.getRoot().getChild("kai").getChildren().size()==1;
        assert routes.getRoot().getChild("kai").getChild("message")!=null;
        System.out.println("Address detection, spoken requests, legacy shortcuts and single command tree passed");
        MindChecks.run();
        testBody();
        testBaseMemory();
        testUnderstanding();
        testForest();
        testPlantHarvest();
        var manifest = new HashMap<Item,Integer>();
        var deliveryBag = new SimpleContainer(3);
        deliveryBag.addItem(new ItemStack(Items.SUGAR_CANE,2));
        manifest.put(Items.SUGAR_CANE,3);
        assert Expedition.reconcile(deliveryBag,manifest,null,0)==2;
        assert Expedition.reconcile(deliveryBag,manifest,Items.PAPER,1)==0 && manifest.isEmpty();
        assert deliveryBag.countItem(Items.SUGAR_CANE)==2;
        deliveryBag.addItem(new ItemStack(Items.PAPER,2));
        assert Expedition.reconcile(deliveryBag,manifest,Items.PAPER,3)==2;
        assert Expedition.reconcile(deliveryBag,manifest,Items.PAPER,1)==1;
        assert manifest.size()==1 && manifest.get(Items.PAPER)==1;
        System.out.println("Interrupted crafting and partial manifest checks passed");
        testOrders();
        var atlas=new Atlas();
        var point=Atlas.Spot.parse("minecraft:overworld at 100, 64, -30");
        assert point.serialize().equals("minecraft:overworld at 100, 64, -30");
        assert point.guide(new net.minecraft.core.BlockPos(100,60,10)).equals("N 40 blocks | 4 up");
        assert point.guide(new net.minecraft.core.BlockPos(80,64,-50)).startsWith("SE ");
        assert point.guide(point.pos()).equals("Arrived");
        var temp=java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("build"),"atlas");
        assert atlas.command(temp,1,point,"mark","../test",null).startsWith("Use");
        assert atlas.command(temp,1,point,"mark","mine",null).startsWith("Saved");
        assert atlas.command(temp,1,point,"marks","",null).contains("mine");
        assert atlas.command(temp,1,point,"sethome","",null).startsWith("Saved");
        atlas.record(temp,1,point);
        var reopened=new Atlas();
        assert reopened.command(temp,1,point,"locate","",null).contains("100, 64, -30");
        assert reopened.command(temp,1,point,"home","",null).contains("100, 64, -30");
        var other=new Atlas.Spot("minecraft:the_nether",point.pos());
        assert reopened.command(temp,1,other,"guide","mine",null).startsWith("Different");
        assert reopened.command(temp,1,point,"guide","mine",null).startsWith("Compass");
        assert reopened.summary(temp,point).contains("home") && reopened.summary(temp,point).contains("mine");
        System.out.println("Atlas persistence, dimensions, landmark summary and compass tests passed");
        for (var recipe:Wood.RECIPES.entrySet()) {
            var bag=new net.minecraft.world.SimpleContainer(2);
            var log=recipe.getKey().asItem();
            var plank=recipe.getValue();
            bag.addItem(new net.minecraft.world.item.ItemStack(log,2));
            Wood.craft(bag);
            assert bag.countItem(log)==1 && bag.countItem(plank)==4;
            Wood.craft(bag);
            Wood.craft(bag);
            assert bag.countItem(log)==0 && bag.countItem(plank)==8;
            var full=new net.minecraft.world.SimpleContainer(1);
            full.addItem(new net.minecraft.world.item.ItemStack(log,2));
            Wood.craft(full);
            assert full.countItem(log)==2;
            full.removeItem(0,1);
            Wood.craft(full);
            assert full.countItem(plank)==4;
        }
        var helper=new Skills.Helper();
        helper.start(10);
        assert helper.active(1209) && !helper.active(1210);
        helper.stop();
        assert !helper.active(100);
        for (var recipe:Skills.Recipe.values()) {
            var bag=new net.minecraft.world.SimpleContainer(3);
            var oak=net.minecraft.world.item.Items.OAK_PLANKS;
            var birch=net.minecraft.world.item.Items.BIRCH_PLANKS;
            bag.addItem(new net.minecraft.world.item.ItemStack(oak,recipe.cost-1));
            Skills.craft(bag,recipe);
            assert bag.countItem(oak)==recipe.cost-1 && bag.countItem(recipe.output)==0;
            bag.addItem(new net.minecraft.world.item.ItemStack(birch));
            Skills.craft(bag,recipe);
            assert bag.countItem(oak)==0 && bag.countItem(birch)==0;
            assert bag.countItem(recipe.output)==recipe.count;
            assert Skills.material(new net.minecraft.world.item.ItemStack(recipe.output));
            var fullBag=new net.minecraft.world.SimpleContainer(1);
            fullBag.addItem(new net.minecraft.world.item.ItemStack(oak,recipe.cost+1));
            Skills.craft(fullBag,recipe);
            assert fullBag.countItem(oak)==recipe.cost+1 && fullBag.countItem(recipe.output)==0;
        }
        for (var recipe:Skills.Recipe.values()) {
            var target=new Goal(recipe,0);
            for (int logs=0;logs<=3;logs++) for(int planks=0;planks<=9;planks++) {
                var bag=new net.minecraft.world.SimpleContainer(5);
                var log=net.minecraft.world.item.Items.OAK_LOG;
                var plank=net.minecraft.world.item.Items.BIRCH_PLANKS;
                if (logs>0) bag.addItem(new net.minecraft.world.item.ItemStack(log,logs));
                if (planks>0) bag.addItem(new net.minecraft.world.item.ItemStack(plank,planks));
                var result=target.attempt(bag);
                int available=4*logs+planks;
                assert result.done()==(available>=recipe.cost);
                assert bag.countItem(recipe.output)==(result.done()?recipe.count:0);
                int left=bag.countItem(plank)+bag.countItem(net.minecraft.world.item.Items.OAK_PLANKS)+4*bag.countItem(log);
                assert left==available-(result.done()?recipe.cost:0);
            }
            var tight=new net.minecraft.world.SimpleContainer(1);
            tight.addItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG,3));
            assert !target.attempt(tight).done() && tight.getItem(0).getCount()==3;
        }
        System.out.println("120 goal inventory combinations and full-bag rollbacks passed");
        assert !Skills.material(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND));
        System.out.println("Helper timer, pickups and all three extra recipe checks passed");
        testSurveyAndQueries();
        testMultiStagePlanner();
        testUndergroundMiner();
        testSurvivalAndReplanning();
        testTactics();
        testMobCounters();
        testGeologyAndBranchMining();
        testBackpackGearHealAndHomeChest();
        testProactiveTeammateHabits();
        testCatchUpAndBoatTravel();
        testBowCombatAndLootBuddy();
        testChunkAnchorAndKaiSurvey();
        testStonePickaxeMiningFixes();
        testHomesteadFoodAndSmelting();
        testWingmanMirroringAndSurvival();
        testBodyWingmanHandoff();
        testCuriosityAndUnifiedAutonomy();
        testMobTargetingKai();
        testBaseBuilder();
        testVoxelBuild();
        testPlayerModel();
        testDirectTeleport();
        System.out.println("Minecraft inventory checks passed for "+Wood.RECIPES.size()+" wood types");
    }

    private static void testMultiStagePlanner() {
        var planner=Planner.forTests();
        // 1) Empty 8-slot villager bag -> wooden pickaxe: 3 logs -> planks -> table -> planks -> sticks -> pickaxe.
        var bag=new SimpleContainer(8);
        var woodPickPlan=planner.solve(bag,Items.WOODEN_PICKAXE,1);
        assert woodPickPlan.possible() && woodPickPlan.needsTable() && !woodPickPlan.needsFurnace();
        assert woodPickPlan.gatherTasks().size()==1 && woodPickPlan.gatherTasks().getFirst().anyLog();
        assert woodPickPlan.gatherTasks().getFirst().needed()==3;
        bag.addItem(new ItemStack(Items.BIRCH_LOG,3)); // Test non-oak forest logs work seamlessly!
        for (var step:woodPickPlan.steps()) {
            boolean hasTable=bag.countItem(Items.CRAFTING_TABLE)>0;
            assert Planner.executeStep(bag,step,hasTable,false);
        }
        assert bag.countItem(Items.WOODEN_PICKAXE)==1;
        assert bag.countItem(Items.CRAFTING_TABLE)==1;
        assert bag.countItem(Items.STICK)==2;
        assert bag.countItem(Items.BIRCH_PLANKS)==3;

        // 2) Reuse existing Crafting Table, Sticks and spare Planks -> 0 logs needed; without Planks -> 1 log needed.
        var zeroGatherPlan=planner.solve(bag,Items.WOODEN_PICKAXE,1);
        assert zeroGatherPlan.possible() && zeroGatherPlan.gatherTasks().isEmpty();
        bag.clearContent();
        bag.addItem(new ItemStack(Items.CRAFTING_TABLE,1));
        bag.addItem(new ItemStack(Items.STICK,2));
        var partialPlan=planner.solve(bag,Items.WOODEN_PICKAXE,1);
        assert partialPlan.possible();
        assert partialPlan.gatherTasks().size()==1 && partialPlan.gatherTasks().getFirst().needed()==1;

        // 3) Stone pickaxe -> empty bag must auto-craft Wooden Pickaxe first to mine cobblestone!
        var stoneBag=new SimpleContainer(8);
        var stonePlan=planner.solve(stoneBag,Items.STONE_PICKAXE,1);
        assert stonePlan.possible() && stonePlan.gatherTasks().size()==2;
        assert stonePlan.gatherTasks().get(0).needed()==3 && stonePlan.gatherTasks().get(1).needed()==3;
        assert stonePlan.steps().stream().anyMatch(s->s.output()==Items.WOODEN_PICKAXE);
        var stoneSteps=new ArrayList<>(stonePlan.steps());
        stoneBag.addItem(new ItemStack(Items.OAK_LOG,3));
        for (var it=stoneSteps.iterator();it.hasNext();) {
            var step=it.next();
            boolean hasTable=stoneBag.countItem(Items.CRAFTING_TABLE)>0;
            if (Planner.canCraftNow(stoneBag,step,hasTable,false)) {
                assert Planner.executeStep(stoneBag,step,hasTable,false);
                it.remove();
            } else break;
        }
        assert stoneBag.countItem(Items.WOODEN_PICKAXE)==1;
        assert Tooling.canHarvest(Items.WOODEN_PICKAXE,Blocks.COBBLESTONE.defaultBlockState());
        stoneBag.addItem(new ItemStack(Items.COBBLESTONE,3));
        for (var step:stoneSteps) {
            assert Planner.executeStep(stoneBag,step,stoneBag.countItem(Items.CRAFTING_TABLE)>0,false);
        }
        assert stoneBag.countItem(Items.STONE_PICKAXE)==1;

        // 4) Iron pickaxe -> auto-climbs Wooden Pickaxe -> Stone Pickaxe -> Furnace + Smelt -> Iron Pickaxe in 8 slots!
        var ironBag=new SimpleContainer(8);
        var ironPlan=planner.solve(ironBag,Items.IRON_PICKAXE,1);
        assert ironPlan.possible() && ironPlan.needsTable() && ironPlan.needsFurnace();
        assert ironPlan.gatherTasks().size()==4;
        assert ironPlan.steps().stream().anyMatch(s->s.output()==Items.WOODEN_PICKAXE);
        assert ironPlan.steps().stream().anyMatch(s->s.output()==Items.STONE_PICKAXE);
        var ironSteps=new ArrayList<>(ironPlan.steps());
        for (var task:ironPlan.gatherTasks()) {
            ironBag.addItem(new ItemStack(task.expectedDrop(),task.needed()));
            for (var it=ironSteps.iterator();it.hasNext();) {
                var step=it.next();
                boolean hasTable=ironBag.countItem(Items.CRAFTING_TABLE)>0;
                boolean hasFurnace=ironBag.countItem(Items.FURNACE)>0;
                if (Planner.canCraftNow(ironBag,step,hasTable,hasFurnace)) {
                    assert Planner.executeStep(ironBag,step,hasTable,hasFurnace);
                    it.remove();
                } else break;
            }
        }
        assert ironSteps.isEmpty() && ironBag.countItem(Items.IRON_PICKAXE)==1;

        // 5) Tooling knowledge checks: tool categories, tier gating, bag selection, and auto-tool block gather!
        assert Tooling.inspect(Blocks.DIRT.defaultBlockState()).kind()==Tooling.ToolKind.SHOVEL;
        assert Tooling.inspect(Blocks.OAK_LOG.defaultBlockState()).kind()==Tooling.ToolKind.AXE;
        assert Tooling.inspect(Blocks.STONE.defaultBlockState()).minTier()==1;
        assert Tooling.inspect(Blocks.IRON_ORE.defaultBlockState()).minTier()==2;
        assert Tooling.inspect(Blocks.DIAMOND_ORE.defaultBlockState()).minTier()==3;
        assert Tooling.inspect(Blocks.OBSIDIAN.defaultBlockState()).minTier()==4;
        assert !Tooling.canHarvest(Items.AIR,Blocks.STONE.defaultBlockState());
        assert Tooling.canHarvest(Items.WOODEN_PICKAXE,Blocks.COAL_ORE.defaultBlockState());
        assert !Tooling.canHarvest(Items.WOODEN_PICKAXE,Blocks.IRON_ORE.defaultBlockState());
        assert Tooling.canHarvest(Items.STONE_PICKAXE,Blocks.IRON_ORE.defaultBlockState());
        assert !Tooling.canHarvest(Items.STONE_PICKAXE,Blocks.DIAMOND_ORE.defaultBlockState());
        assert Tooling.canHarvest(Items.IRON_PICKAXE,Blocks.DIAMOND_ORE.defaultBlockState());
        assert !Tooling.canHarvest(Items.IRON_PICKAXE,Blocks.OBSIDIAN.defaultBlockState());
        assert Tooling.canHarvest(Items.DIAMOND_PICKAXE,Blocks.OBSIDIAN.defaultBlockState());

        var toolBag=new SimpleContainer(8);
        toolBag.setItem(0,new ItemStack(Items.IRON_PICKAXE));
        toolBag.setItem(1,new ItemStack(Items.WOODEN_AXE));
        toolBag.setItem(2,new ItemStack(Items.STONE_SHOVEL));
        assert Tooling.bestSlot(toolBag,Blocks.OAK_LOG.defaultBlockState())==1;
        assert Tooling.bestSlot(toolBag,Blocks.DIRT.defaultBlockState())==2;
        assert Tooling.bestSlot(toolBag,Blocks.DIAMOND_ORE.defaultBlockState())==0;
        var pickOnly=new SimpleContainer(4);
        pickOnly.setItem(0,new ItemStack(Items.IRON_PICKAXE));
        assert Tooling.bestSlot(pickOnly,Blocks.OAK_LOG.defaultBlockState())==-1;

        var autoIronMine=planner.solveForBlockGather(new SimpleContainer(8),"iron ore",Set.of(Blocks.IRON_ORE),4);
        assert autoIronMine!=null && autoIronMine.possible() && autoIronMine.target()==null;
        assert autoIronMine.steps().stream().anyMatch(s->s.output()==Items.STONE_PICKAXE);
        assert autoIronMine.gatherTasks().getLast().blocks().equals(Set.of(Blocks.IRON_ORE));
        assert planner.solveForBlockGather(toolBag,"iron ore",Set.of(Blocks.IRON_ORE),4)==null;

        assert Speech.spoken("what tool mines diamond ore?").equals(new Speech.Intent("tool","diamond ore"));
        assert Speech.slash("tool obsidian").equals(new Speech.Intent("tool","obsidian"));
        assert Tooling.describe(Blocks.IRON_ORE).contains("Stone Pickaxe");

        // 5) Specific-wood recipe (oak_door) must require Blocks.OAK_LOG specifically (anyLog=false).
        planner.addRule(new Planner.RecipeRule(Items.OAK_DOOR,3,Planner.Station.CRAFTING_TABLE,
            List.of(new Planner.IngredientGroup(6,Set.of(Items.OAK_PLANKS)))));
        var doorPlan=planner.solve(new SimpleContainer(8),Items.OAK_DOOR,3);
        assert doorPlan.possible() && doorPlan.gatherTasks().size()==1;
        assert !doorPlan.gatherTasks().getFirst().anyLog();
        assert doorPlan.gatherTasks().getFirst().blocks().equals(Set.of(Blocks.OAK_LOG));

        // 6) Unified NIM <-> Order <-> Planner routing & conversational safety checks.
        var nimIronCraft=new Nim.Decision(Nim.Action.CRAFT,"On it!","iron pick",1);
        var ironCraftOrder=Order.fromNim(nimIronCraft);
        assert ironCraftOrder!=null && ironCraftOrder.equals(new Order("craft",1,"minecraft:iron_pickaxe"));
        assert Order.allowNimDecision("my pickaxe broke, can you make an iron pick?",nimIronCraft);
        var nimBlockMine=new Nim.Decision(Nim.Action.MINE,"Mining iron!","iron ore",6);
        var ironMineOrder=Order.fromNim(nimBlockMine);
        assert ironMineOrder!=null && ironMineOrder.equals(new Order("block",6,"iron ore"));
        assert Order.allowNimDecision("go mine 6 of those",nimBlockMine);
        assert Order.allowNimDecision("I don't have a pick, make me a stone pick",new Nim.Decision(Nim.Action.CRAFT,"Sure","stone_pickaxe",1));
        assert !Order.allowNimDecision("Don't mine diamond ore",new Nim.Decision(Nim.Action.MINE,"ok","diamond ore",2));
        assert !Order.allowNimDecision("How do I craft a stone pickaxe?",new Nim.Decision(Nim.Action.CRAFT,"ok","stone_pickaxe",1));
        assert !Order.allowNimDecision("bring me 80 logs",new Nim.Decision(Nim.Action.WOOD,"ok",null,80));
        assert Order.fromNim(new Nim.Decision(Nim.Action.CRAFT,"ok","torches",8)).equals(new Order("craft",8,"minecraft:torch"));
        assert Order.fromNim(new Nim.Decision(Nim.Action.MINE,"ok","wood",6)).equals(new Order("logs",6));
        assert Speech.spoken("can you find iron ore for me?").equals(new Speech.Intent("find","iron ore"));
        assert Speech.spoken("find out why it is dark").action().equals("ask");
        assert BlockQuery.parse("oak tree").matches(Blocks.OAK_LOG);
        assert BlockQuery.parse("birch wood").matches(Blocks.BIRCH_LOG);
        System.out.println("Multi-stage planner (wooden/stone/iron pickaxe, furnace smelting, 8-slot execution) passed");
    }

    private static void testSurveyAndQueries() {
        var dirt=BlockQuery.parse("dirt");
        assert !dirt.isEmpty() && dirt.matches(Blocks.DIRT) && !dirt.matches(Blocks.STONE);
        var wood=BlockQuery.parse("wood");
        assert !wood.isEmpty() && wood.matches(Blocks.OAK_LOG) && wood.matches(Blocks.PALE_OAK_LOG) && !wood.matches(Blocks.OAK_PLANKS);
        var oak=BlockQuery.parse("oak log");
        assert oak.matches(Blocks.OAK_LOG) && !oak.matches(Blocks.BIRCH_LOG);
        var iron=BlockQuery.parse("exposed iron ore");
        assert iron.exposedOnly && iron.matches(Blocks.IRON_ORE) && iron.matches(Blocks.DEEPSLATE_IRON_ORE);
        var diamond=BlockQuery.parse("diamonds");
        assert diamond.matches(Blocks.DIAMOND_ORE) && diamond.matches(Blocks.DEEPSLATE_DIAMOND_ORE);
        assert BlockQuery.parse("crafting table").matches(Blocks.CRAFTING_TABLE);
        assert BlockQuery.parse("nonexistent_imaginary_xyz_block").isEmpty();

        assert Speech.spoken("find dirt").action().equals("find");
        assert Speech.spoken("find dirt").prompt().equals("dirt");
        assert Speech.spoken("where is diamond ore?").equals(new Speech.Intent("find","diamond ore"));
        assert Speech.spoken("search for some oak logs nearby").equals(new Speech.Intent("find","oak logs"));
        assert Speech.spoken("scan chunks").action().equals("scan");
        assert Speech.slash("find iron ore").equals(new Speech.Intent("find","iron ore"));
        assert Speech.slash("scan").action().equals("scan");
        assert Speech.spoken("find a tree").action().equals("explore");
        assert Speech.spoken("where is home").action().equals("home");

        var worldBlocks=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        var loadedChunks=new HashSet<net.minecraft.world.level.ChunkPos>();
        for (int cx=-17;cx<=17;cx++) for (int cz=-17;cz<=17;cz++) {
            loadedChunks.add(new net.minecraft.world.level.ChunkPos(cx,cz));
        }
        // Buried 2-block iron vein near (20, 40, 20): encased in stone on all 6 sides.
        for (int x=19;x<=21;x++) for (int y=39;y<=41;y++) for (int z=19;z<=22;z++)
            worldBlocks.put(new BlockPos(x,y,z),Blocks.STONE.defaultBlockState());
        worldBlocks.put(new BlockPos(20,40,20),Blocks.IRON_ORE.defaultBlockState());
        worldBlocks.put(new BlockPos(20,40,21),Blocks.IRON_ORE.defaultBlockState());
        // Exposed 3-block deepslate iron vein at (68, 20, 0) (air adjacent).
        worldBlocks.put(new BlockPos(68,20,0),Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
        worldBlocks.put(new BlockPos(69,20,0),Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
        worldBlocks.put(new BlockPos(69,21,0),Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
        // Distant chest at chunk (15, 15) -> ~340 blocks away, still inside 16-chunk Chebyshev radius!
        worldBlocks.put(new BlockPos(245,64,245),Blocks.CHEST.defaultBlockState());
        // Out-of-bounds chest at chunk (17, 17) -> must NOT be scanned beyond 16 chunks.
        worldBlocks.put(new BlockPos(275,64,275),Blocks.CHEST.defaultBlockState());
        // Large connected dirt layer (> 64 blocks) in chunk (1, 0) and a separate dirt patch in chunk (-2, 0).
        for (int x=16;x<=25;x++) for (int z=0;z<=9;z++)
            worldBlocks.put(new BlockPos(x,63,z),Blocks.DIRT.defaultBlockState());
        worldBlocks.put(new BlockPos(-25,63,0),Blocks.DIRT.defaultBlockState());
        // Natural oak tree 12 chunks away at (-180, 64, 30) plus an artificial decorative log at (18, 64, 18).
        var treeRoot=new BlockPos(-180,64,30);
        worldBlocks.put(treeRoot.below(),Blocks.GRASS_BLOCK.defaultBlockState());
        for (int y=0;y<5;y++) worldBlocks.put(treeRoot.above(y),Blocks.OAK_LOG.defaultBlockState());
        for (int x=-1;x<=1;x++) for (int z=-1;z<=1;z++)
            worldBlocks.put(treeRoot.offset(x,5,z),Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT,false));
        var deco=new BlockPos(18,64,18);
        worldBlocks.put(deco.below(),Blocks.GRASS_BLOCK.defaultBlockState());
        for (int y=0;y<4;y++) worldBlocks.put(deco.above(y),Blocks.OAK_LOG.defaultBlockState());
        worldBlocks.put(deco.east(),Blocks.OAK_PLANKS.defaultBlockState());

        // Precompute per-section sets so the synthetic reader mimics LevelChunkSection palette pruning.
        var sectionBlocks=new HashMap<net.minecraft.core.SectionPos,Set<Block>>();
        for (var e:worldBlocks.entrySet()) {
            sectionBlocks.computeIfAbsent(net.minecraft.core.SectionPos.of(e.getKey()),k->new HashSet<>())
                .add(e.getValue().getBlock());
        }

        final String[] dim={"minecraft:overworld"};
        Survey.ChunkReader reader=new Survey.ChunkReader() {
            @Override public String dimension() { return dim[0]; }
            @Override public int minSectionY() { return -4; }
            @Override public int sectionCount() { return 24; }
            @Override public boolean hasChunk(int cx,int cz) { return loadedChunks.contains(new net.minecraft.world.level.ChunkPos(cx,cz)); }
            @Override public boolean isSectionAirOnly(int cx,int cz,int sIdx) {
                return !sectionBlocks.containsKey(net.minecraft.core.SectionPos.of(cx,minSectionY()+sIdx,cz));
            }
            @Override public boolean sectionMaybeHas(int cx,int cz,int sIdx,java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState> pred) {
                var set=sectionBlocks.get(net.minecraft.core.SectionPos.of(cx,minSectionY()+sIdx,cz));
                if (set==null) return false;
                for (Block b:set) if (pred.test(b.defaultBlockState())) return true;
                return false;
            }
            @Override public void countSectionBlocks(int cx,int cz,int sIdx,Survey.BlockCounter counter) {
                int sy=minSectionY()+sIdx;
                if (isSectionAirOnly(cx,cz,sIdx)) return;
                int bx=cx<<4, by=sy<<4, bz=cz<<4;
                for (int ly=0;ly<16;ly++) for (int lz=0;lz<16;lz++) for (int lx=0;lx<16;lx++) {
                    var s=worldBlocks.get(new BlockPos(bx+lx,by+ly,bz+lz));
                    if (s!=null && !s.isAir()) counter.accept(s.getBlock(),1);
                }
            }
            @Override public net.minecraft.world.level.block.state.BlockState blockState(int cx,int cz,int sIdx,int lx,int ly,int lz) {
                return worldBlocks.getOrDefault(new BlockPos((cx<<4)+lx,((minSectionY()+sIdx)<<4)+ly,(cz<<4)+lz),Blocks.AIR.defaultBlockState());
            }
            @Override public int surfaceY(int cx,int cz,int lx,int lz) { return 64; }
        };

        var survey=new Survey();
        var origin=new BlockPos(0,64,0);
        // Incremental maintenance builds 16-chunk data and evicts outside chunks.
        survey.maintain(reader,origin,1,2000);
        assert survey.cachedChunkCount()==33*33;

        var chestRes=survey.findNearest(reader,origin,BlockQuery.parse("chest"),10,3);
        assert chestRes.matches().size()==1;
        assert chestRes.matches().getFirst().pos().equals(new BlockPos(245,64,245));
        assert chestRes.chunksPruned()>1000 && chestRes.sectionsScanned()==1;

        var allIron=survey.findNearest(reader,origin,BlockQuery.parse("iron"),10,3);
        assert allIron.matches().size()==2;
        assert allIron.matches().get(0).clusterSize()==2 && !allIron.matches().get(0).exposed();
        assert allIron.matches().get(1).clusterSize()==3 && allIron.matches().get(1).exposed();

        var exposedIron=survey.findNearest(reader,origin,BlockQuery.parse("exposed iron ore"),10,3);
        assert exposedIron.matches().size()==1;
        assert exposedIron.matches().getFirst().block()==Blocks.DEEPSLATE_IRON_ORE;

        var dirtRes=survey.findNearest(reader,origin,BlockQuery.parse("dirt"),10,3);
        assert dirtRes.matches().size()==2;
        assert dirtRes.matches().get(0).largeCluster() && dirtRes.matches().get(1).pos().equals(new BlockPos(-25,63,0));

        var trees=survey.findTrees(reader,origin,Survey.CHUNK_RADIUS,4);
        assert trees.size()==1 && trees.getFirst().root().equals(treeRoot);

        // Live modification + invalidation updates results cleanly.
        worldBlocks.remove(new BlockPos(245,64,245));
        sectionBlocks.remove(net.minecraft.core.SectionPos.of(new BlockPos(245,64,245)));
        survey.invalidate(new BlockPos(245,64,245));
        assert survey.findNearest(reader,origin,BlockQuery.parse("chest"),20,3).matches().isEmpty();

        var sum=survey.summarize(reader,origin,30);
        assert sum.indexedChunks()==33*33 && sum.totals().get(Blocks.IRON_ORE)==2;
        assert !survey.nimSummary(origin).contains("245");
        assert survey.nimSummary(origin).contains("iron=5") && survey.nimSummary(origin).contains("logs=9");
        String depthHints=survey.oreDepthHints(origin,-4);
        assert depthHints.contains("iron:Y~40") && depthHints.contains("down") && !depthHints.contains("245") && !depthHints.contains("68");

        dim[0]="minecraft:the_nether";
        survey.maintain(reader,origin,40,10);
        assert survey.cachedChunkCount()==10;
        System.out.println("16-chunk survey data, palette pruning, branch-and-bound, BFS clustering and query tests passed");
    }

    private static void testUndergroundMiner() {
        var grid=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        Miner.World world=new Miner.World() {
            @Override public net.minecraft.world.level.block.state.BlockState state(BlockPos pos) {
                if (pos.getY()<=45) return Blocks.BEDROCK.defaultBlockState();
                return grid.getOrDefault(pos,Blocks.AIR.defaultBlockState());
            }
            @Override public boolean inBounds(BlockPos pos) {
                return pos.getY()>40 && pos.getY()<320 && Math.abs(pos.getX())<64 && Math.abs(pos.getZ())<64;
            }
            @Override public boolean isSolid(BlockPos pos) {
                var s=state(pos);
                return !s.isAir() && !s.canBeReplaced() && !Miner.isFluidOrHazard(s);
            }
            @Override public boolean isReplaceable(BlockPos pos) {
                var s=state(pos);
                return s.isAir() || s.canBeReplaced();
            }
        };

        // Build solid terrain from Y=46..63 (dirt cap at Y=63, stone Y=46..62), air Y>=64.
        for (int x=-16;x<=24;x++) for (int z=-12;z<=12;z++) {
            for (int y=46;y<=62;y++) grid.put(new BlockPos(x,y,z),Blocks.STONE.defaultBlockState());
            grid.put(new BlockPos(x,63,z),Blocks.DIRT.defaultBlockState());
        }
        var retreat=new BlockPos(1,64,1);
        assert Tactics.safeFooting(world,retreat);
        assert CombatPillar.clear(world,retreat);
        assert !MobTactics.sheltered(world,retreat);
        grid.put(retreat.above(2),Blocks.STONE.defaultBlockState());
        assert MobTactics.sheltered(world,retreat);
        grid.remove(retreat.above(2));
        grid.put(retreat.above(4),Blocks.STONE.defaultBlockState());
        assert !CombatPillar.clear(world,retreat);
        grid.remove(retreat.above(4));
        assert !CombatPillar.clear(world,retreat.above());
        assert !Tactics.safeFooting(world,retreat.above());
        grid.put(retreat,Blocks.LAVA.defaultBlockState());
        assert !Tactics.safeFooting(world,retreat);
        grid.remove(retreat);
        // Buried iron ore vein at (10, 52, 0).
        var vein=new BlockPos(10,52,0);
        grid.put(vein,Blocks.IRON_ORE.defaultBlockState());
        grid.put(vein.east(),Blocks.IRON_ORE.defaultBlockState());

        // Inject a lava barrier directly in the East path at z=0, x=5..7, y=55..59!
        for (int x=5;x<=7;x++) for (int y=55;y<=59;y++) {
            grid.put(new BlockPos(x,y,0),Blocks.LAVA.defaultBlockState());
        }
        // Place a gravel column with lava at top at (-5, 58, -5) and water at (-6, 58, -6).
        grid.put(new BlockPos(-5,61,-5),Blocks.LAVA.defaultBlockState());
        grid.put(new BlockPos(-5,60,-5),Blocks.GRAVEL.defaultBlockState());
        grid.put(new BlockPos(-5,59,-5),Blocks.STONE.defaultBlockState());
        grid.put(new BlockPos(-6,59,-6),Blocks.WATER.defaultBlockState());
        grid.put(new BlockPos(-8,58,-8),Blocks.CHEST.defaultBlockState());

        // 1) Hazard safety assertions: never dig under feet, into fluids, into lava-capped gravel, or unbreakables.
        var feetPos=new BlockPos(0,64,0);
        assert Miner.checkBreakSafety(world,feetPos.below(),feetPos)==Miner.Safety.UNDER_FEET;
        assert Miner.checkBreakSafety(world,new BlockPos(4,57,0),feetPos)==Miner.Safety.FLUID_ADJACENT;
        assert Miner.checkBreakSafety(world,new BlockPos(-6,58,-6),feetPos)==Miner.Safety.FLUID_ADJACENT;
        assert Miner.checkBreakSafety(world,new BlockPos(-5,59,-5),feetPos)==Miner.Safety.GRAVEL_HAZARD;
        assert Miner.checkBreakSafety(world,new BlockPos(-8,58,-8),feetPos)==Miner.Safety.UNBREAKABLE;
        assert Miner.checkBreakSafety(world,new BlockPos(0,45,0),feetPos)==Miner.Safety.UNBREAKABLE;
        assert Miner.isSafeToBreak(world,new BlockPos(2,62,2),feetPos);

        // Lava adjacent check on exposed block vs safe ore.
        grid.put(new BlockPos(12,52,0),Blocks.LAVA.defaultBlockState());
        assert Miner.hasAdjacentLava(world,vein.east());
        assert !Miner.hasAdjacentLava(world,vein);

        // 2) Full 3D staircase descent to buried iron vein (around lava!) with 3-high headroom check.
        var here=new BlockPos(0,64,0);
        var blocked=new HashSet<BlockPos>();
        var recent=new ArrayDeque<BlockPos>();
        boolean sawStairDown=false;
        for (int iter=0;iter<90 && here.distSqr(vein)>6;iter++) {
            var step=Miner.planStep(world,here,vein,blocked,recent,true,2);
            assert step.kind()!=Miner.StepKind.BLOCKED : "Stuck at "+here+" -> "+step.note();
            if (step.kind()==Miner.StepKind.STAIR_DOWN) sawStairDown=true;
            for (BlockPos br:step.breakBlocks()) {
                assert Miner.isSafeToBreak(world,br,here);
                grid.remove(br);
            }
            if (step.placeFloorPos()!=null) {
                grid.put(step.placeFloorPos(),Blocks.COBBLESTONE.defaultBlockState());
            }
            assert !Miner.isFluidOrHazard(world.state(step.stepFeet()));
            assert Miner.isPassable(world,step.stepFeet()) && Miner.isPassable(world,step.stepFeet().above());
            assert Miner.hasSolidFloor(world,step.stepFeet().below());
            recent.addLast(here);
            while (recent.size()>10) recent.removeFirst();
            here=step.stepFeet();
        }
        assert sawStairDown && here.distSqr(vein)<=6 && here.getY()<=54;

        // 3) Climb BACK UP from underground shaft to surface origin (0, 64, 0) via staircase/pillar!
        blocked.clear();
        recent.clear();
        var startSurface=new BlockPos(0,64,0);
        for (int iter=0;iter<90 && !here.equals(startSurface);iter++) {
            var step=Miner.planStep(world,here,startSurface,blocked,recent,true,2);
            assert step.kind()!=Miner.StepKind.BLOCKED : "Return stuck at "+here;
            for (BlockPos br:step.breakBlocks()) {
                assert Miner.isSafeToBreak(world,br,here);
                grid.remove(br);
            }
            if (step.placeFloorPos()!=null) {
                grid.put(step.placeFloorPos(),Blocks.COBBLESTONE.defaultBlockState());
            }
            recent.addLast(here);
            while (recent.size()>10) recent.removeFirst();
            here=step.stepFeet();
        }
        assert here.equals(startSurface);

        // 4) Pillar-up escape test inside a 1x1 vertical shaft (walls unbreakable bedrock until Y=60, 1 stone cap overhead).
        var shaft=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        Miner.World shaftWorld=new Miner.World() {
            @Override public net.minecraft.world.level.block.state.BlockState state(BlockPos pos) {
                if (pos.getY()<=55) return Blocks.BEDROCK.defaultBlockState();
                return shaft.getOrDefault(pos,Blocks.AIR.defaultBlockState());
            }
            @Override public boolean inBounds(BlockPos pos) { return pos.getY()>=50 && pos.getY()<=70; }
            @Override public boolean isSolid(BlockPos pos) { var s=state(pos); return !s.isAir() && !Miner.isFluidOrHazard(s); }
            @Override public boolean isReplaceable(BlockPos pos) { return state(pos).isAir(); }
        };
        for (int y=56;y<=59;y++) {
            for (var d:net.minecraft.core.Direction.Plane.HORIZONTAL) {
                shaft.put(new BlockPos(0,y,0).relative(d),Blocks.BEDROCK.defaultBlockState());
            }
        }
        shaft.put(new BlockPos(0,59,0),Blocks.STONE.defaultBlockState());
        shaft.put(new BlockPos(2,60,0),Blocks.DIRT.defaultBlockState());
        shaft.put(new BlockPos(1,59,0),Blocks.STONE.defaultBlockState());
        var trapped=new BlockPos(0,56,0);
        boolean usedPillar=false;
        for (int i=0;i<10 && trapped.getY()<60;i++) {
            var st=Miner.planStep(shaftWorld,trapped,new BlockPos(2,61,0),Set.of(),List.of(),true,2);
            if (st.kind()==Miner.StepKind.PILLAR_UP) usedPillar=true;
            for (BlockPos br:st.breakBlocks()) shaft.remove(br);
            if (st.placeFloorPos()!=null) shaft.put(st.placeFloorPos(),Blocks.COBBLESTONE.defaultBlockState());
            trapped=st.stepFeet();
        }
        assert usedPillar && trapped.getY()>=60;

        // 5) Straight-below buried vein zig-zag staircase descent (never digs straight down under feet).
        var deepBelow=new BlockPos(-8,54,8);
        grid.put(deepBelow,Blocks.IRON_ORE.defaultBlockState());
        var zig=new BlockPos(-8,64,8);
        var zigRecent=new ArrayDeque<BlockPos>();
        boolean movedHorizWhileDescending=false;
        for (int iter=0;iter<40 && zig.distSqr(deepBelow)>6;iter++) {
            var st=Miner.planStep(world,zig,deepBelow,Set.of(),zigRecent,true,2);
            assert st.kind()!=Miner.StepKind.BLOCKED : "Zigzag stuck at "+zig;
            if (st.stepFeet().getY()<zig.getY() && (st.stepFeet().getX()!=zig.getX() || st.stepFeet().getZ()!=zig.getZ())) {
                movedHorizWhileDescending=true;
            }
            for (BlockPos br:st.breakBlocks()) {
                assert !br.equals(zig.below());
                grid.remove(br);
            }
            if (st.placeFloorPos()!=null) grid.put(st.placeFloorPos(),Blocks.COBBLESTONE.defaultBlockState());
            zigRecent.addLast(zig);
            while (zigRecent.size()>8) zigRecent.removeFirst();
            zig=st.stepFeet();
        }
        assert movedHorizWhileDescending && zig.distSqr(deepBelow)<=6;

        // 6) Tool gating (bare hands blocked inside solid stone) & reserved scaffold inventory protection checks.
        assert Miner.planStep(world,new BlockPos(20,56,8),vein,Set.of(),List.of(),true,0).kind()==Miner.StepKind.BLOCKED;
        var bag=new SimpleContainer(8);
        bag.setItem(0,new ItemStack(Items.IRON_PICKAXE));
        bag.setItem(1,new ItemStack(Items.COBBLESTONE,11));
        bag.setItem(2,new ItemStack(Items.DIRT,4));
        var reserved=Map.of(Items.COBBLESTONE,11);
        assert Miner.availableScaffold(bag,reserved)==4;
        assert Miner.pollScaffoldItem(bag,reserved)==Items.DIRT;
        assert Miner.consumeScaffoldItem(bag,Items.DIRT);
        assert bag.countItem(Items.COBBLESTONE)==11 && bag.countItem(Items.DIRT)==3;
        // Fill 7/8 slots -> maybeCollectScaffold preserves at least 1 free slot!
        for (int i=3;i<7;i++) bag.setItem(i,new ItemStack(Items.OAK_LOG,1));
        Miner.maybeCollectScaffold(bag,Blocks.GRANITE);
        assert bag.countItem(Items.GRANITE)==0;
        Miner.maybeCollectScaffold(bag,Blocks.STONE);
        assert bag.countItem(Items.COBBLESTONE)==12;

        System.out.println("Underground Miner (3D staircase down, Break-to-Reach safety, lava/water/gravel lookahead, pillar-up escape, reserved scaffold) passed");
    }

    private static Tactics.Move counter(MobTactics.Style kind,double distance,boolean bow,boolean snow,
            boolean clear,boolean pillar,boolean high,boolean reach,boolean cooling) {
        var c=new Tactics.Contact(distance,4,true,false,true,false,false,false,false);
        var o=new MobTactics.Options(kind,bow,snow,clear,pillar,high,reach,cooling,false);
        return MobTactics.choose(c,20,1,true,false,true,false,o);
    }

    private static void testMobCounters() throws Exception {
        int covered=0;
        for(var f:net.minecraft.world.entity.EntityType.class.getFields()) {
            if(f.getGenericType() instanceof java.lang.reflect.ParameterizedType type
                && type.getActualTypeArguments()[0] instanceof Class<?> entity
                && net.minecraft.world.entity.monster.Enemy.class.isAssignableFrom(entity)) {
                var key=(net.minecraft.world.entity.EntityType<?>)f.get(null);
                var style=MobTactics.style(key);
                assert style!=MobTactics.Style.STANDARD:f.getName();
                covered++;
                var idle=new Tactics.Contact(2,2,false,false,false,false,false,false,false);
                var o=new MobTactics.Options(style,true,true,true,true,false,true,false,false);
                assert MobTactics.choose(idle,20,1,true,false,true,false,o)==Tactics.Move.WATCH;
                for(boolean ranged:new boolean[]{true,false}) {
                    var action=counter(style,6,ranged,false,true,false,false,false,false);
                    assert action!=Tactics.Move.THROW;
                    if(!ranged) assert action!=Tactics.Move.AIM;
                    assert counter(style,6,true,true,false,false,false,false,false)!=Tactics.Move.AIM;
                }
            }
        }
        assert covered>=39;
        var golem=MobTactics.style(net.minecraft.world.entity.EntityType.IRON_GOLEM);
        assert !MobTactics.canTargetGolem(false,false,false);
        assert MobTactics.canTargetGolem(true,false,false) && MobTactics.canTargetGolem(false,false,true);
        assert counter(golem,5,true,false,true,true,false,false,false)==Tactics.Move.PILLAR;
        assert counter(golem,3,false,false,true,false,false,true,false)==Tactics.Move.RETREAT;
        assert counter(golem,3.6,false,false,true,false,true,true,false)==Tactics.Move.STRIKE;
        assert counter(golem,7,true,false,true,false,false,false,false)==Tactics.Move.AIM;
        var fire=MobTactics.style(net.minecraft.world.entity.EntityType.BLAZE);
        assert counter(fire,6,true,true,true,false,false,false,false)==Tactics.Move.THROW;
        assert counter(fire,6,true,false,true,false,false,false,false)==Tactics.Move.AIM;
        assert counter(fire,12,true,true,true,false,false,false,false)==Tactics.Move.AIM;
        assert counter(fire,12,false,true,true,false,false,false,false)==Tactics.Move.THROW;
        assert counter(fire,8,true,true,false,false,false,false,false)==Tactics.Move.SIDESTEP;
        assert counter(MobTactics.Style.MELEE_ONLY,8,true,false,true,false,false,false,false)==Tactics.Move.WATCH;
        assert counter(MobTactics.Style.SHELL,6,true,false,true,false,false,false,false)==Tactics.Move.WATCH;
        assert counter(MobTactics.Style.EVADE,9,true,false,true,false,false,false,false)==Tactics.Move.RETREAT;
        assert counter(MobTactics.Style.HEAVY,2,true,false,true,false,false,true,true)==Tactics.Move.RETREAT;
        assert counter(MobTactics.Style.FUSE,2,false,false,true,false,false,true,false)==Tactics.Move.STRIKE;
        assert counter(MobTactics.Style.FUSE,2,false,false,true,false,false,true,true)==Tactics.Move.RETREAT;
        var bag=new SimpleContainer(5);
        bag.addItem(new ItemStack(Items.COBBLESTONE,2));
        assert !CombatPillar.enough(bag,Map.of());
        bag.addItem(new ItemStack(Items.DIRT));
        assert CombatPillar.enough(bag,Map.of()) && !CombatPillar.enough(bag,Map.of(Items.DIRT,1));
        assert bag.countItem(Items.COBBLESTONE)==2;
        System.out.println("Checked "+covered+" enemy types plus golems, tower supplies, melee timing and Blaze ammo fallback");
    }

    private static void testTactics() {
        var idle=new Tactics.Contact(1,1,false,false,false,false,false,false,false);
        var distant=new Tactics.Contact(12,9,true,false,false,false,false,false,false);
        var charging=new Tactics.Contact(2,6,true,false,false,false,false,false,false);
        var archer=new Tactics.Contact(11,9,false,true,false,false,false,false,true);
        var help=new Tactics.Contact(7,2,false,true,false,true,false,false,false);
        var assist=new Tactics.Contact(6,5,false,false,false,false,true,false,false);
        var fuse=new Tactics.Contact(4,3,false,false,false,false,false,true,false);
        var watch=Tactics.Move.WATCH;
        assert !idle.active() && !distant.active() && archer.active();
        assert Tactics.decide(idle,20,1,false,true,true,true,false,true,false)==watch;
        assert Tactics.decide(distant,20,1,false,true,true,true,false,true,false)==watch;
        assert Tactics.decide(charging,20,1,false,false,false,true,false,true,false)==Tactics.Move.STRIKE;
        assert Tactics.decide(charging,6,1,false,false,false,true,false,true,false)==Tactics.Move.RETREAT;
        assert Tactics.decide(charging,12,3,false,false,false,true,false,true,false)==Tactics.Move.RETREAT;
        assert Tactics.decide(fuse,20,1,true,true,true,true,false,true,false)==Tactics.Move.RETREAT;
        assert Tactics.decide(fuse,20,1,true,true,true,false,false,true,false)==watch;
        assert Tactics.decide(archer,20,1,false,true,true,true,false,true,false)==Tactics.Move.AIM;
        assert Tactics.decide(archer,20,1,false,true,false,true,false,true,false)==Tactics.Move.SIDESTEP;
        assert Tactics.decide(help,20,1,false,false,false,true,false,true,false)==Tactics.Move.INTERCEPT;
        assert Tactics.decide(assist,20,1,false,false,false,true,false,true,false)==Tactics.Move.INTERCEPT;
        assert Tactics.decide(assist,20,1,false,false,false,true,true,true,false)==watch;
        assert Tactics.decide(help,20,1,false,false,false,true,false,true,true)==watch;
        assert help.priority(5)>charging.priority(5) && fuse.priority(5)>help.priority(5);
        assert Tactics.recent(140,80) && !Tactics.recent(141,80) && !Tactics.recent(30,80);
        System.out.println("Combat restraint, assist, threat ranking, retreat, bow lanes and pursuit limits passed");
    }

    private static void testSurvivalAndReplanning() {
        // 1) Auto-torch placement selection (floor torch vs wall torch vs hazard avoidance).
        var solidFloors=new HashSet<BlockPos>();
        var hazards=new HashSet<BlockPos>();
        Survival.LightWorld lw=new Survival.LightWorld() {
            @Override public boolean isAir(BlockPos pos) { return !solidFloors.contains(pos); }
            @Override public boolean isSolidSupport(BlockPos pos) { return solidFloors.contains(pos); }
            @Override public boolean isHazardous(BlockPos pos) { return hazards.contains(pos); }
        };
        var tunnelFeet=new BlockPos(0,40,0);
        solidFloors.add(tunnelFeet.below());
        var floorTorch=Survival.chooseTorchPlacement(lw,tunnelFeet);
        assert floorTorch!=null && floorTorch.pos().equals(tunnelFeet) && floorTorch.state().getBlock()==Blocks.TORCH;

        solidFloors.remove(tunnelFeet.below());
        solidFloors.add(tunnelFeet.above().east());
        var wallTorch=Survival.chooseTorchPlacement(lw,tunnelFeet);
        assert wallTorch!=null && wallTorch.pos().equals(tunnelFeet.above()) && wallTorch.state().getBlock()==Blocks.WALL_TORCH;

        hazards.add(tunnelFeet.above());
        assert Survival.chooseTorchPlacement(lw,tunnelFeet)==null;

        // 2) Surplus 2x2 torch crafting protects reserved coal/sticks while converting extra fuel+sticks.
        var torchBag=new SimpleContainer(8);
        torchBag.setItem(0,new ItemStack(Items.COAL,1));
        torchBag.setItem(1,new ItemStack(Items.STICK,1));
        var reservedAll=Map.of(Items.COAL,1,Items.STICK,1);
        assert !Survival.tryCraftSpareTorches(torchBag,reservedAll);
        assert torchBag.countItem(Items.TORCH)==0 && torchBag.countItem(Items.COAL)==1;

        torchBag.setItem(0,new ItemStack(Items.COAL,2));
        torchBag.setItem(1,new ItemStack(Items.STICK,2));
        assert Survival.tryCraftSpareTorches(torchBag,reservedAll);
        assert torchBag.countItem(Items.TORCH)==4 && torchBag.countItem(Items.COAL)==1 && torchBag.countItem(Items.STICK)==1;

        // 3) Weapon preference & damage math (Sword priority > Axe > Pickaxe > Hand).
        var fightBag=new SimpleContainer(8);
        fightBag.setItem(0,new ItemStack(Items.WOODEN_PICKAXE));
        fightBag.setItem(1,new ItemStack(Items.IRON_AXE));
        fightBag.setItem(2,new ItemStack(Items.IRON_SWORD));
        assert Survival.bestWeaponSlot(fightBag)==2;
        fightBag.setItem(3,new ItemStack(Items.DIAMOND_AXE));
        assert Survival.bestWeaponSlot(fightBag)==3;
        assert Survival.weaponDamage(Items.IRON_SWORD)==6.0f && Survival.weaponDamage(Items.COPPER_SWORD)==5.0f;
        assert Survival.weaponDamage(Items.AIR)==2.0f;

        // 4) Mid-trip broken-tool re-planning simulation (reuses Furnace/Table/partial ores across 8 slots!).
        var planner=Planner.forTests();
        var bag=new SimpleContainer(8);
        bag.addItem(new ItemStack(Items.CRAFTING_TABLE,1));
        bag.addItem(new ItemStack(Items.FURNACE,1));
        bag.addItem(new ItemStack(Items.RAW_IRON,2));
        bag.addItem(new ItemStack(Items.OAK_PLANKS,2));
        // Stone Pickaxe broke after mining 2 of 3 raw iron; re-solve full Iron Pickaxe goal from current bag!
        var replan=planner.solve(bag,Items.IRON_PICKAXE,1);
        assert replan.possible() && replan.steps().stream().anyMatch(s->s.output()==Items.STONE_PICKAXE);
        boolean needsOneMoreIron=replan.gatherTasks().stream()
            .anyMatch(t->t.expectedDrop()==Items.RAW_IRON && t.needed()==1);
        assert needsOneMoreIron;
        assert replan.gatherTasks().stream().noneMatch(t->t.expectedDrop()==Items.COBBLESTONE && t.needed()>3);

        var remainingSteps=new ArrayList<>(replan.steps());
        for (var task:replan.gatherTasks()) {
            bag.addItem(new ItemStack(task.expectedDrop(),task.needed()));
            for (var it=remainingSteps.iterator();it.hasNext();) {
                var step=it.next();
                boolean hasTable=bag.countItem(Items.CRAFTING_TABLE)>0;
                boolean hasFurnace=bag.countItem(Items.FURNACE)>0;
                if (Planner.canCraftNow(bag,step,hasTable,hasFurnace)) {
                    assert Planner.executeStep(bag,step,hasTable,hasFurnace);
                    it.remove();
                } else break;
            }
        }
        assert remainingSteps.isEmpty() && bag.countItem(Items.IRON_PICKAXE)==1;

        // Block-gather partial replan after breaking Stone Pickaxe with 2 of 6 iron ore left:
        var partialBag=new SimpleContainer(8);
        partialBag.addItem(new ItemStack(Items.RAW_IRON,4));
        partialBag.addItem(new ItemStack(Items.CRAFTING_TABLE,1));
        var partialReplan=planner.solveForBlockGather(partialBag,"iron ore",Set.of(Blocks.IRON_ORE),2);
        assert partialReplan!=null && partialReplan.possible() && partialReplan.target()==null;
        assert partialReplan.steps().stream().anyMatch(s->s.output()==Items.STONE_PICKAXE);
        assert partialReplan.gatherTasks().getLast().needed()==2;

        System.out.println("Stage C survival (underground torches, spare torch craft, weapon priority, broken-tool mid-trip replan) passed");
    }

    private static void testGeologyAndBranchMining() {
        // 1) Ore depth profiles, dimension checks, and safe Y-clamping above bedrock.
        assert Geology.profileFor(Blocks.DIAMOND_ORE).optimalY()==-58;
        assert Geology.profileFor(Blocks.DEEPSLATE_IRON_ORE).optimalY()==16;
        assert Geology.profileFor(Blocks.COAL_ORE).optimalY()==48;
        assert Geology.profileFor(Blocks.GOLD_ORE).optimalY()==-16;
        assert Geology.profileFor(Blocks.ANCIENT_DEBRIS).optimalY()==15;
        assert Geology.clampTargetY(Geology.profileFor(Blocks.DIAMOND_ORE),-64,320)==-58;
        assert Geology.clampTargetY(Geology.profileFor(Blocks.DIAMOND_ORE),-10,320)==-4;

        // 2) Branch-mining eligibility filters by ore type, dimension, and exposedOnly flag.
        assert Geology.supportsBranchMining(BlockQuery.parse("diamond ore"),"minecraft:overworld");
        assert Geology.supportsBranchMining(BlockQuery.parse("iron"),"minecraft:overworld");
        assert Geology.supportsBranchMining(BlockQuery.parse("coal"),"minecraft:overworld");
        assert !Geology.supportsBranchMining(BlockQuery.parse("exposed iron ore"),"minecraft:overworld");
        assert !Geology.supportsBranchMining(BlockQuery.parse("dirt"),"minecraft:overworld");
        assert !Geology.supportsBranchMining(BlockQuery.parse("emerald ore"),"minecraft:overworld");
        assert !Geology.supportsBranchMining(BlockQuery.parse("diamond ore"),"minecraft:the_nether");
        assert Geology.supportsBranchMining(BlockQuery.parse("ancient debris"),"minecraft:the_nether");

        // 3) Offline depth Q&A + geology summaries.
        var depthReply=Local.respond("what y level is diamond ore?");
        assert depthReply.action()==Nim.Action.KEEP && depthReply.reply().contains("-58");
        var ironReply=Local.respond("how deep does iron spawn?");
        assert ironReply.action()==Nim.Action.KEEP && ironReply.reply().contains("16");
        assert Geology.targetsSummary("minecraft:overworld").contains("diamond:-58");
        assert Geology.targetsSummary("minecraft:the_nether").contains("ancient_debris:15");

        // 4) Simulate branch-mining descent + horizontal gallery at Y=targetY in deep stone.
        var stoneWorldBlocks=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        Miner.World branchWorld=new Miner.World() {
            @Override public net.minecraft.world.level.block.state.BlockState state(BlockPos pos) {
                if (pos.getY()<=-64) return Blocks.BEDROCK.defaultBlockState();
                return stoneWorldBlocks.getOrDefault(pos,pos.getY()<32?Blocks.STONE.defaultBlockState():Blocks.AIR.defaultBlockState());
            }
            @Override public boolean inBounds(BlockPos pos) { return pos.getY()>-64 && pos.getY()<320; }
            @Override public boolean isSolid(BlockPos pos) { var s=state(pos); return !s.isAir() && !Miner.isFluidOrHazard(s); }
            @Override public boolean isReplaceable(BlockPos pos) { return state(pos).isAir(); }
        };
        int targetY=Geology.clampTargetY(Geology.profileFor(Blocks.IRON_ORE),-64,320); // Y=16
        var minerPos=new BlockPos(0,26,0);
        for (int i=0;i<30 && minerPos.getY()>targetY;i++) {
            var goal=new BlockPos(minerPos.getX()+4,targetY,minerPos.getZ());
            var step=Miner.planStep(branchWorld,minerPos,goal,Set.of(),List.of(),true,2);
            assert step.kind()!=Miner.StepKind.BLOCKED;
            for (BlockPos br:step.breakBlocks()) stoneWorldBlocks.put(br,Blocks.AIR.defaultBlockState());
            minerPos=step.stepFeet();
        }
        assert minerPos.getY()==targetY;
        var legGoal=minerPos.east(8).atY(targetY);
        for (int i=0;i<10 && !minerPos.equals(legGoal);i++) {
            var step=Miner.planStep(branchWorld,minerPos,legGoal,Set.of(),List.of(),true,2);
            assert step.kind()!=Miner.StepKind.BLOCKED;
            for (BlockPos br:step.breakBlocks()) stoneWorldBlocks.put(br,Blocks.AIR.defaultBlockState());
            minerPos=step.stepFeet();
        }
        assert minerPos.equals(legGoal) && minerPos.getY()==targetY : "minerPos="+minerPos+" legGoal="+legGoal+" targetY="+targetY;

        System.out.println("Stage B geology, Survey depth hints, offline Y-level Q&A and branch-mining checks passed");
    }

    private static void testBackpackGearHealAndHomeChest() {
        // 1) Backpack 36-slot UI container mapping & strict gear slot checks.
        var bp=new Backpack();
        var ui=bp.uiContainer();
        assert ui.getContainerSize()==36 && bp.storage().getContainerSize()==31 && bp.gear().getContainerSize()==5;
        ui.setItem(0,new ItemStack(Items.COBBLESTONE,16));
        ui.setItem(32,new ItemStack(Items.OAK_LOG,8));
        assert bp.storage().getItem(0).getCount()==16 && bp.storage().getItem(27).getCount()==8;
        assert Backpack.mayPlaceInUiGearSlot(0,new ItemStack(Items.DIAMOND_HELMET));
        assert Backpack.mayPlaceInUiGearSlot(0,new ItemStack(Items.COPPER_HELMET));
        assert !Backpack.mayPlaceInUiGearSlot(0,new ItemStack(Items.DIAMOND_CHESTPLATE));
        assert Backpack.mayPlaceInUiGearSlot(1,new ItemStack(Items.IRON_CHESTPLATE));
        assert Backpack.mayPlaceInUiGearSlot(2,new ItemStack(Items.COPPER_LEGGINGS));
        assert Backpack.mayPlaceInUiGearSlot(3,new ItemStack(Items.NETHERITE_BOOTS));
        assert Backpack.mayPlaceInUiGearSlot(4,new ItemStack(Items.SHIELD));
        assert Backpack.mayPlaceInUiGearSlot(4,new ItemStack(Items.TORCH));
        assert !Backpack.mayPlaceInUiGearSlot(4,new ItemStack(Items.COBBLESTONE));

        // 2) Auto-equip armor tiers (Copper < Iron < Diamond), shield, non-armor exclusion, and legacy bag migration.
        bp.storage().addItem(new ItemStack(Items.LEATHER_HELMET));
        bp.storage().addItem(new ItemStack(Items.IRON_HELMET));
        bp.storage().addItem(new ItemStack(Items.DIAMOND_CHESTPLATE));
        bp.storage().addItem(new ItemStack(Items.COPPER_BOOTS));
        bp.storage().addItem(new ItemStack(Items.SHIELD));
        bp.storage().addItem(new ItemStack(Items.CARVED_PUMPKIN));
        assert bp.autoEquipFromStorage(null);
        assert bp.gear().getItem(0).getItem()==Items.IRON_HELMET;
        assert bp.gear().getItem(1).getItem()==Items.DIAMOND_CHESTPLATE;
        assert bp.gear().getItem(3).getItem()==Items.COPPER_BOOTS;
        assert bp.gear().getItem(4).getItem()==Items.SHIELD;
        assert bp.storage().countItem(Items.CARVED_PUMPKIN)==1;
        // Upgrade helmet cleanly and verify replaced Iron Helmet returns to storage.
        bp.storage().addItem(new ItemStack(Items.DIAMOND_HELMET));
        assert bp.autoEquipFromStorage(null);
        assert bp.gear().getItem(0).getItem()==Items.DIAMOND_HELMET;
        assert bp.storage().countItem(Items.IRON_HELMET)==1;

        var old8=new SimpleContainer(8);
        old8.setItem(0,new ItemStack(Items.RAW_IRON,5));
        assert bp.migrateLegacy(old8) && old8.countItem(Items.RAW_IRON)==0 && bp.storage().countItem(Items.RAW_IRON)==5;

        // 3) Self-healing food filtering, optimal nutrition pick, and reserved protection.
        assert Survival.isSafeFood(new ItemStack(Items.BREAD));
        assert Survival.isSafeFood(new ItemStack(Items.COOKED_BEEF));
        assert Survival.isSafeFood(new ItemStack(Items.APPLE));
        assert !Survival.isSafeFood(new ItemStack(Items.ROTTEN_FLESH));
        assert !Survival.isSafeFood(new ItemStack(Items.SPIDER_EYE));
        assert !Survival.isSafeFood(new ItemStack(Items.CHORUS_FRUIT));
        assert !Survival.isSafeFood(new ItemStack(Items.ENCHANTED_GOLDEN_APPLE));
        var healBag=new SimpleContainer(31);
        healBag.setItem(0,new ItemStack(Items.COOKED_BEEF,4));
        healBag.setItem(1,new ItemStack(Items.APPLE,3));
        assert Survival.bestFoodSlot(healBag,3.5f,Map.of())==1;
        assert Survival.bestFoodSlot(healBag,9.0f,Map.of())==0;
        assert Survival.bestFoodSlot(healBag,3.5f,Map.of(Items.APPLE,3))==0;

        // 4) HomeChest surplus selection & stack-merging container deposit.
        var lootBag=new SimpleContainer(31);
        lootBag.addItem(new ItemStack(Items.DIAMOND_PICKAXE));
        lootBag.addItem(new ItemStack(Items.WOODEN_PICKAXE)); // Weaker duplicate -> surplus
        lootBag.addItem(new ItemStack(Items.IRON_SWORD));
        lootBag.addItem(new ItemStack(Items.TORCH,32));       // Keep 16, deposit 16
        lootBag.addItem(new ItemStack(Items.COBBLESTONE,40)); // Keep 16, deposit 24
        lootBag.addItem(new ItemStack(Items.BREAD,12));       // Keep 8, deposit 4
        lootBag.addItem(new ItemStack(Items.CRAFTING_TABLE,2)); // Keep 1, deposit 1
        lootBag.addItem(new ItemStack(Items.RAW_IRON,10));    // Kept because in keepItems
        lootBag.addItem(new ItemStack(Items.BONE,8));         // Pure surplus
        lootBag.addItem(new ItemStack(Items.GOLD_INGOT,5));   // Pure surplus

        var chest=new SimpleContainer(27);
        chest.setItem(0,new ItemStack(Items.COBBLESTONE,50)); // Tests merging partial chest stack up to 64
        var surplus=HomeChest.collectSurplusCounts(lootBag,Set.of(Items.RAW_IRON));
        var res=HomeChest.depositIntoContainer(lootBag,chest,surplus);
        assert res.movedItems()==1+16+24+4+1+8+5;
        assert lootBag.countItem(Items.DIAMOND_PICKAXE)==1 && lootBag.countItem(Items.WOODEN_PICKAXE)==0;
        assert lootBag.countItem(Items.IRON_SWORD)==1 && lootBag.countItem(Items.TORCH)==16;
        assert lootBag.countItem(Items.COBBLESTONE)==16 && lootBag.countItem(Items.BREAD)==8;
        assert lootBag.countItem(Items.CRAFTING_TABLE)==1 && lootBag.countItem(Items.RAW_IRON)==10;
        assert chest.countItem(Items.COBBLESTONE)==50+24 && chest.countItem(Items.BONE)==8 && chest.countItem(Items.GOLD_INGOT)==5;

        // 5) Speech + NIM STORE checks.
        assert Speech.spoken("store extras").action().equals("store");
        assert Speech.spoken("put loot in chest").action().equals("store");
        assert Speech.slash("deposit").action().equals("store");
        assert Speech.slash("planks").action().equals("planks");
        assert Nim.decode(envelope("{\"action\":\"STORE\",\"reply\":\"Heading to your chest!\"}")).action()==Nim.Action.STORE;

        System.out.println("QoL backpack (36-slot UI, auto armor/shield, healing food, home chest deposit) passed");
    }

    private static void testProactiveTeammateHabits() {
        // 1) Doors & Fence Gates: classification, forward targeting, close guards, and non-destructive pathing.
        var oakDoorLower=Blocks.OAK_DOOR.defaultBlockState();
        var oakDoorUpper=Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF,
            net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
        var ironDoor=Blocks.IRON_DOOR.defaultBlockState();
        var fenceGate=Blocks.OAK_FENCE_GATE.defaultBlockState();
        var openGate=fenceGate.setValue(FenceGateBlock.OPEN,true);

        assert Doors.isOpenableDoor(oakDoorLower) && Doors.isClosedOpenable(oakDoorLower);
        assert !Doors.isOpenableDoor(ironDoor) && !Doors.isClosedOpenable(ironDoor);
        assert Doors.isFenceGate(fenceGate) && Doors.isClosedOpenable(fenceGate);
        assert !Doors.isClosedOpenable(openGate);
        assert Doors.canonicalPos(new BlockPos(5,65,5),oakDoorUpper).equals(new BlockPos(5,64,5));
        assert Doors.canonicalPos(new BlockPos(5,64,5),oakDoorLower).equals(new BlockPos(5,64,5));

        var kaiPos=new BlockPos(0,64,0);
        assert Doors.isForwardToward(kaiPos,new BlockPos(2,64,0),new BlockPos(8,64,0));
        assert !Doors.isForwardToward(kaiPos,new BlockPos(-2,64,0),new BlockPos(8,64,0));
        assert Doors.shouldCloseOpened(10,30,true,4.0,0.0,9.0,0.0,false);
        assert !Doors.shouldCloseOpened(10,30,true,1.0,0.0,9.0,0.0,false);  // Kai still near door
        assert !Doors.shouldCloseOpened(10,30,true,4.0,0.0,2.0,0.0,false);  // Player still in doorway
        assert !Doors.shouldCloseOpened(10,30,true,4.0,0.0,9.0,0.0,true);   // Entity blocking doorway
        assert Doors.shouldCloseOpened(10,75,false,4.0,0.0,9.0,0.0,false);  // Abandon timeout closes door

        var gateWorldBlocks=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        gateWorldBlocks.put(new BlockPos(1,64,0),fenceGate);
        gateWorldBlocks.put(new BlockPos(2,64,0),oakDoorLower);
        gateWorldBlocks.put(new BlockPos(2,65,0),oakDoorUpper);
        Miner.World baseWorld=new Miner.World() {
            @Override public net.minecraft.world.level.block.state.BlockState state(BlockPos pos) {
                if (pos.getY()<64) return Blocks.OAK_PLANKS.defaultBlockState();
                return gateWorldBlocks.getOrDefault(pos,Blocks.AIR.defaultBlockState());
            }
            @Override public boolean inBounds(BlockPos pos) { return pos.getY()>=0 && pos.getY()<320; }
            @Override public boolean isSolid(BlockPos pos) { var s=state(pos); return !s.isAir(); }
            @Override public boolean isReplaceable(BlockPos pos) { return state(pos).isAir(); }
        };
        assert Miner.checkBreakSafety(baseWorld,new BlockPos(1,64,0),kaiPos)==Miner.Safety.UNBREAKABLE;
        assert Miner.checkBreakSafety(baseWorld,new BlockPos(2,64,0),kaiPos)==Miner.Safety.UNBREAKABLE;
        var gateStep=Miner.planStep(baseWorld,kaiPos,new BlockPos(4,64,0),Set.of(),List.of(),true,3);
        assert gateStep.kind()==Miner.StepKind.WALK_STEP && gateStep.stepFeet().equals(new BlockPos(1,64,0))
            && gateStep.breakBlocks().isEmpty();
        var doorStep=Miner.planStep(baseWorld,new BlockPos(1,64,0),new BlockPos(4,64,0),Set.of(),List.of(),true,3);
        assert doorStep.kind()==Miner.StepKind.WALK_STEP && doorStep.stepFeet().equals(new BlockPos(2,64,0))
            && doorStep.breakBlocks().isEmpty();

        // 2) Sapling replanting mapping & HomeChest forestry reserve.
        for (var logBlock:Wood.RECIPES.keySet()) {
            var sap=Forest.saplingForLog(logBlock);
            assert sap!=null && Forest.isSaplingItem(sap) : "Missing sapling mapping for "+logBlock;
        }
        assert Forest.canReplantOffline(Blocks.GRASS_BLOCK,Blocks.AIR.defaultBlockState(),Blocks.OAK_LOG);
        assert Forest.canReplantOffline(Blocks.CLAY,Blocks.AIR.defaultBlockState(),Blocks.MANGROVE_LOG);
        assert !Forest.canReplantOffline(Blocks.STONE,Blocks.AIR.defaultBlockState(),Blocks.OAK_LOG);

        // 3) Proactive gear upgrades, armor swapping, pendingDelivery reserve, and spare backup pickaxe.
        var planner=Planner.forTests();
        var bp=new Backpack();
        var bag=bp.storage();
        bag.addItem(new ItemStack(Items.OAK_LOG,5));
        bag.addItem(new ItemStack(Items.COBBLESTONE,8));
        bag.addItem(new ItemStack(Items.IRON_INGOT,16));
        bag.addItem(new ItemStack(Items.LEATHER,5));

        var g1=ProactiveGear.chooseUpgrade(bag,bp.gear(),planner,Set.of(),false);
        assert g1!=null && g1.item()==Items.IRON_PICKAXE;
        assert ProactiveGear.executePlanOffline(bag,g1.plan(),false);
        bp.autoEquipFromStorage(null);

        var g2=ProactiveGear.chooseUpgrade(bag,bp.gear(),planner,Set.of(),false);
        assert g2!=null && g2.item()==Items.SHIELD;
        assert ProactiveGear.executePlanOffline(bag,g2.plan(),false);
        bp.autoEquipFromStorage(null);
        assert bp.gear().getItem(4).getItem()==Items.SHIELD;

        var g3=ProactiveGear.chooseUpgrade(bag,bp.gear(),planner,Set.of(),false);
        assert g3!=null && g3.item()==Items.IRON_SWORD;
        assert ProactiveGear.executePlanOffline(bag,g3.plan(),false);

        var g4=ProactiveGear.chooseUpgrade(bag,bp.gear(),planner,Set.of(),false);
        assert g4!=null && g4.item()==Items.IRON_CHESTPLATE;
        assert ProactiveGear.executePlanOffline(bag,g4.plan(),false);
        bp.autoEquipFromStorage(null);
        assert bp.gear().getItem(1).getItem()==Items.IRON_CHESTPLATE;

        // Verify reserved pendingDelivery items are never spent on proactive upgrades.
        var reservedBp=new Backpack();
        reservedBp.storage().addItem(new ItemStack(Items.IRON_INGOT,5));
        reservedBp.storage().addItem(new ItemStack(Items.STICK,2));
        assert ProactiveGear.chooseUpgrade(reservedBp.storage(),reservedBp.gear(),planner,Set.of(Items.IRON_INGOT),true)==null;

        // Verify worn pickaxe/spare backup pickaxe craft + HomeChest protection of 1 equal-tier backup pickaxe.
        var spareBp=new Backpack();
        var wornIronPick=new ItemStack(Items.IRON_PICKAXE);
        wornIronPick.setDamageValue(wornIronPick.getMaxDamage()/2);
        spareBp.storage().addItem(wornIronPick);
        spareBp.storage().addItem(new ItemStack(Items.IRON_SWORD));
        spareBp.storage().addItem(new ItemStack(Items.IRON_AXE));
        spareBp.storage().addItem(new ItemStack(Items.IRON_SHOVEL));
        spareBp.storage().addItem(new ItemStack(Items.IRON_INGOT,4));
        spareBp.storage().addItem(new ItemStack(Items.STICK,4));
        spareBp.gear().setItem(0,new ItemStack(Items.IRON_HELMET));
        spareBp.gear().setItem(1,new ItemStack(Items.IRON_CHESTPLATE));
        spareBp.gear().setItem(2,new ItemStack(Items.IRON_LEGGINGS));
        spareBp.gear().setItem(3,new ItemStack(Items.IRON_BOOTS));
        spareBp.gear().setItem(4,new ItemStack(Items.SHIELD));
        var gSpare=ProactiveGear.chooseUpgrade(spareBp.storage(),spareBp.gear(),planner,Set.of(),true);
        assert gSpare!=null && gSpare.item()==Items.IRON_PICKAXE;
        assert ProactiveGear.executePlanOffline(spareBp.storage(),gSpare.plan(),true);
        spareBp.storage().addItem(new ItemStack(Items.WOODEN_PICKAXE)); // Weaker pick should still deposit
        spareBp.storage().addItem(new ItemStack(Items.OAK_SAPLING,10));   // Keep 8, deposit 2
        var spareSurplus=HomeChest.collectSurplusCounts(spareBp.storage(),Set.of());
        var spareChest=new SimpleContainer(27);
        var spareDep=HomeChest.depositIntoContainer(spareBp.storage(),spareChest,spareSurplus);
        assert spareBp.storage().countItem(Items.IRON_PICKAXE)==2;
        assert spareBp.storage().countItem(Items.WOODEN_PICKAXE)==0;
        assert spareBp.storage().countItem(Items.OAK_SAPLING)==8 && spareChest.countItem(Items.OAK_SAPLING)==2;
        assert spareChest.countItem(Items.WOODEN_PICKAXE)==1 && spareChest.countItem(Items.IRON_INGOT)==1 && spareChest.countItem(Items.STICK)==2;
        assert spareDep.movedItems()==6;

        // 4) Proactive dark-corner lighting (indoor corners always lit; outdoor yards lit at night near home).
        var indoorDarkCorner=new BlockPos(3,64,2);
        var brightTorchSpot=new BlockPos(-4,64,0);
        Survival.CornerWorld cornerWorld=new Survival.CornerWorld() {
            @Override public boolean isAir(BlockPos pos) { return pos.getY()>=64; }
            @Override public boolean isSolidSupport(BlockPos pos) { return pos.getY()==63; }
            @Override public boolean isHazardous(BlockPos pos) { return false; }
            @Override public int blockLight(BlockPos pos) {
                if (pos.equals(indoorDarkCorner)) return 0;
                if (pos.equals(brightTorchSpot)) return 14;
                return 8;
            }
            @Override public boolean canSeeSky(BlockPos pos) { return !pos.equals(indoorDarkCorner) && !pos.equals(indoorDarkCorner.above()); }
            @Override public boolean hasNearbyLight(BlockPos pos,int radius) { return pos.distSqr(brightTorchSpot)<=radius*radius; }
        };
        var pickedIndoor=Survival.chooseDarkCorner(cornerWorld,new BlockPos(0,64,0),new BlockPos(0,64,0),null,false,true,4);
        assert pickedIndoor!=null && pickedIndoor.pos().equals(indoorDarkCorner);

        var outdoorYard=new BlockPos(2,64,2);
        Survival.CornerWorld outdoorWorld=new Survival.CornerWorld() {
            @Override public boolean isAir(BlockPos pos) { return pos.getY()>=64; }
            @Override public boolean isSolidSupport(BlockPos pos) { return pos.getY()==63; }
            @Override public boolean isHazardous(BlockPos pos) { return false; }
            @Override public int blockLight(BlockPos pos) { return pos.equals(outdoorYard)?0:10; }
            @Override public boolean canSeeSky(BlockPos pos) { return true; }
            @Override public boolean hasNearbyLight(BlockPos pos,int radius) { return false; }
        };
        assert Survival.chooseDarkCorner(outdoorWorld,new BlockPos(0,64,0),new BlockPos(20,64,20),new BlockPos(0,64,0),false,true,4)==null;
        assert Survival.chooseDarkCorner(outdoorWorld,new BlockPos(0,64,0),new BlockPos(20,64,20),new BlockPos(0,64,0),true,true,1)==null;
        var pickedOutdoor=Survival.chooseDarkCorner(outdoorWorld,new BlockPos(0,64,0),new BlockPos(20,64,20),new BlockPos(0,64,0),true,true,4);
        assert pickedOutdoor!=null && pickedOutdoor.pos().equals(outdoorYard);

        System.out.println("Proactive teammate habits (doors/gates, sapling replant, gear upgrades, dark corners) passed");
    }

    private static void testCatchUpAndBoatTravel() throws Exception {
        // 1) Dynamic follow sprint speed & strict catch-up teleport guards.
        assert Travel.followSpeed(5.0)<Travel.followSpeed(12.0);
        assert Travel.followSpeed(12.0)<Travel.followSpeed(20.0);

        assert !Travel.shouldCatchUpTeleport(false,false,false,false,true,40*40,0,false); // Respects WAIT
        assert !Travel.shouldCatchUpTeleport(true,true,false,false,true,40*40,0,false);  // Never interrupts expedition
        assert !Travel.shouldCatchUpTeleport(true,false,true,false,true,40*40,0,false);  // Never warps while bag UI is open
        assert !Travel.shouldCatchUpTeleport(true,false,false,false,false,40*40,0,false); // Waits until player lands
        assert !Travel.shouldCatchUpTeleport(true,false,false,false,true,20*20,2,false);  // Close enough to walk
        assert Travel.shouldCatchUpTeleport(true,false,false,false,true,25*25,2,false);   // Far on land -> teleport
        assert Travel.shouldCatchUpTeleport(true,false,false,false,true,15*15,12,false);  // High vertical separation -> teleport
        assert !Travel.shouldCatchUpTeleport(true,false,false,true,false,10*10,0,false);  // Board boat by running
        assert Travel.shouldCatchUpTeleport(true,false,false,true,false,21*21,0,false);   // Boat far -> warp to passenger seat
        assert Travel.shouldCatchUpTeleport(true,false,false,false,true,0,0,true);       // Cross-dimension follow -> teleport
        assert Travel.shouldCatchUpTeleport(true,false,false,true,false,0,0,true);       // Cross-dimension in boat -> teleport

        // 2) Safe landing validation: avoid lava, portals, leaves, doors, and 1-high gaps.
        assert Travel.isLandingHazard(Blocks.LAVA.defaultBlockState());
        assert Travel.isLandingHazard(Blocks.NETHER_PORTAL.defaultBlockState());
        assert Travel.isLandingHazard(Blocks.WATER.defaultBlockState());
        assert !Travel.isValidFloorBlock(Blocks.OAK_LEAVES.defaultBlockState());
        assert !Travel.isValidFloorBlock(Blocks.OAK_FENCE_GATE.defaultBlockState());
        assert Travel.isValidFloorBlock(Blocks.STONE.defaultBlockState());

        var anchor=new BlockPos(10,64,10);
        var unsafePortal=new BlockPos(11,64,10);
        var unsafeLavaFloor=new BlockPos(10,64,11);
        var safeSpot=new BlockPos(12,64,10);
        Travel.LandingWorld world=new Travel.LandingWorld() {
            @Override public boolean inBounds(BlockPos pos) { return pos.getY()>0 && pos.getY()<320; }
            @Override public boolean isFreeSpace(BlockPos pos) { return pos.getY()>=64 && !pos.equals(unsafePortal); }
            @Override public boolean isSolidSupport(BlockPos pos) { return pos.getY()==63 && !pos.equals(unsafeLavaFloor.below()); }
            @Override public boolean isHazard(BlockPos pos) {
                return pos.equals(unsafePortal) || pos.equals(unsafeLavaFloor.below());
            }
        };
        var picked=Travel.findSafeLanding(world,anchor);
        assert picked!=null && !picked.equals(anchor) && !picked.equals(unsafePortal) && !picked.equals(unsafeLavaFloor);
        assert Math.abs(picked.getX()-anchor.getX())<=4 && Math.abs(picked.getZ()-anchor.getZ())<=4;

        // 3) Atlas immediate persistence when moving far (>= 24 blocks) or changing dimensions.
        var temp=java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("build"),"travel");
        var atlas=new Atlas();
        var s1=new Atlas.Spot("minecraft:overworld",new BlockPos(0,64,0));
        var s2=new Atlas.Spot("minecraft:overworld",new BlockPos(30,64,0));
        var s3=new Atlas.Spot("minecraft:the_nether",new BlockPos(30,64,0));
        atlas.record(temp,1,s1);
        atlas.record(temp,20,s2); // Within 600-tick interval, but moved >= 24 blocks!
        assert atlas.loadSpot(temp,"kai").pos().equals(s2.pos());
        atlas.record(temp,30,s3); // Changed dimension immediately saved!
        assert atlas.loadSpot(temp,"kai").dimension().equals("minecraft:the_nether");

        System.out.println("Travel catch-up (sprint speed, safe landing, boat boarding, portal/chunk recovery) passed");
    }

    private static void testBowCombatAndLootBuddy() {
        // 1) Bow & arrow bag selection + Infinity detection.
        var bowBag=new SimpleContainer(10);
        assert Survival.bestBowSlot(bowBag)<0 && Survival.bestArrowSlot(bowBag)<0 && Survival.countArrows(bowBag)==0;
        var wornBow=new ItemStack(Items.BOW);
        wornBow.setDamageValue(200);
        var freshBow=new ItemStack(Items.BOW);
        bowBag.setItem(0,wornBow);
        bowBag.setItem(1,freshBow);
        bowBag.setItem(2,new ItemStack(Items.TIPPED_ARROW,4));
        bowBag.setItem(3,new ItemStack(Items.ARROW,20));
        assert Survival.bestBowSlot(bowBag)==1;
        assert Survival.bestArrowSlot(bowBag)==3; // Uses regular arrows before special arrows
        assert Survival.countArrows(bowBag)==24;
        assert !Survival.hasInfinity(freshBow);

        // 2) Ranged Creeper, Skeleton/Phantom, and Melee transition + friendly-fire geometry check.
        assert counter(MobTactics.Style.FUSE,6,true,false,true,false,false,false,false)==Tactics.Move.AIM;
        assert counter(MobTactics.Style.FUSE,2.5,true,false,true,false,false,true,false)==Tactics.Move.RETREAT;
        assert counter(MobTactics.Style.FLYER,14,true,false,true,false,false,false,false)==Tactics.Move.AIM;
        assert counter(MobTactics.Style.RUSH,8,true,false,true,false,false,false,false)==Tactics.Move.AIM;
        assert counter(MobTactics.Style.RUSH,4,true,false,true,false,false,false,false)==Tactics.Move.INTERCEPT;
        assert counter(MobTactics.Style.FUSE,10,true,false,false,false,false,false,false)==Tactics.Move.SIDESTEP;

        var from=new net.minecraft.world.phys.Vec3(0,65,0);
        var to=new net.minecraft.world.phys.Vec3(10,65,0);
        var motion=new net.minecraft.world.phys.Vec3(0,0,.1);
        var arrowAim=Survival.aimPoint(from,to,motion,false);
        var snowAim=Survival.aimPoint(from,to,motion,true);
        assert snowAim.z>arrowAim.z && arrowAim.z>0 && snowAim.y>arrowAim.y && arrowAim.y>to.y;
        assert Survival.isSegmentNearPoint(from,to,new net.minecraft.world.phys.Vec3(5,65,0.4),1.25);  // Player in firing lane
        assert !Survival.isSegmentNearPoint(from,to,new net.minecraft.world.phys.Vec3(5,65,3.0),1.25); // Player safely aside
        assert !Survival.isSegmentNearPoint(from,to,new net.minecraft.world.phys.Vec3(12,65,0.0),1.25); // Player behind target

        // 3) Proactive Bow craft & HomeChest Bow/Arrow protection (best bow + up to 32 arrows kept).
        var planner=Planner.forTests();
        var prepBp=new Backpack();
        prepBp.storage().addItem(new ItemStack(Items.IRON_PICKAXE));
        prepBp.storage().addItem(new ItemStack(Items.IRON_SWORD));
        prepBp.storage().addItem(new ItemStack(Items.IRON_AXE));
        prepBp.storage().addItem(new ItemStack(Items.IRON_SHOVEL));
        prepBp.gear().setItem(0,new ItemStack(Items.IRON_HELMET));
        prepBp.gear().setItem(1,new ItemStack(Items.IRON_CHESTPLATE));
        prepBp.gear().setItem(2,new ItemStack(Items.IRON_LEGGINGS));
        prepBp.gear().setItem(3,new ItemStack(Items.IRON_BOOTS));
        prepBp.gear().setItem(4,new ItemStack(Items.SHIELD));
        prepBp.storage().addItem(new ItemStack(Items.STICK,3));
        prepBp.storage().addItem(new ItemStack(Items.STRING,3));
        var bowGoal=ProactiveGear.chooseUpgrade(prepBp.storage(),prepBp.gear(),planner,Set.of(),true);
        assert bowGoal!=null && bowGoal.item()==Items.BOW;
        assert ProactiveGear.executePlanOffline(prepBp.storage(),bowGoal.plan(),true);
        assert prepBp.storage().countItem(Items.BOW)==1;

        var chestBag=new SimpleContainer(31);
        var oldBow=new ItemStack(Items.BOW);
        oldBow.setDamageValue(250);
        chestBag.addItem(oldBow);
        chestBag.addItem(new ItemStack(Items.BOW));
        chestBag.addItem(new ItemStack(Items.ARROW,48)); // Keep 32, deposit 16
        chestBag.addItem(new ItemStack(Items.GUNPOWDER,6));
        var surplus=HomeChest.collectSurplusCounts(chestBag,Set.of());
        var chest=new SimpleContainer(27);
        var dep=HomeChest.depositIntoContainer(chestBag,chest,surplus);
        assert chestBag.countItem(Items.BOW)==1 && chestBag.countItem(Items.ARROW)==32;
        assert chest.countItem(Items.BOW)==1 && chest.countItem(Items.ARROW)==16 && chest.countItem(Items.GUNPOWDER)==6;
        assert dep.movedItems()==1+16+6;

        // Contact pickup uses the actual vanilla container capacity, including its final slot.
        var kai=UUID.randomUUID();
        var other=UUID.randomUUID();
        var lootBag=new SimpleContainer(1);
        int tested=0;
        for (var item:net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            if (item==Items.AIR) continue;
            var sample=new ItemStack(item);
            assert Loot.canPickUp(sample,lootBag,false,null,kai):item;
            tested++;
        }
        var dirt=new ItemStack(Items.DIRT,12);
        assert !Loot.canPickUp(dirt,lootBag,true,null,kai);
        assert !Loot.canPickUp(dirt,lootBag,false,other,kai);
        assert Loot.canPickUp(dirt,lootBag,false,kai,kai);
        assert !Loot.canPickUp(ItemStack.EMPTY,lootBag,false,null,kai);
        lootBag.setItem(0,new ItemStack(Items.DIRT,60));
        assert Loot.canPickUp(dirt,lootBag,false,null,kai);
        var rest=Loot.insert(lootBag,dirt);
        assert rest.getCount()==8 && lootBag.countItem(Items.DIRT)==64 && dirt.getCount()==12;
        assert !Loot.canPickUp(rest,lootBag,false,null,kai);
        assert Loot.insert(lootBag,rest).getCount()==8;
        var named=new ItemStack(Items.DIRT);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,net.minecraft.network.chat.Component.literal("Gift"));
        lootBag.setItem(0,new ItemStack(Items.DIRT,10));
        assert !Loot.canPickUp(named,lootBag,false,null,kai);
        lootBag.clearContent();
        assert Loot.insert(lootBag,named).isEmpty();
        assert ItemStack.isSameItemSameComponents(lootBag.getItem(0),named);
        assert Loot.withinRange(2.3,false) && !Loot.withinRange(2.4,false);
        assert Loot.withinRange(9,true) && !Loot.withinRange(9.1,true);
        System.out.println("Pickup passed for "+tested+" item types, delay, owner lock, stack overflow and named gifts");
        System.out.println("Bow combat (creeper/aerial snipe, friendly-fire guard, infinity/arrow reserve) & Loot Buddy passed");
    }

    private static void testChunkAnchorAndKaiSurvey() {
        // 1) 1/8th-player chunk ticket scaling: center chunk always entity-ticking (ticketRadius >= 2, level <= 31).
        assert ChunkAnchor.kaiTicketRadius(5)==2 && ChunkAnchor.entityTickRadius(2)==0 && ChunkAnchor.loadedChunkCount(2)==25;
        assert ChunkAnchor.kaiTicketRadius(8)==3 && ChunkAnchor.entityTickRadius(3)==1 && ChunkAnchor.loadedChunkCount(3)==49;
        assert ChunkAnchor.kaiTicketRadius(10)==3 && ChunkAnchor.loadedChunkCount(3)==49; // ~49 / 441 (~1/9 area)
        assert ChunkAnchor.kaiTicketRadius(12)==4 && ChunkAnchor.entityTickRadius(4)==2 && ChunkAnchor.loadedChunkCount(4)==81; // ~81 / 625 (~1/8 area)
        assert ChunkAnchor.kaiSurveyRadius(10,false)==4;
        assert ChunkAnchor.kaiSurveyRadius(10,true)==Survey.CHUNK_RADIUS;

        // 2) Dual Survey maintenance: Player 16-chunk survey at (0,0) + Kai compact survey 320 blocks away at (320,320) coexist cleanly.
        var playerAnchor=new BlockPos(0,64,0);
        var kaiAnchor=new BlockPos(320,64,320); // Chunk (20, 20)
        var distantOre=new BlockPos(324,48,324);
        var playerWood=new BlockPos(8,65,8);

        Survey.ChunkReader dualReader=new Survey.ChunkReader() {
            @Override public String dimension() { return "minecraft:overworld"; }
            @Override public int minSectionY() { return -4; }
            @Override public int sectionCount() { return 24; }
            @Override public boolean hasChunk(int cx,int cz) { return true; }
            @Override public boolean isSectionAirOnly(int cx,int cz,int sIdx) {
                int worldY=(-4+sIdx)*16;
                return !(worldY>=32 && worldY<=80);
            }
            @Override public boolean sectionMaybeHas(int cx,int cz,int sIdx,java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState> pred) {
                return !isSectionAirOnly(cx,cz,sIdx);
            }
            @Override public void countSectionBlocks(int cx,int cz,int sIdx,Survey.BlockCounter counter) {
                if (cx==0 && cz==0 && sIdx==8) counter.accept(Blocks.OAK_LOG,1);
                if (cx==20 && cz==20 && sIdx==7) counter.accept(Blocks.IRON_ORE,1);
            }
            @Override public net.minecraft.world.level.block.state.BlockState blockState(int cx,int cz,int sIdx,int lx,int ly,int lz) {
                int wx=(cx<<4)+lx, wy=((-4+sIdx)<<4)+ly, wz=(cz<<4)+lz;
                if (wx==playerWood.getX() && wy==playerWood.getY() && wz==playerWood.getZ()) return Blocks.OAK_LOG.defaultBlockState();
                if (wx==distantOre.getX() && wy==distantOre.getY() && wz==distantOre.getZ()) return Blocks.IRON_ORE.defaultBlockState();
                return Blocks.STONE.defaultBlockState();
            }
            @Override public int surfaceY(int cx,int cz,int lx,int lz) { return 64; }
        };

        var playerSurvey=new Survey();
        var kaiSurvey=new Survey();
        playerSurvey.maintain(dualReader,playerAnchor,1,400);
        kaiSurvey.maintain(dualReader,kaiAnchor,1,200,ChunkAnchor.kaiSurveyRadius(10,false));

        assert kaiSurvey.cachedChunkCount()==81; // (2*4 + 1)^2 = 81 chunks indexed next to Kai
        var kaiRes=kaiSurvey.findNearest(dualReader,kaiAnchor,BlockQuery.parse("iron ore"),1,3);
        assert !kaiRes.matches().isEmpty() && kaiRes.matches().getFirst().pos().equals(distantOre);
        var playerRes=playerSurvey.findNearest(dualReader,playerAnchor,BlockQuery.parse("oak log"),1,3);
        assert !playerRes.matches().isEmpty() && playerRes.matches().getFirst().pos().equals(playerWood);

        System.out.println("ChunkAnchor (1/8th player chunk loading + independent Kai survey) passed");
    }

    private static void testStonePickaxeMiningFixes() {
        // 1) Direct path filter rejects walking onto soil right above buried targets or standing motionless on goal.
        var here=new BlockPos(10,64,10);
        var buriedStone=new BlockPos(10,62,10);
        var belowFloor=new BlockPos(10,63,10);
        assert !Expedition.isDirectMiningPathUseful(here,here,belowFloor,false,2.6);
        assert !Expedition.isDirectMiningPathUseful(here,new BlockPos(10,64,10),buriedStone,false,3.6);
        assert !Expedition.isDirectMiningPathUseful(here,new BlockPos(11,64,10),new BlockPos(11,63,10),true,2.5);
        assert Expedition.isDirectMiningPathUseful(here,new BlockPos(11,64,10),new BlockPos(12,64,10),true,1.8);
        assert Expedition.isDirectMiningPathUseful(new BlockPos(0,64,0),new BlockPos(8,64,0),new BlockPos(12,62,0),false,5.0);

        // 2) Simulated empty-bag -> Stone Pickaxe workflow with buried stone beneath thick dirt & adjacent water hazard.
        var blocks=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        Miner.World terrain=new Miner.World() {
            @Override public net.minecraft.world.level.block.state.BlockState state(BlockPos pos) {
                if (pos.getY()<=45) return Blocks.BEDROCK.defaultBlockState();
                return blocks.getOrDefault(pos,Blocks.AIR.defaultBlockState());
            }
            @Override public boolean inBounds(BlockPos pos) { return pos.getY()>40 && pos.getY()<320; }
            @Override public boolean isSolid(BlockPos pos) { var s=state(pos); return !s.isAir() && !Miner.isFluidOrHazard(s); }
            @Override public boolean isReplaceable(BlockPos pos) { return state(pos).isAir(); }
        };
        for (int x=-6;x<=12;x++) for (int z=-6;z<=6;z++) {
            for (int y=46;y<=58;y++) blocks.put(new BlockPos(x,y,z),Blocks.STONE.defaultBlockState());
            for (int y=59;y<=62;y++) blocks.put(new BlockPos(x,y,z),Blocks.DIRT.defaultBlockState());
            blocks.put(new BlockPos(x,63,z),Blocks.GRASS_BLOCK.defaultBlockState());
        }
        // Pond-adjacent stone at (-3,58,-3) must be flagged unsafe by fluid-adjacent guard while dry stone is safe.
        blocks.put(new BlockPos(-3,59,-3),Blocks.WATER.defaultBlockState());
        assert Miner.hasAdjacentFluidOrHazard(terrain,new BlockPos(-3,58,-3));
        var dryStone=new BlockPos(4,58,0);
        assert !Miner.hasAdjacentFluidOrHazard(terrain,dryStone);

        var bag=new SimpleContainer(36);
        var plan=Planner.forTests().solve(bag,Items.STONE_PICKAXE,1);
        assert plan.possible() && plan.gatherTasks().size()==2;
        var steps=new ArrayList<>(plan.steps());
        bag.addItem(new ItemStack(Items.OAK_LOG,3));
        for (var it=steps.iterator();it.hasNext();) {
            var step=it.next();
            boolean hasTable=bag.countItem(Items.CRAFTING_TABLE)>0;
            if (Planner.canCraftNow(bag,step,hasTable,false)) {
                assert Planner.executeStep(bag,step,hasTable,false);
                it.remove();
            } else break;
        }
        assert bag.countItem(Items.WOODEN_PICKAXE)==1 && bag.countItem(Items.CRAFTING_TABLE)==1 && steps.size()==1;

        var pos=new BlockPos(0,64,0);
        var blocked=new HashSet<BlockPos>();
        var recent=new ArrayDeque<BlockPos>();
        for (int iter=0;iter<24 && pos.distSqr(dryStone)>3;iter++) {
            var step=Miner.planStep(terrain,pos,dryStone,blocked,recent,true,Tooling.maxPickaxeTier(bag));
            assert step.kind()!=Miner.StepKind.BLOCKED;
            for (BlockPos br:step.breakBlocks()) blocks.put(br,Blocks.AIR.defaultBlockState());
            recent.addLast(pos);
            while (recent.size()>10) recent.removeFirst();
            pos=step.stepFeet();
        }
        assert pos.distSqr(dryStone)<=3 && Tooling.canHarvest(Items.WOODEN_PICKAXE,terrain.state(dryStone));
        bag.addItem(new ItemStack(Items.COBBLESTONE,3));
        for (var step:steps) {
            assert Planner.executeStep(bag,step,bag.countItem(Items.CRAFTING_TABLE)>0,false);
        }
        assert bag.countItem(Items.STONE_PICKAXE)==1;

        System.out.println("Stone pickaxe underground pathing, fluid filter & station flow passed");
    }

    private static void testHomesteadFoodAndSmelting() {
        // 1) Cookable raw food, smeltable ore mappings, and specialized furnace routing.
        assert Homestead.isRawFood(Items.BEEF) && Homestead.cookedOutputFor(Items.BEEF)==Items.COOKED_BEEF;
        assert Homestead.isRawFood(Items.POTATO) && Homestead.cookedOutputFor(Items.POTATO)==Items.BAKED_POTATO;
        assert Homestead.isSmeltableOre(Items.RAW_IRON) && Homestead.smeltedOutputFor(Items.RAW_IRON)==Items.IRON_INGOT;
        assert Homestead.furnaceAcceptsInput(Blocks.SMOKER,Items.PORKCHOP) && !Homestead.furnaceAcceptsInput(Blocks.SMOKER,Items.RAW_IRON);
        assert Homestead.furnaceAcceptsInput(Blocks.BLAST_FURNACE,Items.RAW_IRON) && !Homestead.furnaceAcceptsInput(Blocks.BLAST_FURNACE,Items.BEEF);
        assert Homestead.furnaceAcceptsInput(Blocks.FURNACE,Items.BEEF) && Homestead.furnaceAcceptsInput(Blocks.FURNACE,Items.RAW_GOLD);

        // 2) Safe fuel selection keeps emergency torch coal & only burns surplus planks for urgent food.
        var fuelBag=new SimpleContainer(12);
        fuelBag.setItem(0,new ItemStack(Items.COAL,1));
        fuelBag.setItem(1,new ItemStack(Items.OAK_PLANKS,10));
        assert Homestead.selectFuelSlot(fuelBag,Map.of(),false)==-1; // Saves sole coal for torches & skips planks when not urgent
        assert Homestead.selectFuelSlot(fuelBag,Map.of(),true)==1;   // Urgent food uses surplus planks (>8) first while coal=1
        fuelBag.setItem(2,new ItemStack(Items.CHARCOAL,2));
        assert Homestead.selectFuelSlot(fuelBag,Map.of(),false)==2;

        // 3) Ready food counts, wheat->bread crafting, and feeding hungry/critical players.
        var pantry=new SimpleContainer(12);
        pantry.setItem(0,new ItemStack(Items.WHEAT,3));
        pantry.setItem(1,new ItemStack(Items.CHICKEN,2)); // Raw chicken is NOT safe ready food
        assert Homestead.countReadyFood(pantry)==0 && Homestead.countRawCookableFood(pantry)==2;
        assert !Homestead.tryCraftBreadOffline(pantry,Map.of(),false);
        assert Homestead.tryCraftBreadOffline(pantry,Map.of(),true);
        assert pantry.countItem(Items.BREAD)==1 && pantry.countItem(Items.WHEAT)==0;
        assert Homestead.chooseFeedPlayerSlot(pantry,14,20.0f,20.0f,Map.of())==-1; // Holds last 1 food for mild hunger
        assert Homestead.chooseFeedPlayerSlot(pantry,8,20.0f,20.0f,Map.of())==0;   // Shares even last food if critical!
        pantry.addItem(new ItemStack(Items.COOKED_BEEF,3));
        assert Homestead.chooseFeedPlayerSlot(pantry,13,20.0f,20.0f,Map.of())==2; // Picks higher-nutrition steak

        // 4) Crop maturity checks & replant seeds.
        var wheatCrop=(net.minecraft.world.level.block.CropBlock)Blocks.WHEAT;
        assert !Homestead.isHarvestableCropState(wheatCrop.getStateForAge(0));
        assert Homestead.isHarvestableCropState(wheatCrop.getStateForAge(wheatCrop.getMaxAge()));
        assert Homestead.cropSeedFor(Blocks.WHEAT)==Items.WHEAT_SEEDS;
        assert Homestead.cropSeedFor(Blocks.POTATOES)==Items.POTATO;
        assert !Homestead.isHarvestableCropState(Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE,1));
        assert Homestead.isHarvestableCropState(Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE,3));

        System.out.println("Homestead self-sufficient food, crop replant, fuel safety & auto-smelting passed");
    }

    private static void testBodyWingmanHandoff() {
        int frames=0;
        for (int t=90;t<=120;t++) if (Wingman.mayAdvance(t,100,true,false)) frames++;
        assert frames==Body.INTERVAL-1;
        assert !Wingman.mayAdvance(105,100,false,false);
        assert !Wingman.mayAdvance(105,100,true,true);
        assert !Wingman.mayAdvance(1,-1,true,false);
        var player=new BlockPos(0,65,0);
        var kai=player.east(3);
        var target=kai.north(2);
        assert Wingman.safeTarget(target,null,player,kai,true);
        assert !Wingman.safeTarget(target,target,player,kai,false);
        assert !Wingman.safeTarget(target,target.above(),player,kai,true);
        assert !Wingman.safeTarget(player.below(),null,player,kai,false);
        assert !Wingman.safeTarget(kai.below(),null,player,kai,true);
        var facing=net.minecraft.core.Direction.NORTH;
        var head=Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING,facing)
            .setValue(BedBlock.PART,net.minecraft.world.level.block.state.properties.BedPart.HEAD);
        var foot=head.setValue(BedBlock.PART,net.minecraft.world.level.block.state.properties.BedPart.FOOT);
        assert Wingman.matchingBed(head,foot,Items.RED_BED,facing);
        assert !Wingman.matchingBed(head,foot,Items.BLUE_BED,facing);
        assert !Wingman.matchingBed(head,foot,Items.RED_BED,facing.getOpposite());
        assert !Wingman.matchingBed(head.setValue(BedBlock.OCCUPIED,true),foot,Items.RED_BED,facing);
        assert !Wingman.matchingBed(head,Blocks.AIR.defaultBlockState(),Items.RED_BED,facing);
        System.out.println("Body/Wingman frame ownership, changed aim, floor and bed guards passed");
    }

    private static void testWingmanMirroringAndSurvival() {
        // 1) Player activity classification for silent co-op mirroring.
        assert Wingman.detectPlayerActivity(true,Items.IRON_AXE,false,false,false,20f,20f,false)==Wingman.Activity.CHOPPING_WOOD;
        assert Wingman.detectPlayerActivity(true,Items.AIR,true,false,false,20f,20f,false)==Wingman.Activity.CHOPPING_WOOD;
        assert Wingman.detectPlayerActivity(true,Items.STONE_PICKAXE,false,true,true,20f,20f,false)==Wingman.Activity.MINING_CAVE;
        assert Wingman.detectPlayerActivity(false,Items.TORCH,false,false,true,20f,20f,false)==Wingman.Activity.MINING_CAVE;
        assert Wingman.detectPlayerActivity(false,Items.IRON_SWORD,false,false,false,8f,20f,false)==Wingman.Activity.DANGER_RESCUE;
        assert Wingman.detectPlayerActivity(false,Items.AIR,false,false,false,20f,20f,false)==Wingman.Activity.IDLE;

        // 2) Water-bucket fire/lava quenching & stream-swim abort guards.
        assert !Wingman.shouldAbortExpeditionForLiquid(false,true,false,300,true,false);  // Overworld fire + water bucket -> quench!
        assert !Wingman.shouldAbortExpeditionForLiquid(true,false,false,300,true,false);  // Overworld lava + water bucket -> quench!
        assert Wingman.shouldAbortExpeditionForLiquid(false,true,false,300,false,false);  // No bucket -> abort to safety
        assert Wingman.shouldAbortExpeditionForLiquid(false,true,false,300,true,true);    // Nether -> water evaporates -> abort!
        assert !Wingman.shouldAbortExpeditionForLiquid(false,false,true,240,false,false); // Swimming across stream with air
        assert Wingman.shouldAbortExpeditionForLiquid(false,false,true,60,false,false);   // Low breath underwater -> abort!

        // 3) Spare bed crafting from wool + planks and HomeChest survival kit preservation.
        assert Wingman.bedForWool(Items.RED_WOOL)==Items.RED_BED;
        var campBag=new SimpleContainer(12);
        campBag.setItem(0,new ItemStack(Items.RED_WOOL,3));
        campBag.setItem(1,new ItemStack(Items.BIRCH_PLANKS,3));
        assert !Wingman.tryCraftSpareBedOffline(campBag,Map.of(),false);
        assert Wingman.tryCraftSpareBedOffline(campBag,Map.of(),true);
        assert campBag.countItem(Items.RED_BED)==1 && campBag.countItem(Items.RED_WOOL)==0;
        assert !Wingman.tryCraftSpareBedOffline(campBag,Map.of(),true); // Won't craft a duplicate bed

        campBag.setItem(2,new ItemStack(Items.WATER_BUCKET,1));
        campBag.setItem(3,new ItemStack(Items.BUCKET,1));
        var surplus=HomeChest.collectSurplusCounts(campBag,Set.of());
        for (int i=0;i<campBag.getContainerSize();i++) {
            if (Wingman.isBedItem(campBag.getItem(i).getItem())) assert !surplus.containsKey(i);
        }
        assert surplus.getOrDefault(2,0)==0; // Keeps Water Bucket
        assert surplus.getOrDefault(3,0)==1; // Deposits redundant empty Bucket when Water Bucket is carried
        var sleepAt=new BlockPos(0,64,0);
        assert Wingman.isValidSpareBedFootprint(new BlockPos(2,64,0),new BlockPos(3,64,0),sleepAt);
        assert !Wingman.isValidSpareBedFootprint(new BlockPos(2,66,0),new BlockPos(3,66,0),sleepAt); // Out of Body.sleep Y range
        assert !Wingman.isValidSpareBedFootprint(new BlockPos(4,64,3),new BlockPos(5,64,3),sleepAt); // DistSq > 25

        // 4) Pickaxe lending keeps best pickaxe & cave wall ore whitelist.
        var toolBag=new SimpleContainer(6);
        toolBag.setItem(0,new ItemStack(Items.IRON_PICKAXE));
        assert Wingman.findSparePickaxeSlotForPlayer(toolBag)==-1; // Never gives away his sole pickaxe
        toolBag.setItem(1,new ItemStack(Items.STONE_PICKAXE));
        assert Wingman.findSparePickaxeSlotForPlayer(toolBag)==1;  // Lends lower-tier Stone Pickaxe, keeps Iron!
        assert Wingman.isMirrorableCaveOre(Blocks.IRON_ORE) && Wingman.isMirrorableCaveOre(Blocks.DEEPSLATE_DIAMOND_ORE);
        assert !Wingman.isMirrorableCaveOre(Blocks.STONE) && !Wingman.isMirrorableCaveOre(Blocks.OAK_LOG);

        System.out.println("Wingman mirroring, water-bucket survival, bed sharing & spare pickaxe checks passed");
    }

    private static void testCuriosityAndUnifiedAutonomy() throws Exception {
        // 1) Speech unification: mining prep & help out route directly into Autonomy.
        assert Speech.spoken("prepare us for mining").action().equals("independent");
        assert Speech.spoken("prepare us for mining").prompt().contains("mining");
        assert Speech.spoken("gear up!").action().equals("independent");
        assert Speech.spoken("help out").action().equals("independent");
        assert Speech.spoken("help me out").action().equals("independent");

        // 2) Callout anti-spam cooldown (60-90s window) & Overworld dusk rules.
        assert !Curiosity.canEmitCallout(50, -1, Curiosity.STARTUP_GRACE_TICKS, Curiosity.CALLOUT_COOLDOWN_TICKS);
        assert Curiosity.canEmitCallout(250, -1, Curiosity.STARTUP_GRACE_TICKS, Curiosity.CALLOUT_COOLDOWN_TICKS);
        assert !Curiosity.canEmitCallout(1000, 250, Curiosity.STARTUP_GRACE_TICKS, Curiosity.CALLOUT_COOLDOWN_TICKS);
        assert Curiosity.canEmitCallout(1650, 250, Curiosity.STARTUP_GRACE_TICKS, Curiosity.CALLOUT_COOLDOWN_TICKS);

        var home=new BlockPos(0,64,0);
        var far=new BlockPos(80,64,0);
        assert Curiosity.shouldAlertDusk("minecraft:overworld", 12500L, true, far, home, false, false, -1L);
        assert !Curiosity.shouldAlertDusk("minecraft:overworld", 12500L, true, new BlockPos(10,64,0), home, false, false, -1L); // Near home
        assert !Curiosity.shouldAlertDusk("minecraft:overworld", 12500L, true, far, home, true, false, -1L); // Bed placed nearby
        assert !Curiosity.shouldAlertDusk("minecraft:overworld", 12500L, true, far, home, false, true, -1L); // Sleeping
        assert !Curiosity.shouldAlertDusk("minecraft:overworld", 12600L, true, far, home, false, false, 0L); // Already alerted today
        assert Curiosity.shouldAlertDusk("minecraft:overworld", 24000L + 12500L, true, far, home, false, false, 0L); // Next evening
        assert !Curiosity.shouldAlertDusk("minecraft:the_nether", 12500L, true, far, home, false, false, -1L);

        // 3) Indexed Survey Curiosity discovery detection + filtering + follow-up intent matching.
        var origin=new BlockPos(0,64,0);
        var worldBlocks=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        // Home chest near base (should be ignored).
        worldBlocks.put(new BlockPos(8,64,0),Blocks.CHEST.defaultBlockState());
        // Completely buried diamond ore (not exposed, should not trigger alert).
        var buriedDiamond=new BlockPos(24,12,0);
        worldBlocks.put(buriedDiamond,Blocks.DEEPSLATE_DIAMOND_ORE.defaultBlockState());
        for (var dir:net.minecraft.core.Direction.values()) {
            worldBlocks.put(buriedDiamond.relative(dir),Blocks.DEEPSLATE.defaultBlockState());
        }
        // Surface rails (should NOT count as underground mineshaft).
        worldBlocks.put(new BlockPos(-36,68,0),Blocks.RAIL.defaultBlockState());
        // Cave chest + nearby iron ore at (48,30,0).
        var caveChest=new BlockPos(48,30,0);
        worldBlocks.put(caveChest,Blocks.CHEST.defaultBlockState());
        worldBlocks.put(caveChest.east(),Blocks.IRON_ORE.defaultBlockState());
        // Spawner at (0,30,-52).
        var spawner=new BlockPos(0,30,-52);
        worldBlocks.put(spawner,Blocks.SPAWNER.defaultBlockState());
        // Village bell at (80,65,80).
        var bell=new BlockPos(80,65,80);
        worldBlocks.put(bell,Blocks.BELL.defaultBlockState());

        var loaded=new HashSet<net.minecraft.world.level.ChunkPos>();
        var sections=new HashMap<net.minecraft.core.SectionPos,Set<Block>>();
        for (int cx=-6;cx<=6;cx++) for (int cz=-6;cz<=6;cz++) loaded.add(new net.minecraft.world.level.ChunkPos(cx,cz));
        for (var e:worldBlocks.entrySet()) {
            sections.computeIfAbsent(net.minecraft.core.SectionPos.of(e.getKey()),k->new HashSet<>()).add(e.getValue().getBlock());
        }
        Survey.ChunkReader reader=new Survey.ChunkReader() {
            @Override public String dimension() { return "minecraft:overworld"; }
            @Override public int minSectionY() { return -4; }
            @Override public int sectionCount() { return 24; }
            @Override public boolean hasChunk(int cx,int cz) { return loaded.contains(new net.minecraft.world.level.ChunkPos(cx,cz)); }
            @Override public boolean isSectionAirOnly(int cx,int cz,int sIdx) {
                return !sections.containsKey(net.minecraft.core.SectionPos.of(cx,minSectionY()+sIdx,cz));
            }
            @Override public boolean sectionMaybeHas(int cx,int cz,int sIdx,java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState> pred) {
                var set=sections.get(net.minecraft.core.SectionPos.of(cx,minSectionY()+sIdx,cz));
                if (set==null) return false;
                for (Block b:set) if (pred.test(b.defaultBlockState())) return true;
                return false;
            }
            @Override public void countSectionBlocks(int cx,int cz,int sIdx,Survey.BlockCounter counter) {
                int sy=minSectionY()+sIdx;
                if (isSectionAirOnly(cx,cz,sIdx)) return;
                int bx=cx<<4, by=sy<<4, bz=cz<<4;
                for (int ly=0;ly<16;ly++) for (int lz=0;lz<16;lz++) for (int lx=0;lx<16;lx++) {
                    var s=worldBlocks.get(new BlockPos(bx+lx,by+ly,bz+lz));
                    if (s!=null && !s.isAir()) counter.accept(s.getBlock(),1);
                }
            }
            @Override public net.minecraft.world.level.block.state.BlockState blockState(int cx,int cz,int sIdx,int lx,int ly,int lz) {
                return worldBlocks.getOrDefault(new BlockPos((cx<<4)+lx,((minSectionY()+sIdx)<<4)+ly,(cz<<4)+lz),Blocks.AIR.defaultBlockState());
            }
            @Override public int surfaceY(int cx,int cz,int lx,int lz) { return 64; }
        };

        var survey=new Survey();
        survey.maintain(reader, origin, 1, 500);
        var alerted=new ArrayList<BlockPos>();
        Curiosity.Discovery d1=Curiosity.detectIndexedDiscovery(survey, reader, origin, home, alerted);
        assert d1!=null && d1.kind().equals("spawner") && d1.pos().equals(spawner);
        assert Curiosity.cardinalDirection(origin, d1.pos()).equals("north");
        alerted.add(d1.pos());

        Curiosity.Discovery d2=Curiosity.detectIndexedDiscovery(survey, reader, origin, home, alerted);
        assert d2!=null && d2.kind().equals("village") && d2.pos().equals(bell);
        alerted.add(d2.pos());

        Curiosity.Discovery d3=Curiosity.detectIndexedDiscovery(survey, reader, origin, home, alerted);
        assert d3!=null && d3.kind().equals("chest") && d3.pos().equals(caveChest);
        assert d3.summary().contains("iron ore and a chest");
        alerted.add(d3.pos());

        assert Curiosity.detectIndexedDiscovery(survey, reader, origin, home, alerted)==null; // Home chest + buried diamond + surface rail skipped!

        assert Curiosity.isFollowUpMarkRequest("yes, mark it");
        assert Curiosity.isFollowUpMarkRequest("guide me there");
        assert !Curiosity.isFollowUpMarkRequest("never mind");
        assert Curiosity.isFollowUpShelterRequest("dig us a quick shelter");
        assert Curiosity.isFollowUpHomeRequest("let's head home");

        String callout=Nim.decodeCallout(Checks.envelope("{\"reply\":\"Wait—I spotted iron ore and a chest just east of here, want me to mark it?\"}"));
        assert callout.contains("iron ore and a chest");
        for (var bad:List.of("{}","{\"reply\":\"/gamemode creative\"}","{\"wrong\":\"hi\"}")) {
            try { Nim.decodeCallout(Checks.envelope(bad)); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {}
        }

        // 4) Unified Autonomy kit skills & offline prep queue (Planner + ProactiveGear + Homestead + HomeChest).
        var planner=Planner.forTests();
        var bag=new SimpleContainer(Backpack.STORAGE_SIZE);
        var gear=new SimpleContainer(Backpack.GEAR_SIZE);
        bag.addItem(new ItemStack(Items.BEEF, 4));
        bag.addItem(new ItemStack(Items.COAL, 4));
        bag.addItem(new ItemStack(Items.STICK, 8));
        bag.addItem(new ItemStack(Items.COBBLESTONE, 12));
        bag.addItem(new ItemStack(Items.IRON_INGOT, 16));
        bag.addItem(new ItemStack(Items.OAK_PLANKS, 12));
        var nearbyOres=Map.of(Blocks.IRON_ORE, 10, Blocks.COAL_ORE, 10, Blocks.OAK_LOG, 10);
        var skills=Autonomy.collectKitSkills(bag, gear, planner, nearbyOres, 12, true, true);
        assert skills.containsKey("UPGRADE_GEAR");
        assert skills.containsKey("COOK_FOOD");
        assert skills.containsKey("STOCK_TORCHES");
        assert skills.containsKey("CRAFT_IRON_PICKAXE");
        assert skills.containsKey("CRAFT_SHIELD");
        assert skills.containsKey("CRAFT_IRON_CHESTPLATE");
        assert skills.containsKey("STORE_EXTRAS");

        var offlineQueue=Autonomy.buildOfflinePrepQueue(bag, gear, planner, nearbyOres, 12, true, true, "prepare us for mining");
        assert !offlineQueue.isEmpty() && offlineQueue.getLast().equals("END");
        assert offlineQueue.size()<=Mind.BUDGET;
        assert offlineQueue.contains("UPGRADE_GEAR") && offlineQueue.contains("COOK_FOOD") && offlineQueue.contains("STOCK_TORCHES");

        var emptyBag=new SimpleContainer(Backpack.STORAGE_SIZE);
        var barren=Map.of(Blocks.STONE, 200);
        var noKit=Autonomy.collectKitSkills(emptyBag, gear, planner, barren, 0, false, false);
        assert !noKit.containsKey("UPGRADE_GEAR") && !noKit.containsKey("COOK_FOOD") && !noKit.containsKey("STORE_EXTRAS");

        System.out.println("Curiosity callouts, follow-ups, Survey discoveries & unified Autonomy checks passed");
    }

    private static void testMobTargetingKai() throws Exception {
        assert Survival.shouldMobPreferKai(25.0, -1.0); // No player target -> target Kai
        assert Survival.shouldMobPreferKai(9.0, 25.0);  // Kai at 3 blocks vs Player at 5 blocks -> prefer Kai
        assert !Survival.shouldMobPreferKai(9.0, 16.0); // Within 1.5-block hysteresis -> avoid flickering
        assert !Survival.shouldMobPreferKai(36.0, 16.0); // Player closer -> keep Player
        assert !Survival.shouldMobPreferKai(-1.0, 16.0);
        assert Survival.findTargetableKai(null, null, 16.0, true) == null;

        ClassLoader cl = Checks.class.getClassLoader();
        Class.forName("companion.mixin.TargetGoalHook", false, cl);
        Class.forName("companion.mixin.SlimeHook", false, cl);
        Class.forName("companion.mixin.ZombieHook", false, cl);
        var conversion = net.minecraft.world.entity.monster.zombie.Zombie.class.getDeclaredMethod(
            "convertVillagerToZombieVillager", net.minecraft.server.level.ServerLevel.class,
            net.minecraft.world.entity.npc.villager.Villager.class);
        assert conversion.getReturnType() == boolean.class && !java.lang.reflect.Modifier.isStatic(conversion.getModifiers());
        assert Kai.blocksZombification(java.util.Set.of("other", Kai.TAG));
        assert !Kai.blocksZombification(java.util.Set.of("Kai"));
        assert !Kai.blocksZombification(java.util.Set.of());
        System.out.println("Kai-only zombie conversion guard and Minecraft method signature passed");
        var mixinsFile = java.nio.file.Path.of("resources/companion.mixins.json");
        if (java.nio.file.Files.exists(mixinsFile)) {
            String json = java.nio.file.Files.readString(mixinsFile);
            assert json.contains("TargetGoalHook") && json.contains("SlimeHook") && json.contains("ZombieHook");
        }

        // Regression test: carrying partial cobblestone (e.g. 5 carried + gather 3 = 8 for Furnace)
        // must respect gatherBaselineCount instead of stopping at 6, and must not place Crafting Table prematurely.
        assert !Expedition.gatherSatisfied(1, 3, true, Items.COBBLESTONE, 3, 6, 5);
        assert !Expedition.gatherSatisfied(2, 3, true, Items.COBBLESTONE, 3, 7, 5);
        assert Expedition.gatherSatisfied(3, 3, true, Items.COBBLESTONE, 3, 8, 5);
        var furnaceBag=new SimpleContainer(8);
        furnaceBag.addItem(new ItemStack(Items.STONE_PICKAXE, 1));
        furnaceBag.addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
        furnaceBag.addItem(new ItemStack(Items.COBBLESTONE, 5));
        var furnacePlan=Planner.forTests().solve(furnaceBag, Items.FURNACE, 1);
        assert furnacePlan.possible() && furnacePlan.gatherTasks().getFirst().needed()==3 && furnacePlan.steps().size()==1;
        var furnaceStep=furnacePlan.steps().getFirst();
        assert !Expedition.shouldPlaceStationBeforeStep(furnaceBag, furnaceStep, false, false);
        furnaceBag.addItem(new ItemStack(Items.COBBLESTONE, 3)); // Reaches 8 total after mining all 3
        assert Expedition.shouldPlaceStationBeforeStep(furnaceBag, furnaceStep, false, false);

        System.out.println("Hostile mob targeting of Kai (goal scan, Slime push damage & target hysteresis) passed");
    }

    private static void testPlayerModel() {
        var root=net.minecraft.client.model.player.PlayerModel.createMesh(
            net.minecraft.client.model.geom.builders.CubeDeformation.NONE,false).getRoot().bake(64,64);
        var model=new KaiRenderer.Model(root);
        var state=new KaiRenderer.State();
        state.speedValue=1;
        state.mainArm=state.attackArm=net.minecraft.world.entity.HumanoidArm.RIGHT;
        state.rightArmPose=KaiRenderer.pose(new ItemStack(Items.DIAMOND_PICKAXE),true,false);
        state.leftArmPose=KaiRenderer.pose(new ItemStack(Items.TORCH),false,false);
        assert state.rightArmPose.name().equals("ITEM") && state.leftArmPose.name().equals("ITEM");
        model.setupAnim(state);
        float idle=model.rightArm.xRot;
        state.attackTime=.35f;
        model.setupAnim(state);
        assert Math.abs(model.rightArm.xRot-idle)>.15f;
        state.attackTime=0;
        state.rightArmPose=KaiRenderer.pose(new ItemStack(Items.BOW),true,false);
        model.setupAnim(state);
        assert model.rightArm.xRot<-1 && model.leftArm.xRot<-1;
        state.rightArmPose=KaiRenderer.pose(ItemStack.EMPTY,true,false);
        state.leftArmPose=KaiRenderer.pose(new ItemStack(Items.SHIELD),false,true);
        model.setupAnim(state);
        assert state.leftArmPose.name().equals("BLOCK") && model.leftArm.xRot<-.4f;
        state.eating=true;
        model.setupAnim(state);
        assert model.rightArm.xRot<-1;
        state.eating=false;
        state.isCrouching=true;
        model.setupAnim(state);
        assert model.body.xRot>.2f;
        var owner=UUID.randomUUID();
        var cue=new HandVisual.Cue(owner,100,Items.COBBLESTONE);
        assert cue.active(owner,104) && !cue.active(owner,112) && !cue.active(UUID.randomUUID(),104);
        try(var in=KaiRenderer.class.getResourceAsStream("/assets/companion_nim/textures/entity/kai.png")) {
            var skin=javax.imageio.ImageIO.read(in);
            assert skin.getWidth()==64 && skin.getHeight()==64;
        } catch(java.io.IOException error) {throw new AssertionError(error);}
        try {
            var dispatcher=net.minecraft.client.renderer.entity.EntityRenderDispatcher.class;
            for(Class<?> input:List.of(net.minecraft.world.entity.Entity.class,net.minecraft.client.renderer.entity.state.EntityRenderState.class))
                assert dispatcher.getDeclaredMethod("getRenderer",input).getReturnType()==net.minecraft.client.renderer.entity.EntityRenderer.class;
            assert net.minecraft.client.renderer.entity.VillagerRenderer.class.getDeclaredConstructor(
                net.minecraft.client.renderer.entity.EntityRendererProvider.Context.class)!=null;
            var living=net.minecraft.world.entity.LivingEntity.class;
            assert living.getDeclaredMethod("updateSwingTime").getReturnType()==void.class;
            assert living.getDeclaredMethod("tick").getReturnType()==void.class;
        } catch(ReflectiveOperationException error){throw new AssertionError(error);}
        System.out.println("Kai player mesh, skin, tool swing, bow, shield, food, crouch and hand expiry passed");
    }

    private static void testVoxelBuild() {
        String request="Build a 7x5x9 glass airship with twin gold wings, a hollow cabin, and a front opening.";
        assert Speech.spoken(request).equals(new Speech.Intent("build",request));
        assert Speech.spoken("Build a tower without glass").action().equals("build");
        assert !Speech.spoken("Don't build a tower without glass").action().equals("build");
        String brief="""
            {"title":"Airship","size":[8,8,8],"parts":[{"id":"body","goal":"glass cabin"},
              {"id":"wings","goal":"two gold wings"},{"id":"exit","goal":"opening"}]}
            """;
        String map="""
            {"body":[["hollow","glass",1,0,0,5,4,8]],
             "wings":[["box","gold_block",0,2,2,0,2,6,2,6,0,0]],
             "exit":[["box","air",3,1,8,3,2,8]]}
            """;
        assert Architect.clean("{\"k\":\"a,]b\", \"v\":[[1,] [2],],}").equals("{\"k\":\"a,]b\", \"v\":[[1] ,[2]]}");
        String fortress="Build a 35x20x35 medieval fortress with four round watchtowers, walls, a gate and red roofs.";
        String castleBrief="""
            {"title":"Keep","size":[35,20,35],"parts":[{"id":"walls","goal":"stone walls"},
            {"id":"towers","goal":"four round towers"},{"id":"roof","goal":"red roofs"},{"id":"gate","goal":"front opening"}]}
            """;
        String prefix="""
            {"walls":[["walls","stone_bricks",3,0,3,31,6,31]],
            "towers":[["ring","stone_bricks",0,0,0,6,12,6,2,28,0,0],["ring","stone_bricks",0,0,28,6,12,34,2,28,0,0]],
            "roof":[["cone","red_concrete",0,13,0,6,19,6],["cone","red_
            """;
        String tail="""
            {"roof":[["cone","red_concrete",0,13,0,6,19,6,2,28,0,0],["cone","red_concrete",0,13,28,6,19,34,2,28,0,0]],
             "gate":[["box","air",16,0,31,18,4,31]]}
            """;
        var truncated=new Gson().toJson(Map.of("choices",List.of(Map.of("finish_reason","length","message",Map.of("content",prefix)))));
        var rounds=new ArrayList<String>();
        var castle=Architect.plan(fortress,"creative",(q,budget)->{
            rounds.add(q);
            return java.util.concurrent.CompletableFuture.completedFuture(switch(rounds.size()){
                case 1 -> castleBrief;
                case 2 -> truncated;
                case 3 -> {
                    assert q.contains("ONLY these remaining keys [roof, gate]") && budget==8192;
                    assert !q.contains("red_concrete") && q.contains("stone_bricks");
                    yield envelope(tail);
                }
                default -> throw new AssertionError();
            }).thenApply(text->rounds.size()==1?text:Nim.architectAnswer(text));
        },()->false).join();
        assert rounds.size()==3 && castle.coverage().size()==4 && castle.at(17,2,31).isAir();
        for(int x:new int[]{3,31}) for(int z:new int[]{3,31})
            assert castle.at(x,19,z).is(Blocks.RED_CONCRETE);
        var broken=prefix.replace("ring","bad_shape");
        var draftCalls=new ArrayList<String>();
        var retryPlan=Architect.plan(fortress,"creative",(q,budget)->{
            draftCalls.add(q);
            return java.util.concurrent.CompletableFuture.completedFuture(switch(draftCalls.size()){
                case 1 -> castleBrief;
                case 2 -> broken;
                case 3 -> {
                    assert q.contains("Already drawn") && !q.contains("bad_shape");
                    yield "{\"towers\":[[\"ring\",\"stone_bricks\",0,0,0,6,12,6]],"+tail.strip().substring(1);
                }
                default -> throw new AssertionError();
            });
        },()->false).join();
        assert retryPlan.coverage().size()==4;
        for(String invalid:List.of("{}",prefix,"{\"walls\":[]}")) {
            var callsForBadTail=new ArrayList<String>();
            try {
                Architect.plan(fortress,"creative",(q,budget)->{
                    callsForBadTail.add(q);
                    return java.util.concurrent.CompletableFuture.completedFuture(switch(callsForBadTail.size()) {
                        case 1 -> envelope(castleBrief);
                        case 2 -> truncated;
                        case 3 -> envelope(invalid);
                        default -> throw new AssertionError();
                    }).thenApply(Nim::architectAnswer);
                },()->false).join();
                throw new AssertionError();
            } catch(java.util.concurrent.CompletionException expected) {
                assert expected.getCause() instanceof VoxelPlan.Invalid && callsForBadTail.size()==3;
            }
        }
        System.out.println("Fortress map continuation, four towers, overlap rejection and call cap passed");
        for (int stage=1;stage<=3;stage++) {
            final int badStage=stage;
            var requests=new ArrayList<String>();
            var recovered=Architect.plan(request,"creative",(q,budget)->{
                requests.add(q);
                if(requests.size()==1 && badStage==3)
                    return java.util.concurrent.CompletableFuture.failedFuture(new VoxelPlan.Invalid("truncated response"));
                if(badStage!=3 && requests.size()==badStage)
                    return java.util.concurrent.CompletableFuture.completedFuture("{\"parts\":[");
                return java.util.concurrent.CompletableFuture.completedFuture(budget==2200?brief:map);
            },()->false).join();
            assert recovered.count()==170 && requests.size()==3;
        }
        try {
            Nim.architectAnswer("{\"choices\":[{\"finish_reason\":\"length\"}]}");
            throw new AssertionError();
        } catch(VoxelPlan.Invalid e) {assert e.getMessage().contains("token limit");}
        var attempts=new ArrayList<String>();
        try {
            Architect.plan(request,"",(q,b)->{
                attempts.add(q);
                return java.util.concurrent.CompletableFuture.completedFuture(attempts.size()==2?brief:"{\"a\":[");
            },()->false).join();
            throw new AssertionError();
        } catch(java.util.concurrent.CompletionException e) {
            assert attempts.size()==3 && e.getCause().getMessage().contains("3D map");
        }
        assert Speech.spoken("build the saved farm").action().equals("build");
        var farm=Architect.savedFarm();
        assert farm.at(22,1,16).isAir() && farm.at(22,2,16).isAir() && farm.at(22,5,10).is(Blocks.OAK_PLANKS);
        assert farm.at(3,0,33).is(Blocks.BLUE_STAINED_GLASS) && farm.at(3,1,33).isAir();
        var farmBuild=new MappedBuild(farm,BlockPos.ZERO,net.minecraft.core.Direction.SOUTH);
        var placed=new HashMap<BlockPos,Block>();
        var land=new MappedBuild.World(){
            public boolean matches(Builder.BuildStep step){return placed.get(step.pos())==step.primaryBlock();}
            public String place(Builder.BuildStep step){
                assert placed.put(step.pos(),step.primaryBlock())==null;
                return null;
            }
        };
        farmBuild.advance(land,new SimpleContainer(36),true,2*farm.count());
        assert farmBuild.done() && placed.size()==farm.count();
        System.out.println("JSON recovery and saved farm verified: "+placed.size()+" blocks");
        var calls=new ArrayList<String>();
        var plan=Architect.plan(request,"creative",(q,budget)->{
            assert q.contains(request);
            calls.add(q);
            return java.util.concurrent.CompletableFuture.completedFuture(switch(calls.size()){
                case 1 -> brief;
                case 2 -> map.replace("gold_block","tnt");
                case 3 -> map;
                default -> throw new AssertionError();
            });
        },()->false).join();
        assert calls.size()==3 && calls.getLast().contains("tnt");
        assert plan.at(3,1,8).isAir() && plan.at(3,2,4).isAir() && plan.at(3,3,8).is(Blocks.GLASS);
        assert plan.materials().get(Blocks.GOLD_BLOCK)==10 && plan.count()==170;
        for(String invalid:List.of(map.replace("gold_block","lava"),map.replace("2,6,0,0","2,7,0,0"),
                map.replace("exit","other"),map.replace("hollow","fake"),map.replace("3,1,8","3,1,7").replace("3,2,8","3,2,7"))) {
            try { VoxelPlan.compile(plan.brief,invalid); throw new AssertionError(invalid); }
            catch(VoxelPlan.Invalid expected) {}
        }
        try {
            Architect.plan(request,"",(q,b)->{
                assert !q.contains("approved brief");
                return java.util.concurrent.CompletableFuture.completedFuture(brief);
            },()->true).join();
            throw new AssertionError();
        } catch(java.util.concurrent.CompletionException | java.util.concurrent.CancellationException expected) {}
        var center=new BlockPos(100,64,-20);
        for(var facing:net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var job=new MappedBuild(plan,center,facing);
            var bag=new SimpleContainer(9);
            var grid=new HashMap<BlockPos,Block>();
            var world=new MappedBuild.World(){
                boolean blocked,occupied;
                public boolean occupied(Builder.BuildStep step){return occupied;}
                public boolean matches(Builder.BuildStep step){return grid.get(step.pos())==step.primaryBlock();}
                public String place(Builder.BuildStep step){
                    if(blocked) return "blocked";
                    assert grid.put(step.pos(),step.primaryBlock())==null;
                    return null;
                }
            };
            job.advance(world,bag,false,12);
            assert job.missing==Blocks.GLASS && grid.isEmpty();
            for(var e:plan.materials().entrySet()) {
                int n=e.getValue();
                while(n>0){bag.addItem(new ItemStack(e.getKey(),Math.min(n,64)));n-=64;}
            }
            world.occupied=true;
            job.advance(world,bag,false,12);
            assert job.index==0 && job.occupied!=null && job.failure==null && bag.countItem(Items.GLASS)==160;
            world.occupied=false;
            world.blocked=true;
            var failed=new MappedBuild(plan,center,facing);
            failed.advance(world,bag,false,1);
            assert failed.failure!=null && failed.index==0 && bag.countItem(Items.GLASS)==160;
            world.blocked=false;
            job.advance(world,bag,false,plan.count());
            assert !job.done() && bag.isEmpty() && grid.size()==plan.count();
            assert !grid.containsKey(center.relative(facing,4).above());
            assert grid.get(center.relative(facing,4).above(3))==Blocks.GLASS;
            job.advance(world,bag,false,plan.count());
            assert job.done();
            var damaged=new MappedBuild(plan,center,facing);
            damaged.advance(world,bag,true,plan.count());
            grid.clear();
            damaged.advance(world,bag,true,plan.count());
            assert !damaged.done() && damaged.failure!=null;
        }
        var curved=Architect.parse("a monument","""
            {"title":"Monument","size":[11,11,11],"parts":[{"id":"shape","goal":"shape test"}]}
            """);
        for(String kind:List.of("oval","shell","pyramid","cone","line","cylinder","ring","walls")) {
            var volume=VoxelPlan.compile(curved,"""
                {"shape":[["%s","stone",0,0,0,10,10,10]]}
                """.formatted(kind));
            assert volume.count()>=11 && volume.count()<1331;
            if(kind.equals("line")) assert volume.count()==11 && volume.at(5,5,5).is(Blocks.STONE);
            if(kind.equals("shell") || kind.equals("ring")) assert volume.at(5,5,5).isAir();
        }
        // Regression from a saved NIM response: inclusive top plane, reversed front, blocked entry.
        var sample=Architect.plan("Build a 13x9x11 house with a front doorway and a central sea lantern.",
            "creative",(q,budget)->java.util.concurrent.CompletableFuture.completedFuture(budget==2200?"""
            {"title":"House","size":[13,11,9],"parts":[{"id":"walls","goal":"shell"},
            {"id":"roof","goal":"glass"},{"id":"door","goal":"front"},{"id":"light","goal":"central"}]}
            """:"""
            {"walls":[["hollow","quartz_block",0,0,0,12,7,10]],"roof":[["box","blue_glass",0,9,0,12,9,10]],
            "door":[["box","oak_planks",5,0,0,7,3,1]],"light":[["box","sea_lantern",5,9,4,7,9,6]]}
            """),()->false).join();
        assert sample.at(6,8,5).is(Blocks.SEA_LANTERN) && sample.materials().get(Blocks.SEA_LANTERN)==1;
        assert sample.at(6,8,6).is(Blocks.BLUE_STAINED_GLASS);
        assert sample.at(6,1,10).isAir() && sample.at(6,2,10).isAir() && sample.at(6,0,10).is(Blocks.QUARTZ_BLOCK);

        // Regression from real in-game logs: block name in shape slot, tiny starter-house height,
        // bed/door/water/oak_table/lantern/trapdoor, extra category token, plural key mismatch,
        // floating lantern/torch fallback, and previous-draft JSON passed on complete validation retry.
        var starter=Architect.plan("Build a simple starter house with 2 beds, a door, table, lantern and farm.",
            "creative",(q,budget)->java.util.concurrent.CompletableFuture.completedFuture(budget==2200?"""
            {"title":"Starter","size":[10,8,10],"parts":[{"id":"shell","goal":"walls"},{"id":"roof","goal":"roof"},
            {"id":"door","goal":"front"},{"id":"beds","goal":"beds"},{"id":"table","goal":"table"},
            {"id":"light","goal":"light"},{"id":"farm","goal":"farm"}]}
            """:"""
            {"shell":[["hollow","oak_planks",0,0,0,9,6,9]],
             "roof":[["box","spruce_planks",0,7,0,9,8,9]],
             "door":[["oak_door","oak_door",4,1,9,4,2,9]],
             "beds":[["box","bed",2,1,2,2,1,3],["box","bed",6,1,2,6,1,3]],
             "table":[["box","oak_table",4,1,4,4,1,4]],
             "light":[["box","lantern",5,1,5,5,1,5],["box","lantern",5,4,5,5,4,5]],
             "farm":[["box","water",1,0,1,2,0,2],["box","trapdoor","oak_trapdoor",3,1,1,3,1,1]]}
            """),()->false).join();
        assert starter.brief.height()==12;
        assert starter.materials().getOrDefault(Blocks.OAK_DOOR,0)==1;
        assert starter.materials().getOrDefault(Blocks.RED_BED,0)==2;
        assert starter.materials().getOrDefault(Blocks.OAK_TRAPDOOR,0)==1;
        assert starter.materials().getOrDefault(Blocks.BLUE_STAINED_GLASS,0)==4;
        assert starter.materials().getOrDefault(Blocks.SEA_LANTERN,0)>=1;
        var starterSteps=starter.steps(BlockPos.ZERO,net.minecraft.core.Direction.SOUTH);
        long doorSteps=starterSteps.stream().filter(s->s.multi()==Builder.MultiKind.DOOR).count();
        long bedSteps=starterSteps.stream().filter(s->s.multi()==Builder.MultiKind.BED).count();
        assert doorSteps==1 && bedSteps==2 && starterSteps.size()==starter.count();
        assert Architect.clean("{\"a\":[[\"box\",\"stone\",0,0,0,1,1,1]] \"b\":[[\"box\",\"stone\",0,0,0,1,1,1]]}")
            .equals("{\"a\":[[\"box\",\"stone\",0,0,0,1,1,1]] ,\"b\":[[\"box\",\"stone\",0,0,0,1,1,1]]}");
        var normalizedKeys=Architect.normalizeMap(
            Architect.parse("a 9x9x9 box","{\"title\":\"T\",\"size\":[9,9,9],\"parts\":[{\"id\":\"window\",\"goal\":\"g\"},{\"id\":\"roof\",\"goal\":\"r\"}]}"),
            "{\"windows\":[[\"box\",\"blue_glass_pane\",0,2,0,1,3,0]],\"Roof\":[[\"box\",\"oak_planks\",0,9,0,8,9,8]]}");
        var normPlan=VoxelPlan.compile(
            Architect.parse("a 9x9x9 box","{\"title\":\"T\",\"size\":[9,9,9],\"parts\":[{\"id\":\"window\",\"goal\":\"g\"},{\"id\":\"roof\",\"goal\":\"r\"}]}"),
            normalizedKeys);
        assert normPlan.at(0,2,0).is(Blocks.BLUE_STAINED_GLASS_PANE) && normPlan.at(0,8,0).is(Blocks.OAK_PLANKS);
        var retryEcho=new ArrayList<String>();
        Architect.plan("Build a 10x10x10 house.","creative",(q,budget)->{
            retryEcho.add(q);
            return java.util.concurrent.CompletableFuture.completedFuture(switch(retryEcho.size()) {
                case 1 -> "{\"title\":\"H\",\"size\":[10,10,10],\"parts\":[{\"id\":\"walls\",\"goal\":\"w\"},{\"id\":\"farm\",\"goal\":\"f\"}]}";
                case 2 -> "{\"walls\":[[\"walls\",\"oak_planks\",0,0,0,9,5,9]],\"farm\":[[\"box\",\"moss_block\",15,0,15,18,0,18]]}";
                case 3 -> "{\"walls\":[[\"walls\",\"oak_planks\",0,0,0,9,5,9]],\"farm\":[[\"box\",\"moss_block\",1,0,1,4,0,4]]}";
                default -> throw new AssertionError();
            });
        },()->false).join();
        assert retryEcho.size()==3 && retryEcho.getLast().contains("15,0,15") && retryEcho.getLast().contains("farm exceeds");
        // Unloaded chunk during MappedBuild inspection pauses without failing.
        var pausedBuild=new MappedBuild(plan,center,net.minecraft.core.Direction.SOUTH);
        var pausedGrid=new HashMap<BlockPos,Block>();
        var pausedWorld=new MappedBuild.World(){
            boolean isLoaded=true;
            public boolean loaded(Builder.BuildStep s){return isLoaded;}
            public boolean matches(Builder.BuildStep s){return isLoaded && pausedGrid.get(s.pos())==s.primaryBlock();}
            public String place(Builder.BuildStep s){pausedGrid.put(s.pos(),s.primaryBlock());return null;}
        };
        pausedBuild.advance(pausedWorld,new SimpleContainer(36),true,plan.count());
        pausedWorld.isLoaded=false;
        pausedBuild.advance(pausedWorld,new SimpleContainer(36),true,10);
        assert pausedBuild.failure==null && !pausedBuild.done();
        pausedWorld.isLoaded=true;
        pausedBuild.advance(pausedWorld,new SimpleContainer(36),true,plan.count());
        assert pausedBuild.done();
        // Crop aliases (carrot/potato/beetroot) from live logs + uneven/wet site scoring helpers.
        var cropBrief=Architect.parse("a 9x9x9 farm","{\"title\":\"F\",\"size\":[9,9,9],\"parts\":[{\"id\":\"farm\",\"goal\":\"crops\"}]}");
        var cropNorm=Architect.normalizeMap(cropBrief,
            "{\"farm\":[[\"box\",\"carrot\",0,0,0,2,0,2],[\"box\",\"potato\",3,0,0,5,0,2],[\"box\",\"beetroot\",6,0,0,8,0,2]]}");
        var cropPlan=VoxelPlan.compile(cropBrief,cropNorm);
        assert cropPlan.materials().getOrDefault(Blocks.HAY_BLOCK,0)==27;
        assert MappedBuild.medianHeight(new int[]{64,65,65,72,50})==65;
        int flatScore=MappedBuild.scoreSite(new int[]{64,64,65,64},64,0,0,0);
        int wetScore=MappedBuild.scoreSite(new int[]{64,64,64,64},64,2,0,0);
        int lavaScore=MappedBuild.scoreSite(new int[]{64,64,64,64},64,0,1,0);
        assert flatScore<wetScore && wetScore<lavaScore;
        // Solid-box walls auto-convert to hollow/walls with open interior, quoted coords / trailing nulls / nested op normalize,
        // and genuinely solid houses fail checkEnterableInterior and retry.
        var solidWallsBrief=Architect.parse("Build a 10x10x10 starter house.",
            "{\"title\":\"Boxy\",\"size\":[10,10,10],\"parts\":[{\"id\":\"floor\",\"goal\":\"f\"},{\"id\":\"walls\",\"goal\":\"w\"},{\"id\":\"roof\",\"goal\":\"r\"},{\"id\":\"interior\",\"goal\":\"i\"}]}");
        var solidWallsNorm=Architect.normalizeMap(solidWallsBrief,
            "{\"floor\":[[\"box\",\"oak_planks\",\"0\",\"0\",\"0\",\"9\",\"0\",\"9\",null,null,null,null]],"
            +"\"walls\":[[[\"box\",\"oak_planks\",0,1,0,9,5,9]]],"
            +"\"roof\":[[\"box\",\"spruce_planks\",0,6,0,9,6,9]],"
            +"\"interior\":[[\"box\",\"crafting_table\",2,1,2,2,1,2],[\"box\",\"furnace\",3,1,2,3,1,2]]}");
        var hollowFixed=VoxelPlan.compile(solidWallsBrief,solidWallsNorm);
        assert hollowFixed.at(5,2,5).isAir() && hollowFixed.at(0,2,5).is(Blocks.OAK_PLANKS);
        assert hollowFixed.at(2,1,2).is(Blocks.CRAFTING_TABLE) && hollowFixed.at(3,1,2).is(Blocks.FURNACE);
        assert hollowFixed.checkEnterableInterior("Build a 10x10x10 starter house.")==null;
        var solidRetry=new ArrayList<String>();
        var hollowed=Architect.plan("Build a 10x10x10 starter house.","creative",(q,budget)->{
            solidRetry.add(q);
            return java.util.concurrent.CompletableFuture.completedFuture(switch(solidRetry.size()) {
                case 1 -> "{\"title\":\"H\",\"size\":[10,10,10],\"parts\":[{\"id\":\"foundation\",\"goal\":\"f\"},{\"id\":\"interior\",\"goal\":\"i\"}]}";
                case 2 -> "{\"foundation\":[[\"box\",\"oak_planks\",0,0,0,9,9,9]],\"interior\":[[\"box\",\"air\",4,1,9,4,2,9]]}";
                case 3 -> "{\"foundation\":[[\"box\",\"oak_planks\",0,0,0,9,0,9],[\"walls\",\"oak_planks\",0,1,0,9,5,9],[\"box\",\"spruce_planks\",0,6,0,9,6,9]],\"interior\":[[\"box\",\"oak_door\",4,1,9,4,2,9],[\"box\",\"crafting_table\",2,1,2,2,1,2]]}";
                default -> throw new AssertionError();
            });
        },()->false).join();
        assert solidRetry.size()==3 && solidRetry.getLast().contains("Structure is solid");
        assert hollowed.at(5,2,5).isAir() && hollowed.at(2,1,2).is(Blocks.CRAFTING_TABLE);
        System.out.println("3D blueprint planning, repair, cancellation, rotations, supply pauses and verification passed");
    }

    private static void testBaseBuilder() {
        // 1) Chat & slash command routing + preservation of item crafts and dusk shelter.
        assert Speech.spoken("build us an impressive base").action().equals("build");
        assert Speech.spoken("make me a beautiful castle").action().equals("build");
        assert Speech.spoken("build a watchtower").action().equals("build");
        assert Speech.spoken("build a fountain").action().equals("build");
        assert Speech.spoken("build a cherry blossom pagoda").action().equals("build");
        assert Speech.spoken("build a desert dome observatory").action().equals("build");
        assert Speech.spoken("build a greenhouse").action().equals("build");
        assert Speech.slash("build castle").equals(new Speech.Intent("build","castle"));
        assert Speech.slash("build").equals(new Speech.Intent("build","base"));
        assert Speech.spoken("build a furnace").action().equals("ask");
        assert Order.parse("build a furnace").blockQuery().equals("minecraft:furnace");
        assert Speech.spoken("build us a quick shelter").action().equals("build");
        assert Order.allowNimDecision("build a fountain", new Nim.Decision(Nim.Action.BUILD, "On it!", "fountain plaza", 0));
        assert !Order.allowNimDecision("don't build a fountain", new Nim.Decision(Nim.Action.BUILD, "On it!", "fountain", 0));

        // 2) Style selection & Autonomy BUILD_BASE offering.
        assert Builder.parseStyle("build a cozy cabin")==Builder.Style.TIMBER_LODGE;
        assert Builder.parseStyle("make a stone fortress")==Builder.Style.FORTIFIED_KEEP;
        assert Builder.parseStyle("build a tall lookout tower")==Builder.Style.WATCHTOWER;
        var planner=Planner.forTests();
        var empty=new SimpleContainer(Backpack.STORAGE_SIZE);
        var gear=new SimpleContainer(Backpack.GEAR_SIZE);
        var kit=Autonomy.collectKitSkills(empty, gear, planner, null, 0, false, false);
        assert kit.containsKey("BUILD_BASE");
        var buildQueue=Autonomy.buildOfflinePrepQueue(empty, gear, planner, null, 0, false, false, "build us a cozy base");
        assert buildQueue.contains("BUILD_BASE") && buildQueue.getLast().equals("END");

        // 3) Structural & functional validation across all 3 architectural styles & 4 facing rotations.
        BlockPos origin=new BlockPos(100, 64, -50);
        for (Builder.Style style:Builder.Style.values()) {
            for (net.minecraft.core.Direction front:net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var steps=Builder.generateBlueprint(style, origin, front);
                assert steps.size()>=200 : "Expected substantial blueprint for "+style;
                var occupied=new HashSet<BlockPos>();
                int doors=0, doubleChests=0, furnaces=0, tables=0, beds=0, stairs=0, glass=0, lights=0;
                int prevPhase=-1;
                var posToStep=new HashMap<BlockPos, Builder.BuildStep>();
                for (var s:steps) {
                    assert s.phase().ordinal()>=prevPhase : "Phases must be strictly ordered";
                    prevPhase=s.phase().ordinal();
                    assert occupied.add(s.pos()) : "Duplicate coordinate at "+s.pos();
                    posToStep.put(s.pos(), s);
                    if (s.multi()==Builder.MultiKind.DOOR) {
                        doors++;
                        assert occupied.add(s.pos().above()) : "Blocked door upper half in "+style;
                    } else if (s.multi()==Builder.MultiKind.BED) {
                        beds++;
                        assert occupied.add(s.pos().relative(s.worldFacing())) : "Blocked bed head in "+style;
                    } else if (s.multi()==Builder.MultiKind.DOUBLE_CHEST) {
                        doubleChests++;
                        assert occupied.add(s.pos().relative(s.worldFacing().getClockWise())) : "Blocked double chest partner in "+style;
                    }
                    if (s.primaryBlock() instanceof net.minecraft.world.level.block.AbstractFurnaceBlock) furnaces++;
                    if (s.primaryBlock()==Blocks.CRAFTING_TABLE) tables++;
                    if (s.primaryBlock() instanceof net.minecraft.world.level.block.StairBlock) stairs++;
                    if (s.primaryBlock()==Blocks.GLASS_PANE || s.primaryBlock() instanceof net.minecraft.world.level.block.StainedGlassPaneBlock) glass++;
                    if (s.roleTag().equals("light")) lights++;
                }
                assert doors>=1 && doubleChests>=1 && furnaces>=2 && tables>=1 && beds>=2 && stairs>=8 && glass>=4 && lights>=3
                    : "Missing required utility/decor in "+style;
                // Ensure every Double Chest has open air above both halves and every Torch/Lantern has valid support.
                for (var s:steps) {
                    if (s.multi()==Builder.MultiKind.DOUBLE_CHEST) {
                        assert !posToStep.containsKey(s.pos().above()) : "Solid block above left chest in "+style;
                        assert !posToStep.containsKey(s.pos().relative(s.worldFacing().getClockWise()).above()) : "Solid block above right chest in "+style;
                    }
                    if (s.primaryBlock()==Blocks.WALL_TORCH) {
                        net.minecraft.core.Direction facing=s.state().getValue(net.minecraft.world.level.block.WallTorchBlock.FACING);
                        assert posToStep.containsKey(s.pos().relative(facing.getOpposite())) : "Unsupported wall torch in "+style+" at "+s.pos();
                    }
                    if (s.primaryBlock()==Blocks.LANTERN) {
                        boolean hanging=s.state().getValue(net.minecraft.world.level.block.LanternBlock.HANGING);
                        BlockPos sup=hanging ? s.pos().above() : s.pos().below();
                        assert posToStep.containsKey(sup) : "Unsupported lantern (hanging="+hanging+") in "+style+" at "+s.pos();
                    }
                }
            }
        }

        // 4) Survival material estimates & on-demand architectural crafting.
        var emptyNeeds=Builder.estimateCoreNeeds(Builder.Style.TIMBER_LODGE, empty);
        assert emptyNeeds.logsNeeded()==24 && emptyNeeds.stoneNeeded()==96 && emptyNeeds.coalNeeded()==4;
        empty.addItem(new ItemStack(Items.OAK_LOG, 12));
        empty.addItem(new ItemStack(Items.COBBLESTONE, 40));
        empty.addItem(new ItemStack(Items.COAL, 4));
        var partialNeeds=Builder.estimateCoreNeeds(Builder.Style.TIMBER_LODGE, empty);
        assert partialNeeds.logsNeeded()==12 && partialNeeds.stoneNeeded()==56 && partialNeeds.coalNeeded()==0;

        var craftBag=new SimpleContainer(16);
        craftBag.addItem(new ItemStack(Items.OAK_LOG, 12));
        craftBag.addItem(new ItemStack(Items.COBBLESTONE, 16));
        craftBag.addItem(new ItemStack(Items.COAL, 2));
        craftBag.addItem(new ItemStack(Items.WHITE_WOOL, 3));
        assert Builder.tryCraftOnDemand(craftBag, Blocks.OAK_STAIRS) && craftBag.countItem(Items.OAK_STAIRS)==4;
        assert Builder.tryCraftOnDemand(craftBag, Blocks.OAK_DOOR) && craftBag.countItem(Items.OAK_DOOR)==3;
        assert Builder.tryCraftOnDemand(craftBag, Blocks.CHEST) && craftBag.countItem(Items.CHEST)==1;
        assert Builder.tryCraftOnDemand(craftBag, Blocks.CRAFTING_TABLE) && craftBag.countItem(Items.CRAFTING_TABLE)==1;
        assert Builder.tryCraftOnDemand(craftBag, Blocks.FURNACE) && craftBag.countItem(Items.FURNACE)==1;
        assert Builder.tryCraftOnDemand(craftBag, Blocks.COBBLESTONE_STAIRS) && craftBag.countItem(Items.COBBLESTONE_STAIRS)==4;
        assert Builder.tryCraftOnDemand(craftBag, Blocks.TORCH) && craftBag.countItem(Items.TORCH)==4;
        assert Builder.tryCraftOnDemand(craftBag, Blocks.WHITE_BED) && Wingman.hasAnyBed(craftBag);

        // 5) Dynamic AI architectural specs: NIM JSON decoder (sanitization & bounds) + biome/prompt fallback + all roofs/wings/ops.
        String sampleAiJson = """
            {
              "title": "Sakura Cliffside Citadel",
              "wood": "cherry",
              "stone": "deepslate_bricks",
              "accent": "dark_oak",
              "color": "pink",
              "roof": "pagoda",
              "width": 12,
              "depth": 9,
              "floors": 2,
              "porch": true,
              "chimney": true,
              "wing": "library",
              "towerCorner": "front_right",
              "yard": "garden_fountain",
              "utilities": ["double_chest", "furnaces", "smoker", "blast_furnace", "crafting_table", "beds", "enchanting", "anvil", "brewing", "bookshelves"],
              "ops": [
                {"op": "fill", "dx1": -1, "dy1": 1, "dz1": 0, "dx2": 0, "dy2": 1, "dz2": 0, "block": "pink_glazed_terracotta"},
                {"op": "set", "dx1": 0, "dy1": 2, "dz1": 0, "block": "sea_lantern"},
                {"op": "set", "dx1": 1, "dy1": 1, "dz1": 1, "block": "tnt"},
                {"op": "set", "dx1": 2, "dy1": 1, "dz1": 1, "block": "bedrock"},
                {"op": "set", "dx1": 2, "dy1": 99, "dz1": 99, "block": "amethyst_block"}
              ]
            }
            """;
        var aiDesign = Builder.decodeDesign(sampleAiJson);
        assert aiDesign.title().equals("Sakura Cliffside Citadel");
        assert aiDesign.wood().equals("cherry") && aiDesign.stone().equals("deepslate_bricks") && aiDesign.color().equals("pink");
        assert aiDesign.roof().equals("pagoda") && aiDesign.wing().equals("library") && aiDesign.towerCorner().equals("front_right");
        assert aiDesign.width() == 13 : "Even width 12 should round up to odd 13, got " + aiDesign.width();
        assert aiDesign.depth() == 9 && aiDesign.floors() == 2;
        assert aiDesign.ops().stream().noneMatch(o -> o.blockId().equals("tnt") || o.blockId().equals("bedrock"))
            : "Unsafe custom blocks like tnt/bedrock must be stripped";
        assert aiDesign.ops().size() == 3 : "Expected 3 safe custom ops (fill + 2 set), got " + aiDesign.ops().size();
        assert aiDesign.ops().getLast().dy1() == 20 && aiDesign.ops().getLast().dz1() == 14 : "Custom op bounds must be clamped";

        boolean rejectedBadJson = false;
        try {
            Builder.decodeDesign("{not valid json");
        } catch (RuntimeException expected) {
            rejectedBadJson = true;
        }
        assert rejectedBadJson : "Invalid AI design JSON must fail cleanly";

        var cherryFallback = Builder.fallbackDesign("build an enchanting villa with brewing", "minecraft:cherry_grove", empty);
        assert cherryFallback.wood().equals("cherry") && cherryFallback.roof().equals("pagoda")
            && cherryFallback.utilities().contains("enchanting") && cherryFallback.utilities().contains("brewing");

        var desertFallback = Builder.fallbackDesign("build a desert observatory base", "minecraft:desert", empty);
        assert desertFallback.stone().equals("sandstone") && desertFallback.roof().equals("dome");

        var fortressFallback = Builder.fallbackDesign("huge spruce fortress with forge and enchanting", "minecraft:taiga", empty);
        assert fortressFallback.wood().equals("spruce") && fortressFallback.roof().equals("battlement")
            && fortressFallback.wing().equals("forge") && fortressFallback.width() >= 13
            && fortressFallback.towerCorner().equals("front_right");

        var dynamicRoofs = List.of("gabled", "pagoda", "battlement", "dome", "flat_modern", "spire");
        var dynamicWings = List.of("greenhouse", "forge", "library", "armory", "stables", "none");
        var dynamicYards = List.of("lantern_path", "garden_fountain", "perimeter_fence", "none", "lantern_path", "none");
        for (int i = 0; i < dynamicRoofs.size(); i++) {
            var spec = new Builder.Design(
                "Dynamic Test " + i,
                i == 0 ? "cherry" : i == 1 ? "spruce" : i == 2 ? "bamboo" : i == 3 ? "warped" : i == 4 ? "dark_oak" : "pale_oak",
                i == 0 ? "stone_bricks" : i == 1 ? "deepslate_bricks" : i == 2 ? "blackstone" : i == 3 ? "sandstone" : i == 4 ? "quartz" : "mud_bricks",
                "oak",
                i == 0 ? "pink" : i == 1 ? "blue" : "cyan",
                dynamicRoofs.get(i),
                11,
                9,
                i == 5 ? 3 : 2,
                i % 2 == 0,
                i == 0 || i == 4,
                dynamicWings.get(i),
                i % 2 == 1 ? "back_left" : "front_right",
                dynamicYards.get(i),
                Set.of("double_chest", "furnaces", "smoker", "blast_furnace", "crafting_table", "beds", "enchanting", "anvil", "brewing", "bookshelves"),
                List.of(
                    new Builder.DesignOp("pillar", 6, 0, 5, 6, 3, 5, "amethyst_block"),
                    new Builder.DesignOp("lantern", 0, 2, 0, 0, 2, 0, "lantern"),
                    new Builder.DesignOp("set", 0, 1, 0, 0, 1, 0, "amethyst_block"),
                    new Builder.DesignOp("fill", -1, 0, -1, 1, 0, 1, "polished_deepslate")
                )
            );
            for (net.minecraft.core.Direction front : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var dynSteps = Builder.generateBlueprint(spec, origin, front);
                assert dynSteps.size() >= 250 : "Expected rich AI blueprint for " + spec.roof() + "/" + spec.wing();
                var dynOccupied = new HashSet<BlockPos>();
                var dynMap = new HashMap<BlockPos, Builder.BuildStep>();
                int dChests = 0, dFurnaces = 0, dTables = 0, dBeds = 0, dDoors = 0, dLadders = 0;
                for (var s : dynSteps) {
                    assert dynOccupied.add(s.pos()) : "Duplicate block in AI blueprint at " + s.pos();
                    dynMap.put(s.pos(), s);
                    if (s.multi() == Builder.MultiKind.DOUBLE_CHEST) {
                        dChests++;
                        assert dynOccupied.add(s.pos().relative(s.worldFacing().getClockWise())) : "Blocked AI double chest right half";
                    } else if (s.multi() == Builder.MultiKind.DOOR) {
                        dDoors++;
                        assert dynOccupied.add(s.pos().above()) : "Blocked AI door top";
                    } else if (s.multi() == Builder.MultiKind.BED) {
                        dBeds++;
                        assert dynOccupied.add(s.pos().relative(s.worldFacing())) : "Blocked AI bed head";
                    }
                    if (s.primaryBlock() instanceof net.minecraft.world.level.block.AbstractFurnaceBlock) dFurnaces++;
                    if (s.primaryBlock() == Blocks.CRAFTING_TABLE) dTables++;
                    if (s.primaryBlock() == Blocks.LADDER) dLadders++;
                }
                assert dChests >= 1 && dFurnaces >= 2 && dTables >= 1 && dBeds >= 2 && dDoors >= 1 && dLadders >= 2
                    : "AI multi-floor blueprint missing essential utilities/ladders for " + spec.roof();
                for (var s : dynSteps) {
                    if (s.multi() == Builder.MultiKind.DOUBLE_CHEST) {
                        assert !dynMap.containsKey(s.pos().above()) : "AI custom op blocked left chest lid";
                        assert !dynMap.containsKey(s.pos().relative(s.worldFacing().getClockWise()).above()) : "AI custom op blocked right chest lid";
                    }
                    if (s.primaryBlock() == Blocks.WALL_TORCH) {
                        var facing = s.state().getValue(net.minecraft.world.level.block.WallTorchBlock.FACING);
                        assert dynMap.containsKey(s.pos().relative(facing.getOpposite())) : "Unsupported AI wall torch at " + s.pos();
                    }
                    if (s.primaryBlock() == Blocks.LANTERN) {
                        boolean hanging = s.state().getValue(net.minecraft.world.level.block.LanternBlock.HANGING);
                        BlockPos sup = hanging ? s.pos().above() : s.pos().below();
                        assert dynMap.containsKey(sup) : "Unsupported AI lantern at " + s.pos();
                    }
                }
            }
        }

        System.out.println("Base Builder AI designs (all 6 roofs, 5 wings, rotations, ops sanitization & crafting) passed");
    }

    private static void testDirectTeleport() {
        assert Speech.spoken("tp").action().equals("teleport");
        assert Speech.spoken("teleport to me").action().equals("teleport");
        assert Speech.spoken("teleport kai to me").action().equals("teleport");
        assert Speech.spoken("summon kai").action().equals("teleport");
        assert Speech.spoken("come to me").action().equals("teleport");
        assert Speech.spoken("warp here").action().equals("teleport");
        assert Speech.slash("tp").action().equals("teleport");
        assert Speech.slash("teleport").action().equals("teleport");
        assert Speech.slash("summon").action().equals("teleport");
        // Ensure walk/follow phrases preserve existing behavior.
        assert Speech.spoken("Please come back!").action().equals("follow");
        assert Speech.spoken("come here").action().equals("follow");

        assert !Kai.isStaleDuplicate(null);
        assert Travel.addRecoveryTicket(null, null) == null;
        assert Travel.CatchUpController.warpDirect(null, null, null, null, null) == null;

        System.out.println("Direct Kai teleport & unloaded recovery checks passed");
    }
}

















