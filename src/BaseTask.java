package companion;

import java.util.*;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;

/** One explicit errand. The location and checklist persist, but a restart never replays a world edit. */
final class BaseTask {
    record Request(String verb,String place,String item,int amount) {}
    private static final Pattern STORE=Pattern.compile("(?:put|store|deposit|drop off) (?:the |all (?:the )?)?(?:(\\d{1,4}) )?([a-z0-9_ ]{1,40}?) (?:in|into|at) ([a-z0-9_ -]{1,30})");
    static Request parse(String words) {
        if (words.startsWith("harvest crops at ")) {
            String label=Atlas.place(words.substring("harvest crops at ".length()));
            if (Atlas.valid(label)) return new Request("harvest",label,"",0);
        }
        var m=STORE.matcher(words);
        if (m.matches()) return new Request("store",Atlas.place(m.group(3)),m.group(2),m.group(1)==null?Integer.MAX_VALUE:Integer.parseInt(m.group(1)));
        String phrase=words.replaceFirst("^go (?:and )?harvest ","harvest ");
        if (phrase.matches("harvest (?:(?:the|our|my) )?(?:[a-z0-9_-]+ )*farm"))
            return new Request("harvest",Atlas.place(phrase.substring(8)),"",0);
        if (words.matches("(?:go|walk|head) to [a-z0-9_ -]{1,30}"))
            return new Request("visit",Atlas.place(words.substring(words.indexOf(" to ")+4)),"",0);
        return null;
    }
    static Item resolve(String raw) {
        String key=switch(TeamList.key(raw)) {
            case "iron" -> "iron ingot";
            case "gold" -> "gold ingot";
            default -> TeamList.key(raw);
        };
        if (!key.matches("[a-z0-9_ ]{1,40}")) return null;
        key=key.replace(' ','_');
        for (String name:List.of(key,key.endsWith("s")?key.substring(0,key.length()-1):key)) {
            var item=BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace(name));
            if (item!=null && item!=Items.AIR) return item;
        }
        return null;
    }

    static Map<Integer,Integer> slots(SimpleContainer bag,Item item,int count) {
        var slots=new LinkedHashMap<Integer,Integer>();
        for (int i=0;i<bag.getContainerSize() && count>0;i++) {
            var stack=bag.getItem(i);
            if (stack.isEmpty() || !stack.is(item)) continue;
            int n=Math.min(count,stack.getCount());
            slots.put(i,n);
            count-=n;
        }
        return slots;
    }

    final Request request;
    final Atlas.Spot spot;
    private final Item item;
    private final int deadline;
    private int harvested,stalls;
    boolean arrived;
    private BlockPos target;
    private final Set<BlockPos> skipped=new HashSet<>();

    BaseTask(Request request,Atlas.Spot spot,Item item,int now) {
        this.request=request;
        this.spot=spot;
        this.item=item;
        deadline=now+2400;
    }

    String status() { return request.verb()+" at "+request.place().replace('_',' '); }

    private String approach(ServerPlayer p,Villager v,BlockPos pos,Doors.PassageController doors,int now) {
        if (v.getNavigation().isDone() || now%40==0) {
            doors.preparePath(p,v,pos,now);
            var path=v.getNavigation().createPath(pos,1);
            if (path!=null && !path.isDone() && v.getNavigation().moveTo(path,.8)) stalls=0;
            else if (++stalls>=4) {
                if (target==null) return "I couldn't reach "+request.place()+". Check the route or move the marker closer.";
                skipped.add(target);
                target=null;
                stalls=0;
            }
        }
        return null;
    }

    String tick(ServerPlayer p,Villager v,Backpack bp,Doors.PassageController doors,Homestead.Controller farm,
                Survey survey,int now) {
        var level=ChunkAnchor.levelOf(v,p);
        if (level!=p.level() || !spot.dimension().equals(level.dimension().identifier().toString()))
            return "I stopped the errand because we changed dimensions.";
        if (now>=deadline) return "Timed out trying to "+status()+"."
            +(request.verb().equals("harvest")?" Harvested "+harvested+" crops.":"");
        BlockPos anchor=spot.pos();
        if (!level.getWorldBorder().isWithinBounds(anchor)) return "That landmark is outside the world border.";
        if (target==null && !arrived) {
            if (v.blockPosition().distSqr(anchor)>9) return approach(p,v,anchor,doors,now);
            arrived=true;
            stalls=0;
        }
        if (request.verb().equals("visit")) return "I'm at "+request.place().replace('_',' ')+". I'll wait here.";
        boolean store=request.verb().equals("store");
        var bag=bp.storage();
        if (store && request.amount()!=Integer.MAX_VALUE && bag.countItem(item)<request.amount())
            return "I only have "+bag.countItem(item)+" "+request.item()+". I left them in my bag.";
        var selected=store?slots(bag,item,request.amount()):Map.<Integer,Integer>of();
        if (store && selected.isEmpty()) return "I don't have "+request.item()+" in my backpack.";
        if (target==null) {
            var world=Miner.serverWorld(level);
            double best=Double.MAX_VALUE;
            for (BlockPos pos:BlockPos.withinManhattan(anchor,store?4:6,2,store?4:6)) {
                if (skipped.contains(pos) || !level.hasChunkAt(pos) || !Wood.permitted(p,level,pos)) continue;
                if (store) {
                    var dest=HomeChest.resolveStorageContainer(level,pos);
                    if (dest==null || !HomeChest.canAcceptAny(dest,bag,selected)) continue;
                } else if (!Homestead.isHarvestableCropState(level.getBlockState(pos)) || Miner.hasAdjacentLava(world,pos)) continue;
                double distance=pos.distSqr(store?anchor:v.blockPosition());
                if (distance<best) { best=distance; target=pos.immutable(); }
            }
            if (target==null) {
                if (store) return "No reachable chest or barrel with room at "+request.place()+".";
                return "Harvested "+harvested+" mature crops at "+request.place()+"."
                    +(skipped.isEmpty()?"":" Some were out of reach.");
            }
        }
        if (!level.hasChunkAt(target) || !Wood.permitted(p,level,target)) return "That spot is no longer available.";
        var center=Vec3.atCenterOf(target);
        var eye=v.getEyePosition();
        if (eye.distanceTo(center)>3.2 || !level.clip(new ClipContext(eye,center,ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,v)).getBlockPos().equals(target)) return approach(p,v,target,doors,now);
        v.getNavigation().stop();
        if (store) {
            var dest=HomeChest.resolveStorageContainer(level,target);
            if (dest==null) return "The storage container is gone.";
            int requested=selected.values().stream().mapToInt(Integer::intValue).sum();
            var result=HomeChest.depositIntoContainer(bag,dest,selected);
            bp.markDirty();
            return "Stored "+result.movedItems()+" of "+requested+" "+request.item()+" at "+request.place()+"."
                +(result.movedItems()<requested?" The rest is still in my bag.":"");
        }
        if (farm.harvest(p,v,level,bp,target,survey,now)) harvested++;
        else skipped.add(target);
        target=null;
        stalls=0;
        return null;
    }
}
