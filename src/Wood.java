package companion;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.*;

final class Wood {
    static final Map<Block,Item> RECIPES=Map.of(
        Blocks.OAK_LOG,Items.OAK_PLANKS,Blocks.SPRUCE_LOG,Items.SPRUCE_PLANKS,
        Blocks.BIRCH_LOG,Items.BIRCH_PLANKS,Blocks.JUNGLE_LOG,Items.JUNGLE_PLANKS,
        Blocks.ACACIA_LOG,Items.ACACIA_PLANKS,Blocks.CHERRY_LOG,Items.CHERRY_PLANKS,
        Blocks.DARK_OAK_LOG,Items.DARK_OAK_PLANKS,Blocks.PALE_OAK_LOG,Items.PALE_OAK_PLANKS,
        Blocks.MANGROVE_LOG,Items.MANGROVE_PLANKS);

    static String inventory(SimpleContainer bag) {
        var list=new java.util.StringJoiner(", ");
        for(int i=0;i<bag.getContainerSize();i++) {
            var stack=bag.getItem(i);
            if (!stack.isEmpty()) list.add(stack.getCount()+" x "+stack.getItem().getName(stack).getString());
        }
        return list.length()==0?"empty":list.toString();
    }

    // Stage the entire conversion before changing the villager inventory.
    static String craft(SimpleContainer bag) {
        for(int i=0;i<bag.getContainerSize();i++) {
            var input=bag.getItem(i);
            if (input.isEmpty() || !(input.getItem() instanceof BlockItem item)) continue;
            var output=RECIPES.get(item.getBlock());
            if (output==null) continue;
            var staged=new SimpleContainer(bag.getContainerSize());
            for(int j=0;j<bag.getContainerSize();j++) staged.setItem(j,bag.getItem(j).copy());
            staged.removeItem(i,1);
            if (!staged.addItem(new ItemStack(output,4)).isEmpty()) return "My inventory is full.";
            for(int j=0;j<bag.getContainerSize();j++) bag.setItem(j,staged.getItem(j));
            return "Crafted 4 "+output.getName(new ItemStack(output)).getString()+". Use /kai give to collect them.";
        }
        return "I need a log to make planks.";
    }

    static String give(Villager v,ServerPlayer p) {
        return give(v,v.getInventory(),p,java.util.Set.of());
    }

    static String give(Villager v,ServerPlayer p,java.util.Set<Item> extraAllowed) {
        return give(v,v.getInventory(),p,extraAllowed);
    }

    static String give(Villager v,SimpleContainer bag,ServerPlayer p,java.util.Set<Item> extraAllowed) {
        if (v.distanceTo(p)>4 || !v.hasLineOfSight(p)) return "Come closer or right-click me to open my backpack.";
        int moved=0;
        for(int i=0;i<bag.getContainerSize();i++) {
            var stack=bag.getItem(i);
            if (!Skills.material(stack) && !extraAllowed.contains(stack.getItem())) continue;
            // Avoid creative-mode inventory insertion silently discarding overflow.
            if (p.getInventory().getFreeSlot()>=0) {
                int slot=p.getInventory().getFreeSlot();
                var gift=bag.removeItem(i,stack.getCount());
                moved+=gift.getCount();
                p.getInventory().setItem(slot,gift);
            }
        }
        return moved==0?"Right-click me to inspect my backpack, or free up a slot.":"Handed you "+moved+" items. Bag: "+inventory(bag);
    }

    record Job(BlockPos pos,Block log,int start,boolean craftAfter,boolean anyBlock) {
        Job(BlockPos pos,Block log,int start,boolean craftAfter) { this(pos,log,start,craftAfter,false); }
    }
    Job job;
    java.util.function.Consumer<BlockPos> onBreak;
    java.util.function.BiConsumer<BlockPos,Block> onTreeBaseBreak;
    java.util.List<ItemStack> lastDrops=java.util.List.of();
    private int progress, duration;
    void advance(Villager v) {
        if (job==null) return;
        if (obstProgress>0) obstProgress=Body.advance(v,obstPos,obstProgress,duration);
        else progress=Body.advance(v,job.pos(),progress,duration);
    }
    private BlockPos obstPos;
    private int obstProgress;
    private int stalledTicks;

