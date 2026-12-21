package companion.mixin;

import companion.Kai;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla Slimes and Magma Cubes only trigger contact damage via playerTouch() and IronGolem checks in push().
 * Extend push contact damage so Slimes actually hurt Kai when targeting him.
 */
@Mixin(Slime.class)
abstract class SlimeHook {
    @Shadow protected abstract boolean isDealsDamage();
    @Shadow protected abstract void dealDamage(LivingEntity target);

    @Inject(method = "push", at = @At("TAIL"))
    private void kai$slimeDamage(Entity entity, CallbackInfo ci) {
        if (entity instanceof Villager v && v.entityTags().contains(Kai.TAG) && this.isDealsDamage()) {
            this.dealDamage(v);
        }
    }
}
