package companion.mixin;

import companion.Kai;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.goal.target.TargetGoal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Allows hostile mobs (Skeletons, Creepers, Spiders, Slimes, Blazes, Witches, etc.)
 * whose vanilla target scan looks only for Players to consider Kai as an equal target.
 */
@Mixin(NearestAttackableTargetGoal.class)
abstract class TargetGoalHook extends TargetGoal {
    @Shadow @Final protected Class<?> targetType;
    @Shadow protected LivingEntity target;

    private TargetGoalHook(Mob mob, boolean mustSee) {
        super(mob, mustSee);
    }

    @Inject(method = "findTarget", at = @At("TAIL"))
    private void kai$targetCompanionToo(CallbackInfo ci) {
        if (!(this.mob instanceof Enemy)) return;
        if (this.targetType != Player.class && this.targetType != ServerPlayer.class) return;
        if (!(this.mob.level() instanceof ServerLevel sl)) return;

        Villager kai = Kai.findTargetableKai(sl, this.mob, this.getFollowDistance(), this.mustSee);
        if (kai == null) return;

        double playerSq = (this.target != null && this.target.isAlive()) ? this.mob.distanceToSqr(this.target) : -1.0;
        if (Kai.shouldMobPreferKai(this.mob.distanceToSqr(kai), playerSq)) {
            this.target = kai;
        }
    }
}
