package companion;

import com.mojang.authlib.GameProfile;
import java.nio.file.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelStorageSource;

/** Real vanilla level, synthetic player and direct calls to Kai's server logic. No client or NIM. */
public final class WorldChecks {
    static final class Teammate extends ServerPlayer {
        Teammate(GameTestServer server,ServerLevel level) {
            super(server,level,new GameProfile(UUID.randomUUID(),"Teammate"),ClientInformation.createDefault());
        }
        @Override public net.minecraft.world.level.GameType gameMode() { return net.minecraft.world.level.GameType.SURVIVAL; }
        @Override public void sendSystemMessage(Component message) {System.out.println(message.getString());}
        @Override public void sendOverlayMessage(Component message) {}
    }
    public static void main(String[] args) {
        try {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var root=Files.createTempDirectory(Path.of("."),"world-check-");
            try (var access=LevelStorageSource.createDefault(root).createAccess("scratch")) {
                var packs=ServerPacksSource.createPackRepository(access);
                try(var server=GameTestServer.create(Thread.currentThread(),access,packs,Optional.empty(),false,1)) {
                    var init=GameTestServer.class.getDeclaredMethod("initServer");
                    init.setAccessible(true);
                    if (!Boolean.TRUE.equals(init.invoke(server))) throw new AssertionError("init");
                    exercise(server,root);
                }
            }
            System.out.println("WORLD CHECKS PASSED");
            System.exit(0);
        } catch(Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
    static void exercise(GameTestServer server,Path root) throws Exception {
        var level=server.overworld();
        var p=new Teammate(server,level);
        // Equivalent to VillagerHook cancelling the villager brain; vanilla movement still ticks.
        var v=new Villager(EntityType.VILLAGER,level) {
            @Override protected void customServerAiStep(ServerLevel level) {}
        };
        v.addTag(Kai.TAG);
        var origin=new BlockPos(8,80,8);
        for(var pos:BlockPos.betweenClosed(origin.offset(-7,-1,-7),origin.offset(7,-1,7)))
            level.setBlockAndUpdate(pos,Blocks.GRASS_BLOCK.defaultBlockState());
        p.setPos(8.5,80,10.5);
        v.setPos(8.5,80,8.5);
        var planner=Planner.fromLevel(level);
        var bag=new SimpleContainer(31);
        bag.addItem(new ItemStack(Items.OAK_LOG,10));
        var memory=new Forest.Memory(root);
        var order=Order.parse("bring me 6 logs");
        var trip=new Expedition(memory,null,planner,bag,null,null,p,v,0,order.delivery(bag,planner,"bring me 6 logs"));
        assert trip.tick(p,v,10):trip.status();
        assert trip.handedOver()==6 && p.getInventory().countItem(Items.OAK_LOG)==6 && bag.countItem(Items.OAK_LOG)==4;
        System.out.println("Direct world handoff passed");

        var table=origin.west();
        level.setBlockAndUpdate(table,Blocks.CRAFTING_TABLE.defaultBlockState());
        bag.addItem(new ItemStack(Items.IRON_INGOT,3));
        bag.addItem(new ItemStack(Items.STICK,2));
        var pick=Order.parse("bring me an iron pickaxe");
        var tool=new Expedition(memory,null,planner,bag,null,null,p,v,0,pick.delivery(bag,planner,"get me an iron pickaxe"));
        assert !tool.emptySearch():tool.failureMessage();
        runTrip(tool,v,p,100);
        assert p.getInventory().countItem(Items.IRON_PICKAXE)==1;
        assert bag.countItem(Items.IRON_INGOT)==0 && bag.countItem(Items.STICK)==0;
        assert level.getBlockState(table).is(Blocks.CRAFTING_TABLE);
        System.out.println("Real recipe and existing workstation passed");

        var trunk=origin.east(6);
        for(int i=0;i<4;i++) level.setBlockAndUpdate(trunk.above(i),Blocks.OAK_LOG.defaultBlockState());
        for(var pos:BlockPos.betweenClosed(trunk.offset(-1,4,-1),trunk.offset(1,4,1)))
            level.setBlockAndUpdate(pos,Blocks.OAK_LEAVES.defaultBlockState());
        assert Forest.tree(trunk,level::getBlockState)!=null;
        var fresh=new Expedition(memory,null,planner,bag,null,null,p,v,0,order.delivery(bag,planner,"bring me 6 logs"));
        assert !fresh.emptySearch():fresh.failureMessage();
        runTrip(fresh,v,p,800);
        assert p.getInventory().countItem(Items.OAK_LOG)==12:fresh.outcome();
        assert level.getBlockState(trunk).isAir() && level.getBlockState(trunk.above()).isAir();
        assert level.getBlockState(trunk.above(2)).is(Blocks.OAK_LOG);
        System.out.println("Navigation, harvesting only the shortage, return and delivery passed");
        v.setPos(8.5,80,8.5);
        var bp=new Backpack();
        var home=new Homestead.Controller();
        bp.storage().addItem(new ItemStack(Items.COOKED_BEEF,4));
        p.getFoodData().setFoodLevel(6);
        System.out.println("Player creative="+p.isCreative()+" spectator="+p.isSpectator()+" hunger="+p.getFoodData().getFoodLevel()+" alive="+p.isAlive());
        assert Homestead.needsFoodHelp(p);
        var wall=origin.south().above();
        level.setBlockAndUpdate(wall,Blocks.OAK_PLANKS.defaultBlockState());
        home.tryFeedHungryPlayer(p,v,bp,null,480,false);
        assert p.getInventory().countItem(Items.COOKED_BEEF)==0:"Shared through a wall";
        level.setBlockAndUpdate(wall,Blocks.AIR.defaultBlockState());
        home.tryFeedHungryPlayer(p,v,bp,null,500,false,Map.of(Items.COOKED_BEEF,4));
        assert bp.storage().countItem(Items.COOKED_BEEF)==4;
        home.tryFeedHungryPlayer(p,v,bp,null,510,false,Map.of(Items.COOKED_BEEF,3));
        assert bp.storage().countItem(Items.COOKED_BEEF)==3;
        assert p.getInventory().countItem(Items.COOKED_BEEF)==1;
        assert !Homestead.needsFoodHelp(p);
        home.tryFeedHungryPlayer(p,v,bp,null,800,false);
        assert p.getInventory().countItem(Items.COOKED_BEEF)==1;
        System.out.println("Emergency food, reserved supplies and no duplicate handoff passed");

        var ai=new Autonomy(root);
        ai.startGoalDriven("gather 4 logs",1000,v,true,bp,planner,null,null,false,true);
        v.setHealth(5);
        ai.tick(p,v,bp,planner,null,memory,null,home,null,null,root,null,null,1010,"",()->"");
        assert ai.mind.active && ai.status().contains("Recovering health") && ai.mind.history.isEmpty();
        bp.storage().addItem(new ItemStack(Items.BIRCH_LOG,4));
        v.setHealth(20);
        ai.tick(p,v,bp,planner,null,memory,null,home,null,null,root,null,null,1060,"",()->"");
        assert !ai.mind.active && ai.mind.history.getLast().success();
        assert ai.mind.history.getLast().evidence().contains("Goal reached");
        ai.startGoalDriven("gather 6 logs",2000,v,true,bp,planner,null,null,false,true);
        v.setHealth(4);
        ai.tick(p,v,bp,planner,null,memory,null,home,null,null,root,null,null,2010,"",()->"");
        ai.interrupt(v,"Player stopped.");
        v.setHealth(20);
        assert !ai.mind.active && !ai.status().contains("Recovering health");
        ai.startGoalDriven("gather 6 logs",3000,v,true,bp,planner,null,null,false,true);
        v.setHealth(5);
        for(int time:new int[]{3010,3400,3410}) {
            ai.tick(p,v,bp,planner,null,memory,null,home,null,null,root,null,null,time,"",()->"");
            assert ai.mind.active==(time<3410);
        }
        assert new Autonomy(root).playerMind.direction.equals("gather 6 logs");
        System.out.println("Brief interruption, changed inventory, goal verification, sustained danger and stop passed");
    }

    static void runTrip(Expedition trip,Villager v,ServerPlayer p,int max) throws Exception {
        var clock=net.minecraft.server.MinecraftServer.class.getDeclaredField("tickCount");
        clock.setAccessible(true);
        for(int tick=1;tick<=max;tick++) {
            clock.setInt(p.level().getServer(),tick);
            v.tick();
            if(tick%Body.INTERVAL==0) {
                if(trip.tick(p,v,tick)) return;
            } else trip.fastTick(p,v,tick);
        }
        throw new AssertionError("Timed out at "+v.position()+" "+trip.status());
    }
}


