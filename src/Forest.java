package companion;

import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

final class Forest {
    static final int RADIUS=64;
    static final Map<Block,Item> SAPLINGS=Map.of(
        Blocks.OAK_LOG,Items.OAK_SAPLING,
        Blocks.SPRUCE_LOG,Items.SPRUCE_SAPLING,
        Blocks.BIRCH_LOG,Items.BIRCH_SAPLING,
        Blocks.JUNGLE_LOG,Items.JUNGLE_SAPLING,
        Blocks.ACACIA_LOG,Items.ACACIA_SAPLING,
        Blocks.CHERRY_LOG,Items.CHERRY_SAPLING,
        Blocks.DARK_OAK_LOG,Items.DARK_OAK_SAPLING,
        Blocks.PALE_OAK_LOG,Items.PALE_OAK_SAPLING,
        Blocks.MANGROVE_LOG,Items.MANGROVE_PROPAGULE);

    static Item saplingForLog(Block log) {
        return SAPLINGS.get(log);
    }

    static boolean isSaplingItem(Item item) {
        return SAPLINGS.containsValue(item);
    }

    static boolean isTreeSoil(Block ground) {
        return ground==Blocks.GRASS_BLOCK || ground==Blocks.DIRT || ground==Blocks.PODZOL
            || ground==Blocks.COARSE_DIRT || ground==Blocks.ROOTED_DIRT || ground==Blocks.MOSS_BLOCK
            || ground==Blocks.MYCELIUM || ground==Blocks.MUD;
    }

    static boolean canReplantOffline(Block ground,BlockState atStump,Block log) {
        Item sapling=saplingForLog(log);
        if (sapling==null || atStump==null) return false;
        boolean soil=isTreeSoil(ground) || (ground==Blocks.CLAY && log==Blocks.MANGROVE_LOG);
        return soil && (atStump.isAir() || (atStump.canBeReplaced() && atStump.getFluidState().isEmpty()));
    }

    static boolean tryReplantSapling(ServerPlayer p,Villager v,SimpleContainer bag,BlockPos stumpPos,Block log,Survey survey) {
        if (p==null || v==null || bag==null || stumpPos==null || log==null) return false;
        Item saplingItem=saplingForLog(log);
        if (saplingItem==null || bag.countItem(saplingItem)<=0) return false;
        ServerLevel level=ChunkAnchor.levelOf(v,p);
        if (!level.hasChunkAt(stumpPos) || !Wood.permitted(p,level,stumpPos)) return false;
        if (v.getEyePosition().distanceTo(Vec3.atCenterOf(stumpPos))>4.5) return false;
        BlockState atStump=level.getBlockState(stumpPos);
        if (!atStump.isAir() && (!atStump.canBeReplaced() || !atStump.getFluidState().isEmpty()
                || atStump.getBlock() instanceof SaplingBlock)) {
            return false;
        }
        Block saplingBlock=Block.byItem(saplingItem);
        if (saplingBlock==Blocks.AIR) return false;
        BlockState plantState=saplingBlock.defaultBlockState();
        if (!plantState.canSurvive(level,stumpPos)) return false;
        if (!Miner.consumeScaffoldItem(bag,saplingItem)) return false;
        level.setBlockAndUpdate(stumpPos,plantState);
        level.playSound(null,stumpPos.getX()+0.5,stumpPos.getY()+0.5,stumpPos.getZ()+0.5,
            plantState.getSoundType().getPlaceSound(),SoundSource.BLOCKS,0.9f,1.0f);
        v.swing(InteractionHand.MAIN_HAND);
        v.getLookControl().setLookAt(stumpPos.getX()+0.5,stumpPos.getY()+0.5,stumpPos.getZ()+0.5);
        if (survey!=null) survey.invalidate(stumpPos);
        return true;
    }
    static double distance(BlockPos a,BlockPos b) {
        return Math.hypot((double)a.getX()-b.getX(),(double)a.getZ()-b.getZ());
    }

    // Square rings start near Kai and sweep around the player. Only visit each point once.
    static List<BlockPos> route(BlockPos origin,Collection<BlockPos> remembered) {
        var list=new LinkedHashSet<BlockPos>();
        remembered.stream().filter(p->distance(origin,p)<=RADIUS && distance(origin,p)>6)
            .sorted(Comparator.comparingDouble(p->distance(origin,p))).limit(3).forEach(list::add);
        for (int r=1;r<=5;r++) {
            for (int side=0;side<4;side++) for(int i=-r;i<r;i++) {
                int x=i,z=-r;
                for(int s=0;s<side;s++) { int tmp=x; x=-z; z=tmp; }
                var pos=origin.offset(x*12,0,z*12);
                if (distance(origin,pos)<=RADIUS) list.add(pos);
            }
        }
        return List.copyOf(list);
    }

