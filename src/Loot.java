package companion;

import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import companion.mixin.ItemTarget;

/** Contact pickup never takes control of navigation. Longer detours run only while following. */
final class Loot {
    static final double REACH=2.3;
    static final double SEARCH=9.0;
    private static final int TARGET_TIMEOUT_TICKS = 100;
    private static final int IGNORE_FAILED_TICKS = 140;

    private static final Set<Item> HIGH_VALUE_LOOT = Set.of(
        Items.ARROW, Items.SPECTRAL_ARROW, Items.TIPPED_ARROW,
        Items.COAL, Items.CHARCOAL, Items.RAW_IRON, Items.RAW_COPPER, Items.RAW_GOLD,
        Items.IRON_INGOT, Items.COPPER_INGOT, Items.GOLD_INGOT, Items.DIAMOND,
        Items.EMERALD, Items.LAPIS_LAZULI, Items.REDSTONE, Items.QUARTZ,
        Items.AMETHYST_SHARD, Items.ANCIENT_DEBRIS, Items.NETHERITE_SCRAP, Items.OBSIDIAN,
        Items.IRON_NUGGET, Items.GOLD_NUGGET, Items.FLINT,
        Items.BONE, Items.GUNPOWDER, Items.STRING, Items.SPIDER_EYE, Items.ENDER_PEARL,
        Items.BLAZE_ROD, Items.PHANTOM_MEMBRANE, Items.SLIME_BALL, Items.MAGMA_CREAM,
        Items.GHAST_TEAR, Items.PRISMARINE_SHARD, Items.PRISMARINE_CRYSTALS,
        Items.GLOWSTONE_DUST, Items.FEATHER, Items.LEATHER, Items.INK_SAC, Items.GLOW_INK_SAC,
        Items.RABBIT_HIDE, Items.RABBIT_FOOT, Items.ARMADILLO_SCUTE,
        Items.TORCH, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE, Items.TOTEM_OF_UNDYING
    );

    private Loot() {}

    static boolean isPriorityLoot(Item item) {
        if (item == null || item == Items.AIR) return false;
        if (HIGH_VALUE_LOOT.contains(item) || Survival.isArrowItem(item)) return true;
        if (Forest.isSaplingItem(item) || Tooling.toolKind(item) != Tooling.ToolKind.HAND) return true;
        if (item == Items.SHIELD || item instanceof BowItem || item instanceof BlockItem bi && Wood.RECIPES.containsKey(bi.getBlock())) {
            return true;
        }
        String path = BuiltInRegistries.ITEM.getKey(item).getPath();
        return path.endsWith("_ore") || path.endsWith("_ingot") || path.endsWith("_helmet")
            || path.endsWith("_chestplate") || path.endsWith("_leggings") || path.endsWith("_boots");
    }

    static boolean canPickUp(ItemStack stack,SimpleContainer bag,boolean delayed,UUID target,UUID kai) {
        return !delayed && (target==null || target.equals(kai)) && stack!=null && !stack.isEmpty()
            && bag!=null && bag.canAddItem(stack);
    }

    static boolean withinRange(double distance,boolean allowMove) {
        return distance <= (allowMove ? SEARCH : REACH);
    }

    static boolean eligible(ItemEntity e,Villager v,SimpleContainer bag,boolean allowMove) {
        if (e==null || !e.isAlive() || e.level()!=v.level() || e.isInLava()
                || !withinRange(e.distanceTo(v),allowMove)) return false;
        // A Q-drop's thrower isn't its exclusive recipient. Only a real pickup lock matters.
        if (!canPickUp(e.getItem(),bag,e.hasPickUpDelay(),((ItemTarget)e).kai$getPickupTarget(),v.getUUID()))
            return false;
        if (!v.hasLineOfSight(e)) return false;
        return e.distanceTo(v)<=REACH || !Miner.hasAdjacentLava(
            Miner.serverWorld((ServerLevel)v.level()),e.blockPosition());
    }

    static ItemStack insert(SimpleContainer bag,ItemStack ground) {
        return bag.addItem(ground.copy());
    }

    static int collect(Villager v,SimpleContainer bag,ItemEntity e) {
        if (!eligible(e,v,bag,false)) return 0;
        int before=e.getItem().getCount();
        var rest=insert(bag,e.getItem());
        int taken=before-rest.getCount();
        if (taken<=0) return 0;
        if (rest.isEmpty()) {
            v.take(e,taken);
            e.discard();
        } else e.setItem(rest);
        v.level().playSound(null,v.getX(),v.getY(),v.getZ(),
            SoundEvents.ITEM_PICKUP,SoundSource.NEUTRAL,.25f,1.4f);
        return taken;
    }

    static final class Buddy {
        private UUID activeTarget;
        private int deadline;
        private final Map<UUID,Integer> ignoredUntil=new HashMap<>();

        void reset() {
            activeTarget=null;
            ignoredUntil.clear();
        }

        void touch(Villager v,SimpleContainer bag,Autonomy autonomy) {
            if (v.isSleeping()) return;
            for (var e:v.level().getEntitiesOfClass(ItemEntity.class,v.getBoundingBox().inflate(REACH))) {
                int taken=collect(v,bag,e);
                if (taken==0) continue;
                if (e.getUUID().equals(activeTarget)) activeTarget=null;
                if (autonomy!=null) autonomy.pickedUp(e.getUUID(),taken);
            }
        }

        boolean tick(ServerPlayer p,Villager v,SimpleContainer bag,Doors.PassageController doors,
                     int now,boolean allowMove) {
            if (!allowMove || v.level()!=p.level()) { activeTarget=null; return false; }
            ServerLevel level=p.level();
            ignoredUntil.values().removeIf(until->until<=now);
            ItemEntity chosen=null;
            if (activeTarget!=null) {
                if (level.getEntity(activeTarget) instanceof ItemEntity e && eligible(e,v,bag,true)) {
                    if (now<deadline) chosen=e;
                    else ignoredUntil.put(activeTarget,now+IGNORE_FAILED_TICKS);
                }
                if (chosen==null) activeTarget=null;
            }
            if (chosen==null) {
                chosen=level.getEntitiesOfClass(ItemEntity.class,v.getBoundingBox().inflate(SEARCH),
                    e->!ignoredUntil.containsKey(e.getUUID()) && eligible(e,v,bag,true))
                    .stream().min(Comparator.comparingDouble(e->e.distanceTo(v)
                        -(e.getOwner()==p?5:0)-(isPriorityLoot(e.getItem().getItem())?2.5:0))).orElse(null);
                if (chosen==null) return false;
                activeTarget=chosen.getUUID();
                deadline=now+TARGET_TIMEOUT_TICKS;
            }
            if (chosen.distanceTo(v)<=REACH) {
                collect(v,bag,chosen);
                activeTarget=null;
                return false;
            }
            doors.preparePath(p,v,chosen.blockPosition(),now);
            v.getNavigation().moveTo(chosen,.82);
            return true;
        }
    }
}
