package companion;

import java.lang.ref.WeakReference;
import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;

/** Short-lived motor state. No model requests, persistent goals or world searches on fast frames. */
final class Body {
    static final int INTERVAL=10;

    // Only the slow frame validates drops, permissions, inventory and commits the break.
    static int advance(Villager v,BlockPos target,int progress,int duration) {
        if (target==null || progress<=0 || progress>=duration-1) return progress;
        var center=Vec3.atCenterOf(target);
        if (v.getEyePosition().distanceToSqr(center)>16 || v.level().isEmptyBlock(target)) return progress;
        v.getLookControl().setLookAt(center.x,center.y,center.z);
        if(!v.swinging) v.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        int next=progress+1;
        if (stage(next,duration)!=stage(progress,duration))
            v.level().destroyBlockProgress(v.getId(),target,stage(next,duration));
        return next;
    }

    static int stage(int progress,int duration) {
        return Math.min(9,progress*9/Math.max(1,duration-1));
    }

    private WeakReference<Villager> actor=new WeakReference<>(null);
    private Vec3 focus;
    private int until,priority,nextStep,nextSocial,nextMob,nextJump,nextBed;
    private BlockPos bed;
    private int approachUntil;
    private boolean crouched,near,watching;
    boolean idle;

    Villager current() { return actor.get(); }
    void bind(Villager v) {
        if (current()==v) return;
        actor=new WeakReference<>(v);
        focus=null;
        bed=null;
        crouched=near=watching=idle=false;
        until=nextBed=nextSocial=nextStep=nextMob=nextJump=0;
    }

    static int earshot(GameEvent e) {
        return e==GameEvent.EXPLODE.value()?32:e==GameEvent.CONTAINER_OPEN.value()?12:e==GameEvent.STEP.value()?7:0;
    }

    void hear(GameEvent e,Vec3 pos,Entity source,int now) {
        Villager v=current();
        int range=earshot(e);
        if (v==null || source==v || range==0 || v.distanceToSqr(pos)>range*range) return;
        if (e==GameEvent.STEP.value()) {
            if (now<nextStep) return;
            nextStep=now+54;
            glance(pos.add(0,1,0),now,12,1);
        } else if (e==GameEvent.EXPLODE.value()) glance(pos,now,28,5);
        else glance(pos,now,20,4);
    }

    private void glance(Vec3 at,int now,int length,int weight) {
        if (now<until && priority>=weight) return;
        focus=at;
        priority=weight;
        until=now+length;
    }

    static boolean eyeContact(Vec3 view,Vec3 toKai) {
        return toKai.lengthSqr()<=100 && view.dot(toKai.normalize())>0.986;
    }

    private void look(ServerPlayer p,Villager v,int now,boolean slow) {
        boolean close=p.level()==v.level() && p.distanceToSqr(v)<12.25;
        boolean facing=p.level()==v.level() && eyeContact(p.getLookAngle(),v.getEyePosition().subtract(p.getEyePosition()));
        if (((close && !near) || (facing && !watching)) && now>=nextSocial && v.hasLineOfSight(p)) {
            glance(p.getEyePosition(),now,23,3);
            nextSocial=now+48;
        }
        near=close;
        watching=facing;
        if (slow && now>=nextMob && now>=until) {
            nextMob=now+60;
            v.level().getEntitiesOfClass(Mob.class,v.getBoundingBox().inflate(22,7,22),
                m->m!=v && m.isAlive() && m.distanceToSqr(v)>144 && m.distanceToSqr(v)<=484)
                .stream().sorted(Comparator.comparingDouble(m->m.distanceToSqr(v)))
                .limit(4).filter(v::hasLineOfSight).findFirst()
                .ifPresent(m->glance(m.getEyePosition(),now,17,2));
        }
        if (focus!=null && now<until) {
            var at=priority==3?p.getEyePosition():focus;
            v.getLookControl().setLookAt(at.x,at.y,at.z,12,9);
        }
    }

    static boolean spare(Villager v,BlockPos pos) {
        var level=v.level();
        if (!level.hasChunkAt(pos)) return false;
        var s=level.getBlockState(pos);
        if (!(s.getBlock() instanceof BedBlock) || s.getValue(BedBlock.PART)!=BedPart.HEAD
                || s.getValue(BedBlock.OCCUPIED)) return false;
        var foot=pos.relative(s.getValue(BedBlock.FACING).getOpposite());
        if (!level.hasChunkAt(foot)) return false;
        var f=level.getBlockState(foot);
        return f.is(s.getBlock()) && !f.getValue(BedBlock.OCCUPIED) && f.getValue(BedBlock.PART)==BedPart.FOOT
            && f.getValue(BedBlock.FACING)==s.getValue(BedBlock.FACING)
            && level.isEmptyBlock(pos.above()) && level.isEmptyBlock(foot.above());
    }

