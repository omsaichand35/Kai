package companion.mixin;

import companion.Kai;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(Villager.class)
abstract class VillagerHook {
    @Inject(method="customServerAiStep", at=@At("HEAD"), cancellable=true)
    private void kai$brain(CallbackInfo ci) {
        Villager v=(Villager)(Object)this;
        if (v.entityTags().contains(Kai.TAG)) {
            if (!v.level().isClientSide() && Kai.isStaleDuplicate(v)) {
                v.discard();
                ci.cancel();
                return;
            }
            v.getNavigation().setCanFloat(true);
            if (v.isInWater()) v.getJumpControl().jump();
            ci.cancel();
        }
    }

    @Inject(method="mobInteract", at=@At("HEAD"), cancellable=true)
    private void kai$trade(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> ci) {
        Villager v=(Villager)(Object)this;
        if (!v.entityTags().contains(Kai.TAG)) return;
        if (!player.level().isClientSide() && player instanceof ServerPlayer sp && hand==InteractionHand.MAIN_HAND) {
            Kai.interact(sp, v);
        }
        ci.setReturnValue(InteractionResult.SUCCESS);
    }
}
