package companion.mixin;
import companion.Kai;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Commands.class)
abstract class CommandHook {
    @Inject(method="<init>", at=@At("RETURN"))
    private void kai$commands(CallbackInfo ci) {
        Kai.register(((Commands)(Object)this).getDispatcher());
    }
}