    boolean isBreaking() { return progress > 0 || obstProgress > 0; }

    static boolean isHarvestableBlock(Block b) {
        var state=b.defaultBlockState();
        return !state.isAir()
            && b!=Blocks.WATER && b!=Blocks.LAVA && b!=Blocks.BUBBLE_COLUMN
            && b!=Blocks.BEDROCK && b!=Blocks.BARRIER
            && b!=Blocks.COMMAND_BLOCK && b!=Blocks.CHAIN_COMMAND_BLOCK && b!=Blocks.REPEATING_COMMAND_BLOCK
            && b!=Blocks.STRUCTURE_BLOCK && b!=Blocks.JIGSAW && b!=Blocks.LIGHT
            && b!=Blocks.END_PORTAL && b!=Blocks.END_PORTAL_FRAME && b!=Blocks.NETHER_PORTAL
            && !state.hasBlockEntity();
    }

    static boolean mineable(net.minecraft.server.level.ServerLevel level,BlockPos pos,net.minecraft.world.level.block.state.BlockState state) {
        return isHarvestableBlock(state.getBlock()) && state.getFluidState().isEmpty()
            && state.getDestroySpeed(level,pos)>=0;
    }
    // Only the selected plant can turn a collision miss into a harvest hit.
    // An intervening solid block always wins, and an unrelated outline is never cleared.
    static BlockHitResult harvestHit(BlockPos pos,BlockHitResult collision,
                                     java.util.function.Supplier<BlockHitResult> outline) {
        if (collision.getType()!=HitResult.Type.MISS) return collision;
        var selected=outline.get();
        return selected.getType()==HitResult.Type.BLOCK && selected.getBlockPos().equals(pos)
            ? selected : collision;
    }

    static boolean permitted(ServerPlayer p,BlockPos pos) {
        return permitted(p,p!=null?p.level():null,pos);
    }

    static boolean permitted(ServerPlayer p,net.minecraft.server.level.ServerLevel level,BlockPos pos) {
        return p!=null && level!=null && p.mayBuild() && !p.isSpectator()
            && level.getGameRules().get(GameRules.MOB_GRIEFING)
            && level.getGameRules().get(GameRules.BLOCK_DROPS) && level.getWorldBorder().isWithinBounds(pos)
            && level.mayInteract(p,pos);
    }

    String start(ServerPlayer p,Villager v,int now,boolean craftAfter) {
        return start(p,v,v.getInventory(),now,craftAfter);
    }