    // Wingman may place a bed just after our search missed. Recheck on the next slow frame.
    void bedPlaced(int now) { nextBed=now+INTERVAL; }

    private boolean sleep(ServerPlayer p,Villager v,int now,boolean slow,boolean free) {
        if (!free || p.level()!=v.level() || !p.isSleeping() || !p.level().isDarkOutside()
            || v.hurtTime>0 || v.isOnFire() || v.isPassenger()) {
            if (v.isSleeping()) v.stopSleeping();
            if (bed!=null) v.getNavigation().stop();
            bed=null;
            return false;
        }
        if (v.isSleeping()) return true;
        BlockPos origin=p.getSleepingPos().orElse(p.blockPosition());
        if (bed!=null && (!spare(v,bed) || bed.distSqr(origin)>25)) bed=null;
        if (bed!=null && now>=approachUntil) {
            v.getNavigation().stop();
            bed=null;
            nextBed=now+40;
        }
        if (bed==null && slow && now>=nextBed && v.distanceToSqr(p)<144) {
            nextBed=now+40;
            approachUntil=now+80;
            bed=BlockPos.betweenClosedStream(origin.offset(-4,-1,-4),origin.offset(4,1,4))
                .filter(b->b.distSqr(origin)<=25 && spare(v,b)).map(BlockPos::immutable)
                .min(Comparator.comparingDouble(origin::distSqr)).orElse(null);
        }
        if (bed==null) return false;
        if (v.distanceToSqr(Vec3.atCenterOf(bed))<3.24 && v.level().clip(new net.minecraft.world.level.ClipContext(
                v.getEyePosition(),Vec3.atCenterOf(bed),net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE,v)).getBlockPos().equals(bed)) {
            v.getNavigation().stop();
            v.startSleeping(bed);
        } else if (slow && v.getNavigation().isDone() && !v.getNavigation().moveTo(bed.getX()+.5,bed.getY(),bed.getZ()+.5,.75)) {
            bed=null;
        }
        return bed!=null;
    }

    private void feet(Villager v,int now) {
        var path=v.getNavigation().getPath();
        var here=v.blockPosition();
        var level=v.level();
        boolean walking=path!=null && !path.isDone();
        var node=walking?path.getNextNodePos():here;
        if (walking && node.getY()>v.getY()+.55 && v.horizontalCollision && now>=nextJump) {
            if (v.onGround()) { v.getJumpControl().jump(); nextJump=now+8; }
            else if (v.onClimbable()) {
                var velocity=v.getDeltaMovement();
                v.setDeltaMovement(velocity.x,Math.min(.2,Math.max(0,velocity.y)+.04),velocity.z);
            }
        }
        boolean caution=false;
        if (v.onGround() && !v.isPassenger() && !v.isInWater()) {
            for (var d:net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var edge=here.relative(d);
                if (!level.hasChunkAt(edge)) continue;
                if (level.getFluidState(edge).is(FluidTags.LAVA) || level.getFluidState(edge.below()).is(FluidTags.LAVA)
                    || (level.isEmptyBlock(edge) && level.isEmptyBlock(edge.below())
                    && level.isEmptyBlock(edge.below(2)) && level.isEmptyBlock(edge.below(3)))) {
                    caution=true;
                    break;
                }
            }
        }
        if (caution && v.getPose()==Pose.STANDING) {
            v.setShiftKeyDown(true);
            v.setPose(Pose.CROUCHING);
            crouched=true;
        } else if (!caution && crouched) {
            v.setShiftKeyDown(false);
            if (v.getPose()==Pose.CROUCHING) v.setPose(Pose.STANDING);
            crouched=false;
        }
    }

    boolean tick(ServerPlayer p,Villager v,Backpack bp,int now,boolean slow,boolean free) {
        boolean resting=sleep(p,v,now,slow,free);
        if (resting && crouched) {
            v.setShiftKeyDown(false);
            if (v.getPose()==Pose.CROUCHING) v.setPose(Pose.STANDING);
            crouched=false;
        }
        if (slow) {
            var pos=v.blockPosition();
            boolean torch=!resting && bp.gear().getItem(4).isEmpty() && bp.storage().countItem(Items.TORCH)>0
                && v.level().getBrightness(LightLayer.SKY,pos)<5 && v.level().getBrightness(LightLayer.BLOCK,pos)<7;
            if (torch) v.setItemSlot(EquipmentSlot.OFFHAND,new ItemStack(Items.TORCH));
        }
        if (resting) return true;
        feet(v,now);
        look(p,v,now,slow);
        return false;
    }
}
