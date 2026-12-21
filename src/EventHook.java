package companion.mixin;

import companion.Kai;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
abstract class EventHook {
    @Inject(method="gameEvent",at=@At("HEAD"))
    private void kai$hear(Holder<GameEvent> event,Vec3 pos,GameEvent.Context context,CallbackInfo ci) {
        if (event==GameEvent.BLOCK_DESTROY && context.sourceEntity() instanceof net.minecraft.server.level.ServerPlayer p
                && context.affectedState()!=null && context.affectedState().is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE))
            Kai.dug(p);
        if (event==GameEvent.STEP || event==GameEvent.EXPLODE || event==GameEvent.CONTAINER_OPEN)
            Kai.hear((ServerLevel)(Object)this,event.value(),pos,context.sourceEntity());
    }
}
