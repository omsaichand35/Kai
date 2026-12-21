package companion.mixin;

import companion.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
abstract class KaiDispatchHook implements CompanionRender {
    @Unique private KaiRenderer kai$model;

    @Override public void kai$loadModel(EntityRendererProvider.Context context) {
        kai$model=new KaiRenderer(context);
    }

    @Inject(method="getRenderer(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
        at=@At("HEAD"),cancellable=true)
    private void kai$extract(Entity entity,CallbackInfoReturnable<EntityRenderer<?,?>> result) {
        if(kai$model!=null && entity instanceof Villager && Kai.isCompanion(entity)) result.setReturnValue(kai$model);
    }

    @Inject(method="getRenderer(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
        at=@At("HEAD"),cancellable=true)
    private void kai$submit(EntityRenderState state,CallbackInfoReturnable<EntityRenderer<?,?>> result) {
        if(kai$model!=null && state instanceof KaiRenderer.State) result.setReturnValue(kai$model);
    }
}
