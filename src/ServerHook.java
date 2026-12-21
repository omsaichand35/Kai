package companion.mixin;
import companion.Kai;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(MinecraftServer.class)
abstract class ServerHook {
    @Inject(method="tickServer", at=@At("TAIL"))
    private void kai$tick(CallbackInfo ci) {
        Kai.tick((MinecraftServer)(Object)this);
    }
}
