package companion;

import java.util.UUID;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Item;

/** Single-player only. Publish immutable short-lived gestures, never inventory stacks. */
final class HandVisual {
    record Cue(UUID owner, long tick, Item item) {
        boolean active(UUID who,long now) {
            return owner.equals(who) && now>=tick-2 && now<tick+9;
        }
    }
    private static volatile Cue shown,guard;
    static void show(Villager kai,Item item) {
        shown=new Cue(kai.getUUID(),kai.level().getGameTime(),item);
    }
    static void block(Villager kai) {
        guard=new Cue(kai.getUUID(),kai.level().getGameTime(),null);
    }
    static Item shown(Villager kai) {
        var cue=shown;
        return cue!=null && cue.active(kai.getUUID(),kai.level().getGameTime())?cue.item():null;
    }
    static boolean blocking(Villager kai) {
        var cue=guard;
        return cue!=null && cue.active(kai.getUUID(),kai.level().getGameTime());
    }
}
