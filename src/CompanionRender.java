package companion;

import net.minecraft.client.renderer.entity.EntityRendererProvider;

/** Bind the companion model to the current dispatcher and its resource reload cycle. */
public interface CompanionRender {
    void kai$loadModel(EntityRendererProvider.Context context);
}
