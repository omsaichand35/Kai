package companion.mixin;

import companion.Kai;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
abstract class LivingEntityHook {
    @org.spongepowered.asm.mixin.Shadow protected abstract void updateSwingTime();

    // Villagers do not advance the attack animation like players do.
    @Inject(method="tick",at=@At("TAIL"))
    private void kai$advanceSwing(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if ((Object)this instanceof Villager v && (v.level().isClientSide()
                ? Kai.isCompanion(v) : v.entityTags().contains(Kai.TAG))) updateSwingTime();
    }

    @Inject(method="hurtServer", at=@At("HEAD"), cancellable=true)
    private void kai$shieldBlock(ServerLevel level, DamageSource source, float amount, CallbackInfoReturnable<Boolean> ci) {
        if ((Object) this instanceof Villager v && v.entityTags().contains(Kai.TAG)) {
            if (Kai.tryShieldBlock(v, level, source, amount)) {
                ci.setReturnValue(false);
            }
        }
    }
}