    static final class Memory {
        private final Path file;
        private final List<Atlas.Spot> trees=new ArrayList<>();
        Memory(Path root) {
            file=root.resolve("kai-forests.txt");
            if (!Files.exists(file)) return;
            try (var lines=Files.lines(file)) {
                lines.limit(24).forEach(line->{
                    try { trees.add(Atlas.Spot.parse(line)); } catch (IllegalArgumentException ignored) {}
                });
            } catch(IOException | java.io.UncheckedIOException ignored) {}
        }
        List<BlockPos> nearby(String dimension) {
            return trees.stream().filter(s->s.dimension().equals(dimension)).map(Atlas.Spot::pos).toList();
        }
        boolean remember(String dimension,BlockPos pos) {
            trees.removeIf(s->s.dimension().equals(dimension) && distance(s.pos(),pos)<6);
            trees.addFirst(new Atlas.Spot(dimension,pos.immutable()));
            while(trees.size()>24) trees.removeLast();
            try {
                Files.write(file,trees.stream().map(Atlas.Spot::serialize).toList());
                return true;
            } catch(IOException ignored) { return false; }
        }
    }

    // Reject beams, isolated logs, player-placed leaves and trunks on constructed floors.
    record Tree(BlockPos root,Block log,int height) {}
    static Tree tree(BlockPos root,Function<BlockPos,BlockState> read) {
        var ground=read.apply(root.below()).getBlock();
        if (!isTreeSoil(ground)) return null;
        Block log=read.apply(root).getBlock();
        if (!Wood.RECIPES.containsKey(log)) return null;
        int h=0;
        while (h<20 && read.apply(root.above(h)).getBlock()==log) {
            var state=read.apply(root.above(h));
            if (state.getValue(RotatedPillarBlock.AXIS)!=net.minecraft.core.Direction.Axis.Y) return null;
            if (h<4) for (var d:net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var neighbor=read.apply(root.above(h).relative(d)).getBlock();
                if (Wood.RECIPES.containsValue(neighbor.asItem()) || neighbor==Blocks.CHEST
                    || neighbor==Blocks.CRAFTING_TABLE || neighbor==Blocks.GLASS || neighbor==Blocks.COBBLESTONE)
                    return null;
            }
            h++;
        }
        if (h<3 || h>=20) return null;
        int leaves=0;
        for(int y=h-2;y<=h+1;y++) for(int x=-2;x<=2;x++) for(int z=-2;z<=2;z++) {
            var s=read.apply(root.offset(x,y,z));
            if (s.getBlock() instanceof LeavesBlock && !s.getValue(LeavesBlock.PERSISTENT)) leaves++;
        }
        return leaves>=6?new Tree(root.immutable(),log,h):null;
    }

    // Transfer only what this trip added. Other bag contents remain Kai's.
    static int deliver(SimpleContainer bag,Map<Item,Integer> cargo,java.util.function.Consumer<ItemStack> insert) {
        int sent=0;
        for(int i=0;i<bag.getContainerSize();i++) {
            var stack=bag.getItem(i);
            if (stack.isEmpty()) continue;
            var item=stack.getItem();
            int remaining=cargo.getOrDefault(item,0);
            int n=Math.min(remaining,stack.getCount());
            if (n<=0) continue;
            var portion=stack.copyWithCount(n);
            insert.accept(portion);
            int accepted=n-portion.getCount();
            if (accepted<=0) continue;
            bag.removeItem(i,accepted);
            cargo.put(item,remaining-accepted);
            sent+=accepted;
        }
        return sent;
    }

    /**
     * Tracks recently felled tree stumps and automatically collects nearby fallen saplings
     * to replant cleared trees.
     */
    static final class Replanter {
        record Stump(String dim,BlockPos pos,Block log,int expireTick) {}

        private final List<Stump> pending=new ArrayList<>();
        private int replantedCount;

        int pendingCount() { return pending.size(); }
        int replantedCount() { return replantedCount; }

