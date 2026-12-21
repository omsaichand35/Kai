package companion.mixin;

import companion.CompanionRender;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.VillagerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VillagerRenderer.class)
abstract class KaiModelHook {
    @Inject(method="<init>",at=@At("RETURN"))
    private void kai$init(EntityRendererProvider.Context context, CallbackInfo info) {
        ((CompanionRender)context.getEntityRenderDispatcher()).kai$loadModel(context);
    }
}
