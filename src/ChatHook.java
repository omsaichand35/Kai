package companion.mixin;

import companion.Kai;
import companion.Speech;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ChatHook {
    @org.spongepowered.asm.mixin.Unique
    private final Speech.Dialogue kai$dialogue=new Speech.Dialogue();

    @Inject(method="sendChat",at=@At("HEAD"),cancellable=true)
    private void kai$addressedChat(String message,CallbackInfo ci) {
        var mc=Minecraft.getInstance();
        var server=mc.getSingleplayerServer();
        if (server==null || !mc.isLocalServer() || mc.player==null || mc.getConnection()!=(Object)this) return;
        var input=kai$dialogue.accept(message,System.currentTimeMillis());
        if (input==null) return;
        ci.cancel();
        if (input.notice()!=null) {
            mc.player.sendSystemMessage(Component.literal("<Kai> "+input.notice()));
            return;
        }
        String prompt=input.prompt();
        var id=mc.player.getUUID();
        mc.player.sendSystemMessage(Component.literal("<You> "+message));
        server.execute(()->{
            var owner=server.getPlayerList().getPlayer(id);
            if (owner!=null && server.isSingleplayerOwner(owner.nameAndId())) Kai.chat(owner,prompt);
        });
    }
}