        void recordStump(String dim,BlockPos pos,Block log,int now) {
            if (dim==null || pos==null || saplingForLog(log)==null) return;
            BlockPos imm=pos.immutable();
            pending.removeIf(s->s.dim().equals(dim) && s.pos().equals(imm));
            pending.addFirst(new Stump(dim,imm,log,now+3600));
            while (pending.size()>16) pending.removeLast();
        }

        void finishTree(ServerPlayer p,Villager v,SimpleContainer bag,BlockPos root,Block log,Survey survey,int now) {
            if (p==null || v==null || root==null || log==null) return;
            String dim=ChunkAnchor.levelOf(v,p).dimension().identifier().toString();
            if (tryReplantSapling(p,v,bag,root,log,survey)) {
                replantedCount++;
                pending.removeIf(s->s.dim().equals(dim) && s.pos().equals(root));
                return;
            }
            recordStump(dim,root,log,now);
        }

        boolean tick(ServerPlayer p,Villager v,SimpleContainer bag,Doors.PassageController doors,
                     Survey survey,int now,boolean allowMove,boolean busy) {
            if (p==null || v==null || !v.isAlive() || bag==null) return false;
            ServerLevel level=ChunkAnchor.levelOf(v,p);
            String dim=level.dimension().identifier().toString();
            boolean sameDim=p.level()==level;

            var it=pending.iterator();
            while (it.hasNext()) {
                Stump s=it.next();
                if (now>s.expireTick()) { it.remove(); continue; }
                if (!s.dim().equals(dim) || !level.hasChunkAt(s.pos())) continue;
                BlockState cur=level.getBlockState(s.pos());
                if (cur.getBlock() instanceof SaplingBlock) {
                    it.remove();
                    continue;
                }
                if (!cur.isAir() && (!cur.canBeReplaced() || !cur.getFluidState().isEmpty())) {
                    it.remove();
                    continue;
                }
                if (v.getEyePosition().distanceTo(Vec3.atCenterOf(s.pos()))<=4.5
                        && tryReplantSapling(p,v,bag,s.pos(),s.log(),survey)) {
                    it.remove();
                    replantedCount++;
                    return false;
                }
            }

            if (busy) return false;

            // Sweep nearby fallen saplings if Kai has pending stumps or low sapling stock.
            int totalSaplings=0;
            for (Item item:SAPLINGS.values()) totalSaplings+=bag.countItem(item);
            boolean needSaplings=!pending.isEmpty() || totalSaplings<4;
            if (needSaplings) {
                var drop=level.getEntitiesOfClass(ItemEntity.class,v.getBoundingBox().inflate(7.5),
                    e->e.isAlive() && !e.hasPickUpDelay() && !e.isInWater()
                        && (!sameDim || e.distanceTo(p)<=14.0) && isSaplingItem(e.getItem().getItem())
                        && bag.canAddItem(e.getItem()) && v.hasLineOfSight(e))
                    .stream().min(Comparator.comparingDouble(e->e.distanceTo(v)));
                if (drop.isPresent()) {
                    ItemEntity itemEnt=drop.get();
                    if (itemEnt.distanceTo(v)<=1.85) {
                        var leftover=bag.addItem(itemEnt.getItem().copy());
                        if (leftover.isEmpty()) itemEnt.discard();
                        else itemEnt.setItem(leftover);
                    } else if (allowMove) {
                        if (doors!=null) doors.preparePath(p,v,itemEnt.blockPosition(),now);
                        v.getNavigation().moveTo(itemEnt,0.68);
                        return true;
                    }
                }
            }

            if (!allowMove) return false;
            Stump walkTarget=null;
            double bestDist=Double.POSITIVE_INFINITY;
            for (Stump s:pending) {
                if (!s.dim().equals(dim)) continue;
                Item needSapling=saplingForLog(s.log());
                if (needSapling==null || bag.countItem(needSapling)<=0) continue;
                if (sameDim && s.pos().distSqr(p.blockPosition())>16*16) continue;
                double d=s.pos().distSqr(v.blockPosition());
                if (d<=12*12 && d<bestDist) {
                    bestDist=d;
                    walkTarget=s;
                }
            }
            if (walkTarget!=null) {
                if (doors!=null) doors.preparePath(p,v,walkTarget.pos(),now);
                v.getNavigation().moveTo(walkTarget.pos().getX()+0.5,walkTarget.pos().getY(),walkTarget.pos().getZ()+0.5,0.68);
                return true;
            }
            return false;
        }
    }
}


