package companion;
import java.nio.file.*;
import java.util.concurrent.*;
import net.minecraft.core.*;

public class ArchitectLive {
    public static void main(String[] args) throws Exception {
        boolean replay=args[0].equals("--replay");
        if (!replay && !Nim.ready()) throw new IllegalStateException("NIM unavailable");
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        Path dir=Files.createDirectories(Path.of("build/architect-trial"));
        var cursor=new java.util.concurrent.atomic.AtomicInteger(replay?Integer.parseInt(args[1]):0);
        String prompt=replay?new com.google.gson.Gson().fromJson(
            Files.readAllLines(dir.resolve(cursor.get()+".request")).getLast().substring("Player request: ".length()),String.class):args[0];
        assert Speech.spoken(prompt).equals(new Speech.Intent("build",prompt));
        var plan=Architect.plan(prompt,"Biome=minecraft:plains, creative=true",(instruction,budget)->{
            if(replay) {
                try { return CompletableFuture.completedFuture(Files.readString(dir.resolve(cursor.getAndIncrement()+".json"))); }
                catch(Exception ex){ throw new RuntimeException(ex); }
            }
            int n=1;
            while (Files.exists(dir.resolve(n+".request"))) n++;
            if(n>6) throw new IllegalStateException("Test request limit");
            final int index=n;
            try {
                Files.writeString(dir.resolve(n+".request"),instruction,StandardOpenOption.CREATE_NEW);
            } catch(Exception e) { throw new RuntimeException(e); }
            System.out.println("Sending test "+n);
            return Nim.architect(Nim.MODEL,instruction,budget).thenApply(reply->{
                try { Files.writeString(dir.resolve(index+".json"),reply); }
                catch(Exception e){throw new RuntimeException(e);}
                return reply;
            });
        },()->false).join();
        var steps=plan.steps(BlockPos.ZERO,Direction.SOUTH);
        var world=new java.util.HashMap<BlockPos,net.minecraft.world.level.block.Block>();
        var build=new MappedBuild(plan,BlockPos.ZERO,Direction.SOUTH);
        var testWorld=new MappedBuild.World(){
            public boolean matches(Builder.BuildStep s){return world.get(s.pos())==s.primaryBlock();}
            public String place(Builder.BuildStep s){world.put(s.pos(),s.primaryBlock());return null;}
        };
        var bag=new net.minecraft.world.SimpleContainer(36);
        while(!build.done() && build.failure==null) build.advance(testWorld,bag,true,12);
        assert build.done() && world.size()==plan.count();
        var csv=new StringBuilder("x,y,z,block\n");
        for(var step:steps) csv.append(step.pos().getX()+plan.brief.width()/2).append(',').append(step.pos().getY())
            .append(',').append(step.pos().getZ()+plan.brief.depth()/2).append(',')
            .append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(step.primaryBlock()).getPath()).append('\n');
        Files.writeString(dir.resolve("verified.csv"),csv);
        System.out.println(plan.brief.title()+" "+plan.coverage()+" "+steps.size()+" placements");
    }
}
