package companion.mixin;

import companion.Kai;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Zombie.class)
abstract class ZombieHook {
    // False leaves the normal death path intact so Kai can respawn with his saved backpack.
    @Inject(method="convertVillagerToZombieVillager", at=@At("HEAD"), cancellable=true)
    private void kai$preventInfection(ServerLevel level, Villager victim, CallbackInfoReturnable<Boolean> result) {
        if (Kai.blocksZombification(victim.entityTags())) result.setReturnValue(false);
    }
}
