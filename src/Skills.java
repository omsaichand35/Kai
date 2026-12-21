package companion;

import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;

final class Skills {
    enum Recipe {
        STICKS(2, Items.STICK,4), TABLE(4,Items.CRAFTING_TABLE,1), CHEST(8,Items.CHEST,1);
        final int cost, count;
        final Item output;
        Recipe(int cost,Item output,int count) {
            this.cost=cost; this.output=output; this.count=count;
        }
    }
    static boolean material(ItemStack stack) {
        if (stack.isEmpty()) return false;
        for (var r:Recipe.values()) if (r.output==stack.getItem()) return true;
        return stack.getItem() instanceof BlockItem b &&
            (Wood.RECIPES.containsKey(b.getBlock()) || Wood.RECIPES.containsValue(b));
    }
    static String craft(SimpleContainer bag,Recipe recipe) {
        var staged=new SimpleContainer(bag.getContainerSize());
        int needed=recipe.cost;
        for(int i=0;i<bag.getContainerSize();i++) {
            var stack=bag.getItem(i).copy();
            if (needed>0 && !stack.isEmpty() && Wood.RECIPES.containsValue(stack.getItem())) {
                int n=Math.min(stack.getCount(),needed);
                stack.shrink(n);
                needed-=n;
            }
            staged.setItem(i,stack);
        }
        if (needed>0) return "I need "+needed+" more planks. I can gather wood with /kai make.";
        var result=new ItemStack(recipe.output,recipe.count);
        String name=result.getItem().getName(result).getString();
        if (!staged.addItem(result).isEmpty()) return "My bag is full. Use /kai give.";
        for(int i=0;i<bag.getContainerSize();i++) bag.setItem(i,staged.getItem(i));
        return "Crafted "+recipe.count+" x "+name+". Use /kai give to collect.";
    }

    static String scout(Villager v) {
        var level=v.level();
        var eye=v.getEyePosition();
        // Nearest first by Manhattan distance. Ray check filters hidden logs.
        for (var pos:BlockPos.withinManhattan(v.blockPosition(),10,3,10)) {
            if (!level.hasChunkAt(pos) || !Wood.RECIPES.containsKey(level.getBlockState(pos).getBlock())) continue;
            var center=Vec3.atCenterOf(pos);
            if (center.distanceTo(eye)>10) continue;
            var hit=level.clip(new ClipContext(eye,center,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,v));
            if (hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)) continue;
            v.getLookControl().setLookAt(center.x,center.y,center.z);
            return "I see "+level.getBlockState(pos).getBlock().getName().getString()+" at "+pos.toShortString()+".";
        }
        return "No visible logs within 10 blocks of me.";
    }

    // Gathers only exposed wood supplies, one stack per trip.
    static final class Helper {
        int until, nextScout, nextScan, deadline;
        java.util.UUID target;
        boolean active(int tick) { return until>tick; }
        void stop() { until=0; target=null; }
        void start(int tick) {
            until=tick+1200;
            nextScan=nextScout=tick;
            target=null;
        }
        boolean tick(int tick,ServerPlayer p,Villager v,boolean danger) {
            return tick(tick,p,v,v.getInventory(),danger);
        }

        boolean tick(int tick,ServerPlayer p,Villager v,SimpleContainer bag,boolean danger) {
            if (until==0) return false;
            if (!active(tick)) {
                stop();
                Kai.say(p,"Finished helping. I'm following you again.");
                return false;
            }
            if (danger || v.distanceTo(p)>10 || v.isInWater()) { target=null; return false; }
            if (target==null && tick>=nextScan) {
                nextScan=tick+40;
                var nearby=p.level().getEntitiesOfClass(ItemEntity.class,v.getBoundingBox().inflate(7),
                    e -> eligible(e,p,v,bag)).stream().min(Comparator.comparingDouble(e->e.distanceTo(v)));
                if (nearby.isPresent()) {
                    target=nearby.get().getUUID();
                    deadline=tick+120;
                }
            }
            if (target==null) {
                if (tick>=nextScout) {
                    nextScout=tick+600;
                    Kai.say(p,scout(v));
                }
                return false;
            }
            if (tick>=deadline || !(p.level().getEntity(target) instanceof ItemEntity e) || !eligible(e,p,v,bag)) {
                target=null;
                return false;
            }
            if (e.distanceTo(v)>1.8) {
                v.getNavigation().moveTo(e,0.65);
                return true;
            }
            if (Loot.collect(v,bag,e)==0) { target=null; return false; }
            target=null;
            Kai.say(p,"Picked up supplies. Bag: "+Wood.inventory(bag));
            return false;
        }
        boolean eligible(ItemEntity e,ServerPlayer p,Villager v,SimpleContainer bag) {
            return Loot.eligible(e,v,bag,true);
        }
    }
}



