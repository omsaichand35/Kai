package companion;

import java.util.*;
import net.minecraft.core.*;
import net.minecraft.server.level.*;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/** Server thread only. Prepares uneven/wet terrain when ticked in-world, and never advances past unconfirmed blocks. */
final class MappedBuild {
    private static final int MAX_FILL_DEPTH=12;
    private static final Set<Block> FILL_BLOCKS=Set.of(
        Blocks.DIRT,Blocks.COARSE_DIRT,Blocks.PODZOL,Blocks.ROOTED_DIRT,Blocks.GRASS_BLOCK,
        Blocks.COBBLESTONE,Blocks.STONE,Blocks.COBBLED_DEEPSLATE,Blocks.DEEPSLATE,
        Blocks.ANDESITE,Blocks.DIORITE,Blocks.GRANITE,Blocks.TUFF,Blocks.SANDSTONE,Blocks.NETHERRACK
    );
    final VoxelPlan plan;
    final List<Builder.BuildStep> steps;
    final BlockPos center;
    final Direction front;
    final Map<Block,Integer> remaining;
    private final ArrayDeque<BlockPos> clearQueue=new ArrayDeque<>();
    private final ArrayDeque<BlockPos> fillQueue=new ArrayDeque<>();
    private boolean prepInitialized, prepDone, prepAnnounced;
    private int prepCleared, prepFilled, prepTotal;
    int index, attemptedAt=-1, nextMove, verified;
    Block missing;
    BlockPos occupied;
    String failure;
    BlockPos storage, smithy;

    MappedBuild(VoxelPlan plan,BlockPos center,Direction front) {
        this.plan=plan;
        this.center=center;
        this.front=front;
        steps=plan.steps(center,front);
        remaining=new HashMap<>(plan.materials());
    }

    static int medianHeight(int[] heights) {
        int[] copy=heights.clone();
        Arrays.sort(copy);
        return copy[copy.length/2];
    }

    static int scoreSite(int[] heights,int targetY,int fluidCols,int lavaCols,int protectedCols) {
        int score=fluidCols*12 + lavaCols*200 + protectedCols*100;
        for(int h:heights) score+=Math.abs(h-targetY);
        return score;
    }

