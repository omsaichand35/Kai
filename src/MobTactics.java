package companion;

import java.util.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.monster.creaking.Creaking;
import net.minecraft.world.item.*;
import static net.minecraft.world.entity.EntityType.*;
import static companion.Tactics.Move.*;

/** Match the threat's actual phase and loadout, then compare usable counters. */
final class MobTactics {
    enum Style { GOLEM, FIRE, FUSE, RUSH, ARCHER, CASTER, HEAVY, SWARM, AMBUSH,
                 FLYER, DIVE, MELEE_ONLY, BEAM, SHELL, BOSS, EVADE, STANDARD }
    private static final Map<EntityType<?>,Style> styles=new IdentityHashMap<>();
    private static void group(Style style,EntityType<?>... types) {
        for(var type:types) styles.put(type,style);
    }
    static {
        group(Style.GOLEM,IRON_GOLEM);
        group(Style.FIRE,BLAZE);
        group(Style.FUSE,CREEPER);
        group(Style.RUSH,ZOMBIE,ZOMBIE_VILLAGER,HUSK,DROWNED,ZOMBIFIED_PIGLIN,PIGLIN);
        group(Style.ARCHER,SKELETON,STRAY,BOGGED,PARCHED,PILLAGER,ILLUSIONER);
        group(Style.CASTER,WITCH,EVOKER);
        group(Style.HEAVY,RAVAGER,HOGLIN,ZOGLIN,PIGLIN_BRUTE,VINDICATOR,WITHER_SKELETON,GIANT);
        group(Style.SWARM,SILVERFISH,ENDERMITE,SLIME,MAGMA_CUBE);
        group(Style.AMBUSH,SPIDER,CAVE_SPIDER);
        group(Style.FLYER,GHAST,ENDER_DRAGON);
        group(Style.DIVE,PHANTOM,VEX);
        group(Style.MELEE_ONLY,ENDERMAN,BREEZE);
        group(Style.BEAM,GUARDIAN,ELDER_GUARDIAN);
        group(Style.SHELL,SHULKER);
        group(Style.BOSS,WITHER);
        group(Style.EVADE,WARDEN,CREAKING);
    }
    static Style style(EntityType<?> type) {return styles.getOrDefault(type,Style.STANDARD);}
    static Style current(Mob mob) {
        if(mob instanceof WitherBoss boss) {
            if(boss.getInvulnerableTicks()>0) return Style.EVADE;
            if(boss.isPowered()) return Style.MELEE_ONLY;
        }
        if(mob instanceof Creaking tree && !tree.isHeartBound()) return Style.RUSH;
        if(mob instanceof Shulker shell && shell.getClientPeekAmount(1f)<.05f) return Style.SHELL;
        if(mob instanceof Shulker) return Style.ARCHER;
        var held=mob.getMainHandItem();
        if(held.is(Items.CROSSBOW) || held.is(Items.BOW) || held.is(Items.TRIDENT)) return Style.ARCHER;
        return style(mob.getType());
    }
    static boolean sheltered(Miner.World w,net.minecraft.core.BlockPos feet) {
        var roof=feet.above(2);
        return Tactics.safeFooting(w,feet) && w.inBounds(roof) && w.isSolid(roof)
            && !Miner.isFluidOrHazard(w.state(roof)) && !Miner.isFallingBlock(w.state(roof).getBlock());
    }

    static boolean preferSnow(Style style,double distance,boolean snow,boolean bow) {
        return style==Style.FIRE && snow && distance>=2 && (distance<=10 || !bow && distance<=14);
    }

    static boolean canTargetGolem(boolean targetingTeam,boolean hitTeam,boolean playerAttacked) {
        return targetingTeam || hitTeam || playerAttacked;
    }
    static double urgency(Style style) {
        return switch(style) {
            case CASTER,FIRE -> 9;
            case ARCHER,BEAM,DIVE -> 6;
            case HEAVY,GOLEM,EVADE -> 5;
            default -> 0;
        };
    }
    record Options(Style style,boolean bow,boolean snow,boolean clear,boolean tower,
                   boolean elevated,boolean reachable,boolean recovering,boolean airborne) {}

    static Tactics.Move choose(Tactics.Contact c,float hp,int nearby,boolean move,boolean busy,
                               boolean armed,boolean extended,Options o) {
        if(!c.active()) return WATCH;
        double d=c.distance();
        var escape=move?RETREAT:WATCH;
        var adjust=move && !extended?SIDESTEP:WATCH;
        if(o.style==Style.EVADE) return d<15?escape:WATCH;
        if(c.primed() && d<=8 || o.style==Style.FUSE && d<4.5 &&
                (o.bow || !o.reachable || o.recovering || !armed || hp<12 || !move)) return escape;
        if(hp<=6 && d<6 || nearby>=3 && hp<14 && d<6) return escape;
        if(o.style==Style.GOLEM) {
            if(o.elevated) {
                if(o.reachable) return STRIKE;
                return o.bow && o.clear?AIM:GUARD;
            }
            if(move && !extended && o.tower && d<=8 && nearby<=1) return PILLAR;
            if(d<5) return escape;
            return o.bow?(o.clear?AIM:adjust):WATCH;
        }
        if(preferSnow(o.style,d,o.snow,o.bow))
            return o.clear?THROW:adjust;
        if(o.style==Style.SHELL) return o.reachable && armed?STRIKE:WATCH;
        boolean melee=o.style==Style.MELEE_ONLY;
        boolean heavy=o.style==Style.HEAVY || o.style==Style.AMBUSH;
        if(heavy && d<4.5 && (o.recovering || !armed || o.bow && d>3)) return escape;
        if(o.style==Style.BEAM && d<4 && o.bow) return escape;
        if(o.style==Style.SWARM && o.reachable && hp>6) return STRIKE;
        if(o.style==Style.DIVE && o.reachable && armed) return STRIKE;
        double minimum=switch(o.style) {
            case ARCHER,FIRE,CASTER,BEAM,HEAVY,FLYER,DIVE,BOSS,AMBUSH -> 3.2;
            case SWARM -> nearby>1?5:8;
            case FUSE -> 4.5;
            default -> o.airborne?3.4:5;
        };
        if(!melee && o.bow && d>=minimum && d<=22) return o.clear?AIM:adjust;
        if(o.style==Style.FUSE) {
            if(!o.bow && o.reachable && !o.recovering && armed && !c.primed()) return STRIKE;
            return d<6?escape:WATCH;
        }
        if(o.style==Style.FLYER || o.style==Style.DIVE || o.airborne)
            return o.reachable?STRIKE:move && d<8?SIDESTEP:WATCH;
        if(o.style==Style.ARCHER || o.style==Style.CASTER || o.style==Style.FIRE || o.style==Style.BEAM) {
            if(o.reachable) return STRIKE;
            if(move && armed && !busy && !extended && d<=9) return INTERCEPT;
            return d<10?adjust:WATCH;
        }
        if(o.reachable && armed && hp>6) return STRIKE;
        if(heavy && !armed) return escape;
        if(melee && !o.reachable && d>5) return WATCH;
        return Tactics.decide(c,hp,nearby,false,false,false,move,busy,armed,extended);
    }
}
