package companion;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.*;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.InteractionHand;

/** A short jump-and-place maneuver. Never replaces terrain or teleports the companion. */
final class CombatPillar {
    private BlockPos base;
    private int target=-1,placed,deadline,nextAttempt;

    static boolean enough(SimpleContainer bag,Map<Item,Integer> reserved) {
        var used=new java.util.HashMap<>(reserved);
        for(int i=0;i<3;i++) {
            Item item=Miner.pollScaffoldItem(bag,used);
            if(item==null) return false;
            used.merge(item,1,Integer::sum);
        }
        return true;
    }
    static boolean clear(Miner.World world,BlockPos base) {
        if(!Miner.hasSolidFloor(world,base.below())) return false;
        for(int y=0;y<5;y++) {
            var pos=base.above(y);
            if(!world.inBounds(pos) || !world.state(pos).isAir()) return false;
        }
        return true;
    }
    boolean building() {return base!=null;}
    void reset() {base=null;target=-1;placed=0;}

    boolean available(ServerLevel level,ServerPlayer p,Villager v,Mob enemy,SimpleContainer bag,
                      Map<Item,Integer> reserved,int now) {
        if(base!=null) {
            if(now<=deadline && target==enemy.getId() && placed<3 && v.getBlockX()==base.getX()
                && v.getBlockZ()==base.getZ() && v.getY()>=base.getY()+placed-.05) return true;
            reset();
        }
        var here=v.blockPosition();
        if(now<nextAttempt || !v.onGround() || Math.abs(v.getY()-here.getY())>.02 || v.isPassenger() || v.isInWater()
            || Math.abs(v.getY()-enemy.getY())>.6 || !enough(bag,reserved)
            || !clear(Miner.serverWorld(level),here)) return false;
        for(int i=0;i<3;i++) if(!Wood.permitted(p,level,here.above(i))) return false;
        return true;
    }

    void tick(ServerLevel level,ServerPlayer p,Villager v,Mob enemy,SimpleContainer bag,
              Map<Item,Integer> reserved,int now) {
        if(base==null) {
            base=v.blockPosition();
            target=enemy.getId();
            deadline=now+65;
            nextAttempt=now+200;
        }
        v.getNavigation().stop();
        var pos=base.above(placed);
        Item item=Miner.pollScaffoldItem(bag,reserved);
        if(item==null || !level.hasChunkAt(pos) || !Wood.permitted(p,level,pos) || !level.isEmptyBlock(pos)
            || !level.isEmptyBlock(pos.above()) || !level.isEmptyBlock(pos.above(2))
            || !Miner.hasSolidFloor(Miner.serverWorld(level),pos.below())) {reset();return;}
        if(v.getY()<pos.getY()+1) {
            if(v.onGround()) {
                v.setDeltaMovement(0,.42,0);
                v.needsSync=true;
            }
            return;
        }
        if(!level.getEntities(v,new AABB(pos),e->e.isAlive() && e.isPickable()).isEmpty()) {reset();return;}
        var state=Block.byItem(item).defaultBlockState();
        if(!level.setBlockAndUpdate(pos,state)) {reset();return;}
        Miner.consumeScaffoldItem(bag,item);
        HandVisual.show(v,item);
        v.swing(InteractionHand.MAIN_HAND);
        if(++placed==3) reset();
    }
}
