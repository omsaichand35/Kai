package companion.mixin;

import java.util.UUID;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Minecraft keeps a reserved recipient separately from the entity that threw an item.
@Mixin(ItemEntity.class)
public interface ItemTarget {
    @Accessor("target") UUID kai$getPickupTarget();
}