    String start(ServerPlayer p,Villager v,SimpleContainer bag,int now,boolean craftAfter) {
        if (v.distanceTo(p)>16) return "Bring me closer first.";
        if (!(p.pick(6,1,false) instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK)
            return "Aim at a log within six blocks.";
        var pos=hit.getBlockPos();
        var log=p.level().getBlockState(pos).getBlock();
        if (!RECIPES.containsKey(log)) return "You targeted "+log.getName().getString()+". Point at the bark of a tree trunk, then use /kai target.";
        if (!permitted(p,pos)) return "Building, mob griefing and block drops must be enabled.";
        if (!bag.canAddItem(new ItemStack(log))) return "My inventory is full.";
        cancel(v);
        job=new Job(pos,log,now,craftAfter);
        return craftAfter?"I'll gather that log and make planks.":"I'll gather that log.";
    }

    void cancel(Villager v) {
        lastDrops=java.util.List.of();
        clearObstruction(v);
        if (job==null) return;
        v.level().destroyBlockProgress(v.getId(),job.pos(),-1);
        v.setItemSlot(EquipmentSlot.MAINHAND,ItemStack.EMPTY);
        v.getNavigation().stop();
        job=null;
        progress=0;
        stalledTicks=0;
    }

    private void clearObstruction(Villager v) {
        if (obstPos!=null) {
            v.level().destroyBlockProgress(v.getId(),obstPos,-1);
            obstPos=null;
        }
        obstProgress=0;
    }

    private static java.util.List<ItemStack> collectDrops(SimpleContainer bag,java.util.List<ItemStack> drops) {
        var added=new java.util.ArrayList<ItemStack>();
        for (var drop:drops) {
            if (drop.isEmpty()) continue;
            var copy=drop.copy();
            int beforeCount=copy.getCount();
            var leftover=bag.addItem(copy);
            int collected=beforeCount-leftover.getCount();
            if (collected>0) added.add(drop.copyWithCount(collected));
        }
        return added;
    }

    static void damageTool(SimpleContainer bag,int slot) {
        if (slot<0) return;
        ItemStack stack=bag.getItem(slot);
        if (stack.isEmpty() || !stack.isDamageableItem()) return;
        int next=stack.getDamageValue()+1;
        if (next>=stack.getMaxDamage()) bag.setItem(slot,ItemStack.EMPTY);
        else {
            stack.setDamageValue(next);
            bag.setChanged();
        }
    }

    String tick(ServerPlayer p,Villager v,int now) {
        return tick(p,v,v.getInventory(),now,false);
    }

    String tick(ServerPlayer p,Villager v,int now,boolean expedition) {
        return tick(p,v,v.getInventory(),now,expedition);
    }

    String tick(ServerPlayer p,Villager v,SimpleContainer bag,int now,boolean expedition) {
        var level=ChunkAnchor.levelOf(v,p);
        var pos=job.pos();
        var expected=job.log();
        var state=level.getBlockState(pos);
        var target=Vec3.atCenterOf(pos);
        boolean tooFarFromPlayer=!expedition && (p.level()!=level || p.position().distanceTo(target)>16);
        if (now-job.start()>(expedition?360:300) || (!expedition && (tooFarFromPlayer || v.distanceTo(p)>24))
            || (expedition && p.level()==level && pos.equals(p.blockPosition().below()))
            || !permitted(p,level,pos) || state.getBlock()!=expected
            || (job.anyBlock() && !mineable(level,pos,state))) {
            cancel(v);
            return "Stopped. The block changed, is out of reach, or can't be collected.";
        }
        int toolSlot=Tooling.bestSlot(bag,state);
        var tool=toolSlot>=0?bag.getItem(toolSlot):ItemStack.EMPTY;
        if (job.anyBlock() && !Tooling.canHarvest(tool.getItem(),state)) {
            cancel(v);
            var info=Tooling.inspect(state);
            Item req=info.minTool()!=null?info.minTool():Items.WOODEN_PICKAXE;
            return "I need at least a "+req.getName(new ItemStack(req)).getString()+" to mine "+expected.getName().getString()+".";
        }
        var drops=job.anyBlock()?Block.getDrops(state,level,pos,null,v,tool):java.util.List.of(new ItemStack(expected));
        if (drops.isEmpty()) {
            cancel(v);
            return "I can't harvest "+expected.getName().getString()+" without the right tool.";
        }
        if (!bag.canAddItem(drops.getFirst())) {
            cancel(v);
            return "My inventory is full.";
        }
        var eye=v.getEyePosition();
        var collision=level.clip(new ClipContext(eye,target,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,v));
        var hit=harvestHit(pos,collision,()->level.clip(new ClipContext(eye,target,
            ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,v)));
        if (v.getEyePosition().distanceTo(target)<=4.2 && hit.getType()==HitResult.Type.BLOCK && !hit.getBlockPos().equals(pos)) {
            var hitPos=hit.getBlockPos();
            var obstState=level.getBlockState(hitPos);
            boolean canClear=expedition || job.anyBlock() || obstState.getBlock() instanceof LeavesBlock;
            if (canClear
                && !Doors.isDoorOrGate(obstState)
                && !hitPos.equals(v.blockPosition().below())
                && (p.level()!=level || !hitPos.equals(p.blockPosition().below()))
                && v.getEyePosition().distanceTo(Vec3.atCenterOf(hitPos))<=4.2
                && permitted(p,level,hitPos)
                && mineable(level,hitPos,obstState)
                && Miner.isSafeToBreak(Miner.serverWorld(level),hitPos,v.blockPosition())) {
                int obstSlot=Tooling.bestSlot(bag,obstState);
                ItemStack obstTool=obstSlot>=0?bag.getItem(obstSlot):ItemStack.EMPTY;
                if (Tooling.canHarvest(obstTool.getItem(),obstState)) {
                    progress=0;
                    level.destroyBlockProgress(v.getId(),pos,-1);
                    if (!hitPos.equals(obstPos)) {
                        clearObstruction(v);
                        obstPos=hitPos.immutable();
                    }
                    v.getNavigation().stop();
                    var obstCenter=Vec3.atCenterOf(obstPos);
                    v.getLookControl().setLookAt(obstCenter.x,obstCenter.y,obstCenter.z);
                    v.setItemSlot(EquipmentSlot.MAINHAND,obstTool.isEmpty()?ItemStack.EMPTY:obstTool.copy());
                    v.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                    int obstSteps=duration=Tooling.breakSteps(obstTool,obstState,obstState.getDestroySpeed(level,obstPos));
                    level.destroyBlockProgress(v.getId(),obstPos,Math.min(9,obstProgress*9/Math.max(1,obstSteps-1)));
                    stalledTicks=0;
                    if (++obstProgress<obstSteps) return null;

                    BlockPos broken=obstPos;
                    clearObstruction(v);
                    if (level.destroyBlock(broken,false,v,512)) {
                        var dropTool=obstTool.copy();
                        Tooling.mined(bag,obstSlot,v,obstState,broken);
                        if (onBreak!=null) onBreak.accept(broken);
                        if (obstState.getBlock()==expected && !job.craftAfter()) {
                            var collected=collectDrops(bag,Block.getDrops(obstState,level,broken,null,v,dropTool));
                            if (!collected.isEmpty()) {
                                cancel(v);
                                lastDrops=java.util.List.copyOf(collected);
                                return "Got it! Bag: "+inventory(bag);
                            }
                        } else {
                            Miner.maybeCollectScaffold(bag,obstState.getBlock());
                        }
                    }
                    return null;
                }
            }
        }
        clearObstruction(v);
        if (v.getEyePosition().distanceTo(target)>3.5 || hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)) {
            progress=0;
            level.destroyBlockProgress(v.getId(),pos,-1);
            if (expedition && ++stalledTicks>=3) {
                cancel(v);
                return "Obstructed.";
            }
            v.getNavigation().moveTo(target.x,target.y,target.z,expedition?1:0,0.65);
            return null;
        }
        stalledTicks=0;
        v.getNavigation().stop();
        v.getLookControl().setLookAt(target.x,target.y,target.z);
        v.setItemSlot(EquipmentSlot.MAINHAND,tool.isEmpty()?ItemStack.EMPTY:tool.copy());
        v.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        int breakSteps=duration=Tooling.breakSteps(tool,state,state.getDestroySpeed(level,pos));
        level.destroyBlockProgress(v.getId(),pos,Math.min(9,progress*9/Math.max(1,breakSteps-1)));
        if (++progress<breakSteps) return null;
        boolean wasBaseLog=Wood.RECIPES.containsKey(state.getBlock())
            && Forest.isTreeSoil(level.getBlockState(pos.below()).getBlock());
        boolean craftAfter=job.craftAfter();
        cancel(v);
        if (!level.destroyBlock(pos,false,v,512)) return "Couldn't collect that block.";
        Tooling.mined(bag,toolSlot,v,state,pos);
        if (onBreak!=null) onBreak.accept(pos);
        if (wasBaseLog && onTreeBaseBreak!=null) onTreeBaseBreak.accept(pos.immutable(),state.getBlock());
        var added=collectDrops(bag,drops);
        lastDrops=java.util.List.copyOf(added);
        return craftAfter?craft(bag):"Got it! Bag: "+inventory(bag);
    }
}