    static MappedBuild site(ServerLevel level,ServerPlayer player,VoxelPlan plan,BlockPos origin,Direction forward) {
        var b=plan.brief;
        BlockPos best=null;
        Direction bestFront=null;
        int bestScore=Integer.MAX_VALUE;
        int[] offsets={b.depth()/2+5, b.depth()/2+9, b.depth()/2+13, b.depth()/2+17};
        int[] heights=new int[b.width()*b.depth()];
        for (int dist:offsets) {
            candidates: for (Direction dir:List.of(forward,forward.getClockWise(),forward.getCounterClockWise(),forward.getOpposite())) {
                var c=origin.relative(dir,dist);
                int idx=0, fluidCols=0, lavaCols=0, protectedCols=0;
                for(int x=0;x<b.width();x++) for(int z=0;z<b.depth();z++) {
                    var col=Builder.toWorldPos(c,dir.getOpposite(),b.width()/2-x,0,z-b.depth()/2);
                    if(!level.hasChunkAt(col) || !Wood.permitted(player,level,col)) continue candidates;
                    var top=level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,col);
                    int hy=top.getY();
                    if(hy<=level.getMinY()+1) continue candidates;
                    heights[idx++]=hy;
                    var surfFluid=level.getFluidState(top.below());
                    var topFluid=level.getFluidState(top);
                    if(!surfFluid.isEmpty() || !topFluid.isEmpty()) {
                        fluidCols++;
                        if(surfFluid.is(net.minecraft.tags.FluidTags.LAVA) || topFluid.is(net.minecraft.tags.FluidTags.LAVA)) lavaCols++;
                    }
                    if(level.getBlockEntity(top.below())!=null) protectedCols++;
                }
                int targetY=medianHeight(heights);
                targetY=Math.max(level.getMinY()+2,Math.min(targetY,level.getMaxY()-b.height()+1));
                if(targetY+b.height()-1>level.getMaxY() || targetY<=level.getMinY()) continue;
                int score=scoreSite(heights,targetY,fluidCols,lavaCols,protectedCols);
                if(score<bestScore) {
                    bestScore=score;
                    best=c.atY(targetY);
                    bestFront=dir.getOpposite();
                    if(bestScore==0) break;
                }
            }
            if(bestScore==0) break;
        }
        return best==null?null:new MappedBuild(plan,best,bestFront);
    }

    String status() {
        if(prepInitialized && !prepDone) {
            String detail=!clearQueue.isEmpty()?"clearing "+clearQueue.size():"leveling "+fillQueue.size();
            return "preparing site for "+plan.brief.title()+" ("+detail+" left)"
                +(occupied!=null?" waiting for space at "+occupied.toShortString():missing==null?"":" waiting for "+missing.getName().getString());
        }
        return "building "+plan.brief.title()+" ("+index+"/"+steps.size()+")"+
            (occupied!=null?" waiting for space at "+occupied.toShortString():missing==null?"":" waiting for "+missing.getName().getString());
    }
    boolean done(){return verified==steps.size();}
    boolean prepDone(){return prepDone;}
    int attemptKey(){return prepDone?index:-2;}
    int missingNeeded(){return Math.max(1,Math.min(64,!prepDone?fillQueue.size():remaining.getOrDefault(missing,1)));}

    private void initPrep(ServerLevel level,ServerPlayer player) {
        prepInitialized=true;
        var b=plan.brief;
        int w=b.width(), h=b.height(), d=b.depth();
        int targetY=center.getY();
        var clearByY=new TreeMap<Integer,List<BlockPos>>(Comparator.reverseOrder());
        var fillByY=new TreeMap<Integer,List<BlockPos>>();
        for(int x=0;x<w;x++) for(int z=0;z<d;z++) {
            var base=Builder.toWorldPos(center,front,w/2-x,0,z-d/2);
            if(!level.hasChunkAt(base)) continue;
            int topY=Math.min(level.getMaxY(),level.getHeightmapPos(Heightmap.Types.WORLD_SURFACE,base).getY());
            for(int y=Math.min(topY,targetY+h+2);y>=targetY;y--) {
                var pos=new BlockPos(base.getX(),y,base.getZ());
                var cur=level.getBlockState(pos);
                if(cur.isAir() || level.getBlockEntity(pos)!=null || cur.getDestroySpeed(level,pos)<0) continue;
                if(y>=targetY+h && !(cur.getBlock() instanceof LeavesBlock || Wood.RECIPES.containsKey(cur.getBlock()))) continue;
                if(!Wood.permitted(player,level,pos)) continue;
                clearByY.computeIfAbsent(y,k->new ArrayList<>()).add(pos);
            }
            var belowList=new ArrayList<BlockPos>();
            for(int depth=1;depth<=MAX_FILL_DEPTH;depth++) {
                int y=targetY-depth;
                if(y<=level.getMinY()) break;
                var pos=new BlockPos(base.getX(),y,base.getZ());
                if(!level.hasChunkAt(pos)) break;
                var cur=level.getBlockState(pos);
                if(!cur.isAir() && !cur.canBeReplaced() && cur.getFluidState().isEmpty()) break;
                if(!Wood.permitted(player,level,pos)) break;
                belowList.add(pos);
            }
            for(var pos:belowList) fillByY.computeIfAbsent(pos.getY(),k->new ArrayList<>()).add(pos);
        }
        // Seal water/lava right outside the footprint so surrounding ponds/rivers don't flood back in.
        int sealTop=Math.min(level.getMaxY(),targetY+Math.min(3,h-1));
        for(int x=-1;x<=w;x++) for(int z=-1;z<=d;z++) {
            if(x>=0 && x<w && z>=0 && z<d) continue;
            var base=Builder.toWorldPos(center,front,w/2-x,0,z-d/2);
            if(!level.hasChunkAt(base)) continue;
            for(int y=Math.max(level.getMinY()+1,targetY-1);y<=sealTop;y++) {
                var pos=new BlockPos(base.getX(),y,base.getZ());
                var cur=level.getBlockState(pos);
                if(cur.getFluidState().isEmpty() || !Wood.permitted(player,level,pos)) continue;
                fillByY.computeIfAbsent(y,k->new ArrayList<>()).add(pos);
            }
        }
        for(var list:clearByY.values()) clearQueue.addAll(list);
        for(var list:fillByY.values()) fillQueue.addAll(list);
        prepTotal=clearQueue.size()+fillQueue.size();
        if(prepTotal==0) prepDone=true;
    }

    private BlockState takeFillerState(SimpleContainer bag,boolean creative,BlockPos pos) {
        boolean topLayer=pos.getY()==center.getY()-1;
        if(creative) return (topLayer?Blocks.DIRT:Blocks.COBBLESTONE).defaultBlockState();
        // Prefer filler blocks not needed by the blueprint first.
        for(int pass=0;pass<2;pass++) {
            for(int i=0;i<bag.getContainerSize();i++) {
                ItemStack stack=bag.getItem(i);
                if(stack.isEmpty()) continue;
                Block b=Block.byItem(stack.getItem());
                if(!FILL_BLOCKS.contains(b)) continue;
                if(pass==0 && remaining.getOrDefault(b,0)>0) continue;
                bag.removeItem(i,1);
                return b.defaultBlockState();
            }
        }
        return null;
    }

    private void tickPrep(ServerLevel level,ServerPlayer player,Villager kai,Backpack bp,Survey survey,Survey kaiSurvey) {
        if(!prepInitialized) initPrep(level,player);
        if(prepDone) return;
        if(!prepAnnounced && prepTotal>0) {
            prepAnnounced=true;
            Kai.say(player,"Preparing the site for "+plan.brief.title()+" ("+clearQueue.size()+" to clear, "+fillQueue.size()+" to level).");
        }
        int budget=player.isCreative()?16:3;
        boolean dirty=false;
        missing=null;
        occupied=null;
        BlockPos playerUnder=player.blockPosition().below();
        while(budget-->0 && !clearQueue.isEmpty()) {
            var pos=clearQueue.removeFirst();
            if(!level.hasChunkAt(pos) || !Wood.permitted(player,level,pos) || pos.equals(playerUnder)) continue;
            var cur=level.getBlockState(pos);
            if(cur.isAir() || level.getBlockEntity(pos)!=null || cur.getDestroySpeed(level,pos)<0) continue;
            kai.getLookControl().setLookAt(pos.getX()+0.5,pos.getY()+0.5,pos.getZ()+0.5);
            if(!cur.getFluidState().isEmpty()) {
                boolean isLava=cur.getFluidState().is(net.minecraft.tags.FluidTags.LAVA);
                level.setBlockAndUpdate(pos,isLava?Blocks.COBBLESTONE.defaultBlockState():Blocks.AIR.defaultBlockState());
            } else {
                var drops=player.isCreative()?List.<ItemStack>of():Block.getDrops(cur,level,pos,null,kai,ItemStack.EMPTY);
                if(level.destroyBlock(pos,false,kai,512)) {
                    for(var drop:drops) {
                        if(!drop.isEmpty()) {
                            bp.storage().addItem(drop.copy());
                            dirty=true;
                        }
                    }
                }
            }
            if(survey!=null) survey.invalidate(pos);
            if(kaiSurvey!=null) kaiSurvey.invalidate(pos);
            prepCleared++;
        }
        while(budget>0 && clearQueue.isEmpty() && !fillQueue.isEmpty()) {
            var pos=fillQueue.peekFirst();
            if(!level.hasChunkAt(pos) || !Wood.permitted(player,level,pos)) {
                fillQueue.removeFirst();
                continue;
            }
            var cur=level.getBlockState(pos);
            if(!cur.isAir() && !cur.canBeReplaced() && cur.getFluidState().isEmpty()) {
                fillQueue.removeFirst();
                continue;
            }
            if(!level.getEntitiesOfClass(LivingEntity.class,new AABB(pos),LivingEntity::isAlive).isEmpty()) {
                occupied=pos;
                break;
            }
            BlockState filler=takeFillerState(bp.storage(),player.isCreative(),pos);
            if(filler==null) {
                missing=Blocks.DIRT;
                break;
            }
            fillQueue.removeFirst();
            budget--;
            kai.getLookControl().setLookAt(pos.getX()+0.5,pos.getY()+0.5,pos.getZ()+0.5);
            if(level.setBlockAndUpdate(pos,filler)) {
                if(!player.isCreative()) dirty=true;
                if(survey!=null) survey.invalidate(pos);
                if(kaiSurvey!=null) kaiSurvey.invalidate(pos);
                prepFilled++;
            } else if(!player.isCreative()) {
                bp.storage().addItem(new ItemStack(filler.getBlock().asItem()));
            }
        }
        if(dirty) {
            bp.markDirty();
            kai.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        }
        if(clearQueue.isEmpty() && fillQueue.isEmpty()) {
            prepDone=true;
            if(prepCleared>0 || prepFilled>0)
                Kai.say(player,"Site ready (cleared "+prepCleared+", leveled "+prepFilled+"). Building "+plan.brief.title()+".");
        }
    }

    interface World {
        default boolean loaded(Builder.BuildStep s){return true;}
        boolean matches(Builder.BuildStep s);
        default boolean occupied(Builder.BuildStep s){return false;}
        String place(Builder.BuildStep s);
    }

    void advance(World world,SimpleContainer bag,boolean creative,int budget) {
        while(budget-->0 && failure==null && !done()) {
            if(index==steps.size()) {
                var check=steps.get(verified);
                if(!world.loaded(check)) return;
                if(!world.matches(check)) failure="Block missing during inspection at "+check.pos().toShortString();
                else verified++;
                continue;
            }
            var step=steps.get(index);
            var block=step.primaryBlock();
            missing=null;
            occupied=null;
            if(!world.matches(step)) {
                if(!creative && bag.countItem(block.asItem())<1) { missing=block; return; }
                if(world.occupied(step)) {occupied=step.pos();return;}
                failure=world.place(step);
                if(failure!=null) return;
                if(!world.matches(step)) {failure="Placement failed at "+step.pos().toShortString();return;}
                if(!creative) Builder.consumeItem(bag,block.asItem(),1);
            }
            if(block instanceof ChestBlock || block==Blocks.BARREL) storage=step.pos();
            if(block instanceof AbstractFurnaceBlock) smithy=step.pos();
            remaining.merge(block,-1,Integer::sum);
            index++;
        }
    }

    void tick(ServerLevel level,ServerPlayer player,Villager kai,Backpack bp,Survey survey,Survey kaiSurvey,int now) {
        if(failure!=null || done()) return;
        if(index<steps.size() && now>=nextMove) {
            var target=steps.get(index).pos();
            kai.getLookControl().setLookAt(target.getX()+0.5,target.getY()+0.5,target.getZ()+0.5);
            var stand=center.relative(front,plan.brief.depth()/2+3);
            kai.getNavigation().moveTo(stand.getX()+0.5,center.getY(),stand.getZ()+0.5,0.9);
            nextMove=now+30;
        }
        if(!prepDone) {
            tickPrep(level,player,kai,bp,survey,kaiSurvey);
            return;
        }
        int before=index;
        advance(new World(){
            public boolean loaded(Builder.BuildStep s) {
                return level.hasChunkAt(s.pos());
            }
            public boolean matches(Builder.BuildStep s) {
                if(!level.hasChunkAt(s.pos())) return false;
                var cur=level.getBlockState(s.pos());
                Block want=s.primaryBlock();
                if(cur.is(want)) return true;
                if(cur.is(Blocks.DIRT) && (want==Blocks.GRASS_BLOCK || want==Blocks.MYCELIUM || want==Blocks.FARMLAND))
                    return true;
                if(cur.is(Blocks.SEA_LANTERN) && (want instanceof LanternBlock || want instanceof TorchBlock))
                    return true;
                return false;
            }
            public boolean occupied(Builder.BuildStep s) {
                if(s.state().getBlock() instanceof CarpetBlock) return false;
                if(!level.hasChunkAt(s.pos())) return false;
                if(!level.getEntitiesOfClass(LivingEntity.class,new AABB(s.pos()),LivingEntity::isAlive).isEmpty()) return true;
                if(s.multi()==Builder.MultiKind.DOOR && level.hasChunkAt(s.pos().above())
                        && !level.getEntitiesOfClass(LivingEntity.class,new AABB(s.pos().above()),LivingEntity::isAlive).isEmpty())
                    return true;
                if(s.multi()==Builder.MultiKind.BED) {
                    var head=s.pos().relative(s.worldFacing());
                    if(level.hasChunkAt(head) && !level.getEntitiesOfClass(LivingEntity.class,new AABB(head),LivingEntity::isAlive).isEmpty())
                        return true;
                }
                return false;
            }
            private boolean canReplace(BlockPos pos) {
                if(!level.hasChunkAt(pos) || !Wood.permitted(player,level,pos)) return false;
                var cur=level.getBlockState(pos);
                return cur.isAir() || cur.canBeReplaced();
            }
            public String place(Builder.BuildStep s) {
                var pos=s.pos();
                if(!canReplace(pos)) return "Site blocked at "+pos.toShortString();
                var state=s.state();
                boolean placed=switch(s.multi()) {
                    case DOOR -> {
                        if(!canReplace(pos.above())) yield false;
                        boolean ok=Builder.placeDoor(level,pos,state);
                        if(ok) {
                            if(survey!=null) survey.invalidate(pos.above());
                            if(kaiSurvey!=null) kaiSurvey.invalidate(pos.above());
                        }
                        yield ok;
                    }
                    case BED -> {
                        var head=pos.relative(s.worldFacing());
                        if(!canReplace(head)) yield false;
                        boolean ok=Builder.placeBed(level,pos,s.worldFacing(),state);
                        if(ok) {
                            if(survey!=null) survey.invalidate(head);
                            if(kaiSurvey!=null) kaiSurvey.invalidate(head);
                        }
                        yield ok;
                    }
                    default -> {
                        if(state.getBlock() instanceof LanternBlock && !state.canSurvive(level,pos)) {
                            var flipped=state.setValue(LanternBlock.HANGING,!state.getValue(LanternBlock.HANGING));
                            state=flipped.canSurvive(level,pos)?flipped:Blocks.SEA_LANTERN.defaultBlockState();
                        } else if(state.getBlock() instanceof TorchBlock && !state.canSurvive(level,pos)) {
                            state=Blocks.SEA_LANTERN.defaultBlockState();
                        }
                        yield level.setBlockAndUpdate(pos,state);
                    }
                };
                if(!placed) return "Can't place at "+pos.toShortString();
                if(survey!=null) survey.invalidate(pos);
                if(kaiSurvey!=null) kaiSurvey.invalidate(pos);
                return null;
            }
        },bp.storage(),player.isCreative(),index==steps.size()?256:player.isCreative()?12:2);
        if(index!=before) {
            if(!player.isCreative()) bp.markDirty();
            HandVisual.show(kai,steps.get(index-1).primaryBlock().asItem());
            kai.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        }
    }
}
