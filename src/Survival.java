package companion;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.*;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Survival behaviors for Kai: underground torch lighting (including 2x2 spare torch crafting),
 * weapon selection, neutral/creeper threat assessment, and close-range mob defense.
 */
final class Survival {
    static final int DARK_THRESHOLD = 3;
    static final int MIN_TORCH_SPACING_SQ = 49; // 7 blocks
    private static final int TORCH_COOLDOWN_TICKS = 30;
    private static final int ATTACK_COOLDOWN_TICKS = 20;
    private static final int BOW_COOLDOWN_TICKS = 30;
    private static final int EAT_COOLDOWN_TICKS = 40;
    private static final int SHIELD_COOLDOWN_TICKS = 20;

    private static final Set<Item> UNSAFE_OR_RESERVED_FOOD = Set.of(
        Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.POISONOUS_POTATO, Items.PUFFERFISH,
        Items.CHORUS_FRUIT, Items.SUSPICIOUS_STEW, Items.CHICKEN,
        Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE
    );

    private static final Map<Item, Float> WEAPON_DAMAGE = Map.ofEntries(
        Map.entry(Items.WOODEN_SWORD, 4.0f), Map.entry(Items.GOLDEN_SWORD, 4.0f),
        Map.entry(Items.STONE_SWORD, 5.0f), Map.entry(Items.COPPER_SWORD, 5.0f),
        Map.entry(Items.IRON_SWORD, 6.0f),
        Map.entry(Items.DIAMOND_SWORD, 7.0f), Map.entry(Items.NETHERITE_SWORD, 8.0f),
        Map.entry(Items.WOODEN_AXE, 4.5f), Map.entry(Items.GOLDEN_AXE, 4.5f),
        Map.entry(Items.STONE_AXE, 5.5f), Map.entry(Items.COPPER_AXE, 5.5f),
        Map.entry(Items.IRON_AXE, 6.5f),
        Map.entry(Items.DIAMOND_AXE, 7.5f), Map.entry(Items.NETHERITE_AXE, 8.0f)
    );

    record TorchSpot(BlockPos pos, BlockState state) {}

    interface LightWorld {
        boolean isAir(BlockPos pos);
        boolean isSolidSupport(BlockPos pos);
        boolean isHazardous(BlockPos pos);
    }

    interface CornerWorld extends LightWorld {
        int blockLight(BlockPos pos);
        boolean canSeeSky(BlockPos pos);
        boolean hasNearbyLight(BlockPos pos, int radius);
    }

    static LightWorld serverLightWorld(ServerLevel level) {
        var minerWorld = Miner.serverWorld(level);
        return new LightWorld() {
            @Override
            public boolean isAir(BlockPos pos) {
                return level.hasChunkAt(pos) && level.isEmptyBlock(pos);
            }

            @Override
            public boolean isSolidSupport(BlockPos pos) {
                return level.hasChunkAt(pos) && level.getBlockState(pos).isFaceSturdy(level, pos, Direction.UP);
            }

            @Override
            public boolean isHazardous(BlockPos pos) {
                return !level.hasChunkAt(pos) || Miner.isFluidOrHazard(level.getBlockState(pos))
                    || Miner.hasAdjacentLava(minerWorld, pos);
            }
        };
    }

    static CornerWorld serverCornerWorld(ServerLevel level) {
        var minerWorld = Miner.serverWorld(level);
        return new CornerWorld() {
            @Override public boolean isAir(BlockPos pos) { return level.hasChunkAt(pos) && level.isEmptyBlock(pos); }
            @Override public boolean isSolidSupport(BlockPos pos) {
                return level.hasChunkAt(pos) && level.getBlockState(pos).isFaceSturdy(level, pos, Direction.UP);
            }
            @Override public boolean isHazardous(BlockPos pos) {
                return !level.hasChunkAt(pos) || Miner.isFluidOrHazard(level.getBlockState(pos))
                    || Miner.hasAdjacentLava(minerWorld, pos);
            }
            @Override public int blockLight(BlockPos pos) {
                return level.hasChunkAt(pos) ? level.getBrightness(LightLayer.BLOCK, pos) : 15;
            }
            @Override public boolean canSeeSky(BlockPos pos) {
                return !level.hasChunkAt(pos) || level.canSeeSky(pos);
            }
            @Override public boolean hasNearbyLight(BlockPos pos, int radius) {
                return Survival.hasNearbyLight(level, pos, radius);
            }
        };
    }

    static boolean hasNearbyLight(ServerLevel level, BlockPos center, int radius) {
        for (BlockPos scan : BlockPos.withinManhattan(center, radius, 2, radius)) {
            if (!level.hasChunkAt(scan)) continue;
            if (level.getLightEmission(scan) >= 8) return true;
        }
        return false;
    }

    /**
     * Picks the darkest valid spawnable corner near {@code anchor} needing a torch,
     * covering both indoor/cave dark corners and unlit outdoor base yards at night.
     */
    static TorchSpot chooseDarkCorner(CornerWorld w, BlockPos anchor, BlockPos playerPos,
                                      BlockPos homePos, boolean darkOutside, boolean allowMove,
                                      int availableTorches) {
        if (w == null || anchor == null || availableTorches <= 0) return null;
        int radiusXZ = allowMove ? 5 : 3;
        TorchSpot best = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (BlockPos pos : BlockPos.withinManhattan(anchor, radiusXZ, 2, radiusXZ)) {
            if (!allowMove && pos.distSqr(anchor) > 12) continue;
            boolean sky = w.canSeeSky(pos.above());
            int light = w.blockLight(pos);
            if (!sky) {
                if (light > DARK_THRESHOLD) continue;
                if (w.hasNearbyLight(pos, 5)) continue;
            } else {
                if (!darkOutside || light > 0 || availableTorches < 2) continue;
                boolean nearHome = homePos != null && pos.distSqr(homePos) <= 24 * 24;
                boolean nearPlayer = playerPos != null && pos.distSqr(playerPos) <= 8 * 8;
                if (!nearHome && !nearPlayer) continue;
                if (w.hasNearbyLight(pos, 7)) continue;
            }
            TorchSpot cand = chooseTorchPlacement(w, pos);
            if (cand == null) continue;
            double score = light * 100.0 + pos.distSqr(anchor) + (sky ? 25.0 : 0.0);
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    static int availableSurplus(SimpleContainer bag, Item item, Map<Item, Integer> reserved) {
        int have = bag.countItem(item);
        int res = reserved != null ? reserved.getOrDefault(item, 0) : 0;
        return Math.max(0, have - res);
    }

    /**
     * Converts spare Coal/Charcoal + Stick into 4 torches in Kai's 2x2 inventory without consuming planned items.
     */
    static boolean tryCraftSpareTorches(SimpleContainer bag, Map<Item, Integer> reserved) {
        if (availableSurplus(bag, Items.TORCH, reserved) > 0) return true;
        if (availableSurplus(bag, Items.STICK, reserved) < 1) return false;
        Item fuel = null;
        if (availableSurplus(bag, Items.COAL, reserved) >= 1) fuel = Items.COAL;
        else if (availableSurplus(bag, Items.CHARCOAL, reserved) >= 1) fuel = Items.CHARCOAL;
        if (fuel == null) return false;
        if (!bag.canAddItem(new ItemStack(Items.TORCH, 4))) return false;
        if (!Miner.consumeScaffoldItem(bag, fuel)) return false;
        if (!Miner.consumeScaffoldItem(bag, Items.STICK)) {
            bag.addItem(new ItemStack(fuel, 1));
            return false;
        }
        bag.addItem(new ItemStack(Items.TORCH, 4));
        return true;
    }

    /**
     * Chooses a valid floor torch at {@code feet} or wall torch at {@code feet.above()} away from fluid hazards.
     */
    static TorchSpot chooseTorchPlacement(LightWorld w, BlockPos feet) {
        if (feet == null || !w.isAir(feet) || w.isHazardous(feet)) return null;
        if (w.isSolidSupport(feet.below()) && !w.isHazardous(feet.below())) {
            return new TorchSpot(feet.immutable(), Blocks.TORCH.defaultBlockState());
        }
        BlockPos head = feet.above();
        if (w.isAir(head) && !w.isHazardous(head)) {
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos wall = head.relative(dir);
                if (w.isSolidSupport(wall) && !w.isHazardous(wall)) {
                    BlockState wallTorch = Blocks.WALL_TORCH.defaultBlockState()
                        .setValue(WallTorchBlock.FACING, dir.getOpposite());
                    return new TorchSpot(head.immutable(), wallTorch);
                }
            }
        }
        return null;
    }

    static TorchSpot chooseLiveTorchPlacement(ServerLevel level, BlockPos feet) {
        var minerWorld = Miner.serverWorld(level);
        if (level.hasChunkAt(feet) && level.isEmptyBlock(feet) && !Miner.hasAdjacentLava(minerWorld, feet)
                && !Miner.isFluidOrHazard(level.getBlockState(feet))) {
            var floorState = Blocks.TORCH.defaultBlockState();
            if (floorState.canSurvive(level, feet)) {
                return new TorchSpot(feet.immutable(), floorState);
            }
        }
        BlockPos head = feet.above();
        if (level.hasChunkAt(head) && level.isEmptyBlock(head) && !Miner.hasAdjacentLava(minerWorld, head)
                && !Miner.isFluidOrHazard(level.getBlockState(head))) {
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                var wallTorch = Blocks.WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, dir.getOpposite());
                if (wallTorch.canSurvive(level, head)) {
                    return new TorchSpot(head.immutable(), wallTorch);
                }
            }
        }
        return null;
    }

    static BlockPos tryPlaceUndergroundTorch(ServerPlayer p, Villager v, SimpleContainer bag, int now,
                                             int lastTorchTick, BlockPos lastTorchPos,
                                             Map<Item, Integer> reserved, boolean skipTorchTarget,
                                             Survey survey) {
        if (skipTorchTarget || now - lastTorchTick < TORCH_COOLDOWN_TICKS) return null;
        ServerLevel level = ChunkAnchor.levelOf(v, p);
        BlockPos feet = v.blockPosition();
        if (!level.hasChunkAt(feet) || level.canSeeSky(feet.above())) return null;
        if (level.getBrightness(LightLayer.BLOCK, feet) > DARK_THRESHOLD) return null;
        if (lastTorchPos != null && feet.distSqr(lastTorchPos) < MIN_TORCH_SPACING_SQ) return null;

        if (availableSurplus(bag, Items.TORCH, reserved) <= 0 && !tryCraftSpareTorches(bag, reserved)) {
            return null;
        }
        if (availableSurplus(bag, Items.TORCH, reserved) <= 0) return null;

        TorchSpot spot = chooseLiveTorchPlacement(level, feet);
        if (spot == null || !Wood.permitted(p, level, spot.pos())) return null;
        if (!Miner.consumeScaffoldItem(bag, Items.TORCH)) return null;

        level.setBlockAndUpdate(spot.pos(), spot.state());
        v.swing(InteractionHand.MAIN_HAND);
        if (survey != null) survey.invalidate(spot.pos());
        return spot.pos();
    }

    static final class TorchState {
        private int lastTick = -100;
        private BlockPos lastPos;
        private TorchSpot pendingCorner;
        private int pendingDeadline;

        boolean tick(ServerPlayer p, Villager v, SimpleContainer bag, int now, Map<Item, Integer> reserved,
                     boolean skipTorchTarget, Survey survey) {
            BlockPos placed = tryPlaceUndergroundTorch(p, v, bag, now, lastTick, lastPos, reserved, skipTorchTarget, survey);
            if (placed == null) return false;
            lastTick = now;
            lastPos = placed;
            return true;
        }

        boolean tickProactive(ServerPlayer p, Villager v, SimpleContainer bag, Doors.PassageController doors,
                              BlockPos homePos, int now, Map<Item, Integer> reserved, Survey survey, boolean allowMove) {
            if (p == null || v == null || !v.isAlive() || bag == null) return false;
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            boolean sameDim = p.level() == level;

            // Complete walking to a pending dark corner first if already chosen.
            if (pendingCorner != null) {
                BlockPos targetPos = pendingCorner.pos();
                if (now > pendingDeadline || !level.hasChunkAt(targetPos)
                        || (sameDim && targetPos.distSqr(p.blockPosition()) > 14 * 14)
                        || !level.isEmptyBlock(targetPos)
                        || level.getBrightness(LightLayer.BLOCK, targetPos) > DARK_THRESHOLD) {
                    pendingCorner = null;
                } else if (v.getEyePosition().distanceTo(Vec3.atCenterOf(targetPos)) <= 3.8) {
                    boolean placed = placeChosenTorch(p, v, bag, pendingCorner, now, reserved, survey);
                    pendingCorner = null;
                    return placed;
                } else if (allowMove) {
                    if (doors != null) doors.preparePath(p, v, targetPos, now);
                    v.getNavigation().moveTo(targetPos.getX() + 0.5, targetPos.getY(), targetPos.getZ() + 0.5, 0.68);
                    return true;
                } else {
                    pendingCorner = null;
                }
            }

            if (now - lastTick < TORCH_COOLDOWN_TICKS * 2) return false;

            // Ensure Kai actually has a torch or can craft 4 from spare Coal/Charcoal + Stick before scanning.
            int surplus = availableSurplus(bag, Items.TORCH, reserved);
            if (surplus <= 0 && !tryCraftSpareTorches(bag, reserved)) return false;
            surplus = availableSurplus(bag, Items.TORCH, reserved);
            if (surplus <= 0) return false;

            // First keep immediate underground/roofed feet lit.
            BlockPos immediate = tryPlaceUndergroundTorch(p, v, bag, now, lastTick, lastPos, reserved, false, survey);
            if (immediate != null) {
                lastTick = now;
                lastPos = immediate;
                return false;
            }

            CornerWorld cw = serverCornerWorld(level);
            boolean darkOut = level.isDarkOutside();
            BlockPos playerPos = sameDim ? p.blockPosition() : null;
            TorchSpot spot = chooseDarkCorner(cw, v.blockPosition(), playerPos, homePos, darkOut, allowMove, surplus);
            if (spot == null && allowMove && sameDim && v.distanceTo(p) <= 9.0) {
                spot = chooseDarkCorner(cw, p.blockPosition(), playerPos, homePos, darkOut, true, surplus);
            }
            if (spot == null || !Wood.permitted(p, level, spot.pos())) return false;
            if (lastPos != null && spot.pos().distSqr(lastPos) < 25) return false;

            if (v.getEyePosition().distanceTo(Vec3.atCenterOf(spot.pos())) <= 3.8) {
                placeChosenTorch(p, v, bag, spot, now, reserved, survey);
                return false;
            }
            if (!allowMove || (sameDim && spot.pos().distSqr(p.blockPosition()) > 12 * 12)) return false;
            pendingCorner = spot;
            pendingDeadline = now + 70;
            if (doors != null) doors.preparePath(p, v, spot.pos(), now);
            v.getNavigation().moveTo(spot.pos().getX() + 0.5, spot.pos().getY(), spot.pos().getZ() + 0.5, 0.68);
            return true;
        }

        private boolean placeChosenTorch(ServerPlayer p, Villager v, SimpleContainer bag, TorchSpot spot,
                                         int now, Map<Item, Integer> reserved, Survey survey) {
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            if (!Wood.permitted(p, level, spot.pos()) || !level.hasChunkAt(spot.pos()) || !level.isEmptyBlock(spot.pos())) {
                return false;
            }
            if (!spot.state().canSurvive(level, spot.pos())) return false;
            if (availableSurplus(bag, Items.TORCH, reserved) <= 0 && !tryCraftSpareTorches(bag, reserved)) return false;
            if (availableSurplus(bag, Items.TORCH, reserved) <= 0 || !Miner.consumeScaffoldItem(bag, Items.TORCH)) {
                return false;
            }
            level.setBlockAndUpdate(spot.pos(), spot.state());
            level.playSound(null, spot.pos().getX() + 0.5, spot.pos().getY() + 0.5, spot.pos().getZ() + 0.5,
                spot.state().getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.7f, 1.0f);
            v.swing(InteractionHand.MAIN_HAND);
            v.getLookControl().setLookAt(spot.pos().getX() + 0.5, spot.pos().getY() + 0.5, spot.pos().getZ() + 0.5);
            if (survey != null) survey.invalidate(spot.pos());
            lastTick = now;
            lastPos = spot.pos();
            return true;
        }
    }

    static float weaponDamage(Item item) {
        Float base = WEAPON_DAMAGE.get(item);
        if (base != null) return base;
        int toolTier = Tooling.pickaxeTier(item);
        if (toolTier > 0) return 2.5f + toolTier * 0.5f;
        return 2.0f;
    }

    static int bestWeaponSlot(SimpleContainer bag) {
        int bestSlot = -1;
        float bestScore = 2.0f;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty()) continue;
            Item item = s.getItem();
            float dmg = weaponDamage(item);
            // Slightly prefer dedicated Swords over equally damaging Axes to preserve felling durability.
            float score = dmg + (isSword(item) ? 0.6f : 0f);
            if (dmg > 2.0f && score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    static float effectiveDamage(ServerLevel level,Villager v,Mob target,ItemStack weapon) {
        float base=weaponDamage(weapon.getItem());
        if(weapon.isEmpty() || weapon.getEnchantments().isEmpty()) return base;
        return net.minecraft.world.item.enchantment.EnchantmentHelper.modifyDamage(
            level,weapon,target,level.damageSources().mobAttack(v),base);
    }

    private static int counterWeapon(ServerLevel level,Villager v,Mob target,SimpleContainer bag) {
        int best=bestWeaponSlot(bag);
        float score=best<0?2:effectiveDamage(level,v,target,bag.getItem(best));
        for(int i=0;i<bag.getContainerSize();i++) {
            var candidate=bag.getItem(i);
            if(candidate.isEmpty() || candidate.getEnchantments().isEmpty() || weaponDamage(candidate.getItem())<=2) continue;
            float damage=effectiveDamage(level,v,target,candidate);
            if(damage>score) {score=damage;best=i;}
        }
        return best;
    }

    private static boolean isSword(Item item) {
        return item == Items.WOODEN_SWORD || item == Items.GOLDEN_SWORD || item == Items.STONE_SWORD
            || item == Items.COPPER_SWORD || item == Items.IRON_SWORD
            || item == Items.DIAMOND_SWORD || item == Items.NETHERITE_SWORD;
    }

    static boolean isArrowItem(Item item) {
        return item instanceof ArrowItem;
    }

    static int bestBowSlot(SimpleContainer bag) {
        if (bag == null) return -1;
        int bestSlot = -1;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || !(s.getItem() instanceof BowItem)) continue;
            int enchBonus = s.getEnchantments().entrySet().size() * 25;
            int rem = s.isDamageableItem() ? (s.getMaxDamage() - s.getDamageValue()) : 100;
            int score = 100 + enchBonus + Math.min(20, rem / 20);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    static int bestArrowSlot(SimpleContainer bag) {
        if (bag == null) return -1;
        int bestSlot = -1;
        int bestPriority = -1;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || !isArrowItem(s.getItem())) continue;
            int priority = s.getItem() == Items.ARROW ? 3 : (s.getItem() == Items.SPECTRAL_ARROW ? 2 : 1);
            if (priority > bestPriority) {
                bestPriority = priority;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    static int countArrows(SimpleContainer bag) {
        if (bag == null) return 0;
        int total = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && isArrowItem(s.getItem())) total += s.getCount();
        }
        return total;
    }

    static boolean hasInfinity(ItemStack bow) {
        return bow != null && !bow.isEmpty()
            && bow.getEnchantments().entrySet().stream().anyMatch(e -> e.getKey().is(Enchantments.INFINITY) && e.getIntValue() > 0);
    }

    static boolean isRangedOrAerialMob(Mob mob) {
        return mob instanceof RangedAttackMob || mob instanceof Phantom || mob instanceof Ghast
            || mob instanceof Blaze || mob instanceof Breeze || mob instanceof Guardian;
    }

    static boolean isSegmentNearPoint(Vec3 a, Vec3 b, Vec3 pt, double clearance) {
        Vec3 ab = b.subtract(a);
        double abLenSq = ab.lengthSqr();
        if (abLenSq < 1.0e-6) return false;
        double t = pt.subtract(a).dot(ab) / abLenSq;
        if (t <= 0.05 || t >= 0.92) return false;
        Vec3 proj = a.add(ab.scale(t));
        return proj.distanceToSqr(pt) <= clearance * clearance;
    }

    // Predict target motion and vertical drop with the two projectile tick orders.
    static Vec3 aimPoint(Vec3 start,Vec3 center,Vec3 velocity,boolean snow) {
        double speed=snow?1.5:2.2;
        double ticks=start.distanceTo(center)/speed;
        Vec3 point=center;
        for(int i=0;i<3;i++) {
            double lead=Math.min(ticks,10);
            double drop=(snow?.03:.05)*ticks*Math.max(0,ticks+(snow?1:-1))*.5;
            point=center.add(velocity.x*lead,drop+Math.clamp(velocity.y*lead,-1,1),velocity.z*lead);
            ticks=Math.min(16,start.distanceTo(point)/speed*(1+.005*ticks));
        }
        return point;
    }

    static boolean isLineOfFireClear(ServerLevel level,Villager v,Mob target,Vec3 end) {
        Vec3 start=v.getEyePosition();
        var box=new net.minecraft.world.phys.AABB(start,end).inflate(2);
        for(var other:level.getEntitiesOfClass(LivingEntity.class,box,e->e!=v && e!=target && e.isAlive() && !e.isSpectator())) {
            // Include bystanders, animals and targets that are almost touching the intended victim.
            var lane=other.getBoundingBox().expandTowards(other.getDeltaMovement().scale(3)).inflate(.5);
            if(lane.contains(start) || lane.contains(end) || lane.clip(start,end).isPresent()
                    || isSegmentNearPoint(start,end,other.getBoundingBox().getCenter(),1.15)) return false;
        }
        return true;
    }

    private static boolean recentlyHit(LivingEntity victim,Mob mob) {
        return victim.getLastHurtByMob()==mob && Tactics.recent(victim.tickCount,victim.getLastHurtByMobTimestamp());
    }

    private static Tactics.Contact contact(Mob m,ServerPlayer p,Villager v) {
        boolean team=p!=null && p.isAlive() && !p.isSpectator() && p.level()==v.level() && v.distanceTo(p)<=20;
        boolean lit=m instanceof Creeper c && (c.isIgnited() || c.getSwellDir()>0 || c.getSwelling(0f)>.25f);
        return new Tactics.Contact(m.distanceTo(v),team?m.distanceTo(p):Double.POSITIVE_INFINITY,
            m.getTarget()==v,team && m.getTarget()==p,recentlyHit(v,m),team && recentlyHit(p,m),
            team && p.getLastHurtMob()==m && Tactics.recent(p.tickCount,p.getLastHurtMobTimestamp()),
            lit && (m.distanceTo(v)<=8 || team && m.distanceTo(p)<=7),(m.isUsingItem() && isRangedOrAerialMob(m))
                || m instanceof Blaze blaze && blaze.isOnFire()
                || m instanceof Guardian guardian && guardian.hasActiveAttackTarget()
                || m instanceof Ghast ghast && ghast.isCharging()
                || m instanceof IronGolem && m.distanceTo(v)<=8);
    }

    static boolean isHostileThreat(Mob mob,ServerPlayer p,Villager v) {
        if(!(mob instanceof Enemy || mob instanceof IronGolem) || !mob.isAlive() || mob.level()!=v.level()
            || mob.isAlliedTo(v) || p!=null && mob.isAlliedTo(p)
            || mob.getType()==net.minecraft.world.entity.EntityType.SLIME && ((Slime)mob).isTiny()) return false;
        var c=contact(mob,p,v);
        if(mob instanceof IronGolem && !MobTactics.canTargetGolem(c.targetsKai() || c.targetsPlayer(),
                c.hitKai() || c.hitPlayer(),c.assisting())) return false;
        return c.active() && v.hasLineOfSight(mob);
    }

    private record Scan(Mob target,int nearby) {}
    private static Scan scan(ServerLevel level,ServerPlayer p,Villager v,double range,Mob previous) {
        Mob best=null;
        double highest=Double.NEGATIVE_INFINITY;
        int close=0;
        for(var mob:level.getEntitiesOfClass(Mob.class,v.getBoundingBox().inflate(range),
                m->m.distanceTo(v)<=range && isHostileThreat(m,p,v))) {
            var c=contact(mob,p,v);
            if(c.distance()<=6) close++;
            double score=c.priority(p.getHealth())+MobTactics.urgency(MobTactics.current(mob))+(mob==previous?3:0);
            if(score>highest) { highest=score; best=mob; }
        }
        return new Scan(best,close);
    }

    static boolean shouldMobPreferKai(double mobToKaiDistSq, double mobToCurrentPlayerDistSq) {
        if (mobToKaiDistSq < 0) return false;
        if (mobToCurrentPlayerDistSq < 0) return true;
        return Math.sqrt(mobToKaiDistSq) + 1.5 < Math.sqrt(mobToCurrentPlayerDistSq);
    }

    static Villager findTargetableKai(ServerLevel level, Mob mob, double maxRange, boolean requireLineOfSight) {
        if (level == null || mob == null || !mob.isAlive() || !(mob instanceof Enemy)
                || level.getDifficulty() == Difficulty.PEACEFUL || maxRange <= 0) {
            return null;
        }
        if (mob instanceof NeutralMob neutral && !neutral.isAngry() && mob.getLastHurtByMob() == null) {
            return null;
        }
        if (mob instanceof Spider && mob.getLightLevelDependentMagicValue() >= 0.5f
                && mob.getTarget() == null && mob.getLastHurtByMob() == null) {
            return null;
        }
        double scanRange = Math.min(64.0, maxRange);
        double scanRangeSq = scanRange * scanRange;
        var box = mob.getBoundingBox().inflate(scanRange, Math.min(12.0, scanRange), scanRange);
        Villager best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (Villager kv : level.getEntitiesOfClass(Villager.class, box,
                v -> isTargetableKaiEntity(mob, v, scanRangeSq, requireLineOfSight))) {
            double dSq = mob.distanceToSqr(kv);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = kv;
            }
        }
        return best;
    }

    private static boolean isTargetableKaiEntity(Mob mob, Villager v, double maxRangeSq, boolean requireLineOfSight) {
        if (v == null || !v.isAlive() || v.isRemoved() || v.isInvisible()
                || !v.entityTags().contains(Kai.TAG) || !mob.canAttack(v)) {
            return false;
        }
        if (mob instanceof Drowned drowned && !drowned.okTarget(v)) return false;
        double dSq = mob.distanceToSqr(v);
        if (dSq > maxRangeSq) return false;
        if (requireLineOfSight && dSq > 16.0 && !mob.getSensing().hasLineOfSight(v) && mob.getLastHurtByMob() != v) {
            return false;
        }
        return true;
    }

    static final class CombatState {
        private final CombatPillar pillar=new CombatPillar();
        private int nextThrowTick,nextTacticNotice,nextShelter;
        private BlockPos shelter;

        private boolean takeShelter(ServerLevel level,Villager v,int now) {
            var world=Miner.serverWorld(level);
            var feet=v.blockPosition();
            if(MobTactics.sheltered(world,feet)) {
                v.getNavigation().stop();
                moving=false;
                return true;
            }
            if(now<nextShelter) return shelter!=null && !v.getNavigation().isDone();
            nextShelter=now+20;
            shelter=null;
            int paths=0;
            for(var candidate:BlockPos.withinManhattan(feet,4,1,4)) {
                if(!MobTactics.sheltered(world,candidate)) continue;
                var path=v.getNavigation().createPath(candidate.immutable(),0);
                if(path!=null && path.canReach() && v.getNavigation().moveTo(path,1.0)) {
                    shelter=candidate.immutable();
                    moving=true;
                    return true;
                }
                if(++paths>=3) break;
            }
            return false;
        }
        private int nextAttackTick;
        private int nextBowTick;
        private boolean armed;
        private int nextSense,nearby,nextMove,aimSince;
        private int aimingId=-1;
        private boolean moving;
        private Tactics.Move lastMove=Tactics.Move.WATCH;

        private void release(Villager v) {
            pillar.reset();
            if(moving) v.getNavigation().stop();
            moving=false;
            aimingId=-1;
            disarm(v);
        }

        private void reposition(Villager v,Mob mob,ServerLevel level,int now,boolean sideways) {
            if(now<nextMove && moving) return;
            nextMove=now+8;
            var world=Miner.serverWorld(level);
            Vec3 diff=v.position().subtract(mob.position());
            Vec3 away=new Vec3(diff.x,0,diff.z).normalize();
            if(away.lengthSqr()<.1) away=new Vec3(1,0,0);
            for(double angle:sideways?new double[]{1.57,-1.57,1,-1}:new double[]{0,.65,-.65,1.1,-1.1}) {
                var dir=away.yRot((float)angle);
                for(int distance:sideways?new int[]{3,2}:new int[]{6,4,2}) {
                    var dest=BlockPos.containing(v.position().add(dir.scale(distance)));
                    if(!Tactics.safeFooting(world,dest)) continue;
                    var path=v.getNavigation().createPath(dest,0);
                    if(path==null || !path.canReach()) continue;
                    if(v.getNavigation().moveTo(path,1.02)) {moving=true;return;}
                }
            }
            v.getNavigation().stop();
            moving=true;
        }
        private java.lang.ref.WeakReference<Mob> seen=new java.lang.ref.WeakReference<>(null);

        boolean tickDefense(MinecraftServer server, ServerPlayer p, Villager v, SimpleContainer bag, boolean busyOnExpedition) {
            return tickDefense(server, p, v, bag, busyOnExpedition, null, true);
        }

        boolean tickDefense(MinecraftServer server, ServerPlayer p, Villager v, SimpleContainer bag,
                            boolean busyOnExpedition, Doors.PassageController doors, boolean allowMove) {
            return tickDefense(server,p,v,bag,busyOnExpedition,doors,allowMove,Map.of());
        }

        boolean tickDefense(MinecraftServer server,ServerPlayer p,Villager v,SimpleContainer bag,
                            boolean busyOnExpedition,Doors.PassageController doors,boolean allowMove,
                            Map<Item,Integer> reserved) {
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            int bowSlot = bestBowSlot(bag);
            int arrowSlot = bestArrowSlot(bag);
            boolean hasBowAndArrows = bowSlot >= 0 && arrowSlot >= 0;

            boolean snow=bag.countItem(Items.SNOWBALL)>reserved.getOrDefault(Items.SNOWBALL,0);
            double range=busyOnExpedition?8:hasBowAndArrows?18:snow?14:10;
            int now=server.getTickCount();
            Mob threat=seen.get();
            if(now>=nextSense) {
                var scan=scan(level,p,v,range,threat);
                threat=scan.target();
                nearby=scan.nearby();
                seen=new java.lang.ref.WeakReference<>(threat);
                nextSense=now+5;
            } else if(threat!=null && (threat.distanceTo(v)>range || !isHostileThreat(threat,p,v))) {
                seen.clear();
                threat=null;
            }
            if(threat==null) {lastMove=Tactics.Move.WATCH;release(v);return false;}

            var c=contact(threat,p,v);
            double dist=c.distance();
            var style=MobTactics.current(threat);
            int weaponSlot=counterWeapon(level,v,threat,bag);
            boolean extended=!busyOnExpedition && p.level()==level && v.distanceTo(p)>10
                && threat.distanceTo(p)>v.distanceTo(p);
            boolean golem=style==MobTactics.Style.GOLEM;
            boolean elevated=golem && !pillar.building() && v.getY()-threat.getY()>=2.9;
            boolean tower=golem && !elevated && allowMove && pillar.available(level,p,v,threat,bag,reserved,now);
            boolean reachable=threat.getBoundingBox().distanceToSqr(v.getEyePosition())<=9;
            boolean throwing=MobTactics.preferSnow(style,dist,snow,hasBowAndArrows);
            boolean projectile=hasBowAndArrows || throwing;
            Vec3 point=projectile?aimPoint(v.getEyePosition().add(0,-.1,0),threat.getBoundingBox().getCenter(),
                threat.getDeltaMovement(),throwing):Vec3.ZERO;
            var options=new MobTactics.Options(style,hasBowAndArrows,snow,projectile && isLineOfFireClear(level,v,threat,point),
                tower,elevated,reachable,now<nextAttackTick,threat.getY()-v.getY()>2.5);
            var move=MobTactics.choose(c,v.getHealth(),nearby,allowMove,busyOnExpedition,weaponSlot>=0,extended,options);
            if(threat instanceof EnderMan && allowMove && !reachable && move!=Tactics.Move.RETREAT
                    && takeShelter(level,v,now)) {
                disarm(v);
                return true;
            }
            if(move==Tactics.Move.STRIKE && !reachable) move=Tactics.Move.WATCH;
            if(move!=Tactics.Move.PILLAR) pillar.reset();
            if(now>=nextTacticNotice && p.level()==level && p.distanceTo(v)<24) {
                String note=switch(move) {
                    case PILLAR -> pillar.building()?null:"Building up three blocks to fight the iron golem.";
                    case THROW -> "Using snowballs on the Blaze.";
                    case RETREAT -> style==MobTactics.Style.EVADE?"Backing away from the "+threat.getName().getString()+".":null;
                    default -> null;
                };
                if(note!=null) {Kai.say(p,note);nextTacticNotice=now+200;}
            }
            if(move!=lastMove) {
                nextMove=now;
                lastMove=move;
            }
            if(move==Tactics.Move.WATCH) {release(v);return false;}
            v.getLookControl().setLookAt(threat,30,30);
            if(move!=Tactics.Move.AIM) aimingId=-1;
            if(move==Tactics.Move.PILLAR) {
                disarm(v);
                moving=false;
                pillar.tick(level,p,v,threat,bag,reserved,now);
                return true;
            }
            if(move==Tactics.Move.GUARD) {
                disarm(v);
                moving=false;
                v.getNavigation().stop();
                return true;
            }
            if(move==Tactics.Move.THROW) {
                moving=false;
                v.getNavigation().stop();
                var ball=new ItemStack(Items.SNOWBALL);
                v.setItemSlot(EquipmentSlot.MAINHAND,ball.copy());
                armed=true;
                if(now>=nextThrowTick && Miner.consumeScaffoldItem(bag,Items.SNOWBALL)) {
                    double dx=point.x-v.getX(),dz=point.z-v.getZ();
                    double dy=point.y-v.getEyeY()+.1;
                    var projectileBall=new net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball(level,v,ball);
                    Projectile.spawnProjectileUsingShoot(projectileBall,level,ball,dx,dy,dz,1.5f,.8f);
                    level.playSound(null,v.getX(),v.getY(),v.getZ(),SoundEvents.SNOWBALL_THROW,SoundSource.NEUTRAL,.55f,1f);
                    v.swing(InteractionHand.MAIN_HAND);
                    nextThrowTick=now+11;
                }
                return true;
            }
            if(move==Tactics.Move.RETREAT || move==Tactics.Move.SIDESTEP) {
                disarm(v);
                reposition(v,threat,level,now,move==Tactics.Move.SIDESTEP);
                return true;
            }
            if(move==Tactics.Move.AIM) {
                if(aimingId!=threat.getId()) {aimingId=threat.getId();aimSince=now;}
                ItemStack bow = bag.getItem(bowSlot);
                ItemStack arrowStack = bag.getItem(arrowSlot);
                v.setItemSlot(EquipmentSlot.MAINHAND, bow.copy());
                armed = true;
                v.getLookControl().setLookAt(threat, 30, 30);

                v.getNavigation().stop();
                moving=false;
                if (now>=nextBowTick && now-aimSince>=10) {
                    aimSince=now;
                    nextBowTick = now + BOW_COOLDOWN_TICKS;
                    boolean infinity = hasInfinity(bow);
                    AbstractArrow proj = ProjectileUtil.getMobArrow(v, arrowStack.copyWithCount(1), 1.0f, bow);
                    proj.pickup = infinity ? AbstractArrow.Pickup.CREATIVE_ONLY : AbstractArrow.Pickup.ALLOWED;

                    double dx=point.x-v.getX(),dz=point.z-v.getZ();
                    double dy=point.y-v.getEyeY()+.1;

                    Projectile.spawnProjectileUsingShoot(proj, level, bow, dx, dy, dz, 2.2f, 1.8f);
                    level.playSound(null, v.getX(), v.getY(), v.getZ(),
                        SoundEvents.ARROW_SHOOT, SoundSource.NEUTRAL, 0.9f, 1.0f);
                    v.swing(InteractionHand.MAIN_HAND);
                    if (!infinity) bag.removeItem(arrowSlot, 1);
                    Wood.damageTool(bag, bowSlot);
                }
                return true;
            }

            ItemStack weapon = weaponSlot >= 0 ? bag.getItem(weaponSlot) : ItemStack.EMPTY;
            v.setItemSlot(EquipmentSlot.MAINHAND, weapon.isEmpty() ? ItemStack.EMPTY : weapon.copy());
            armed = !weapon.isEmpty();
            v.getLookControl().setLookAt(threat, 30, 30);

            if (move==Tactics.Move.STRIKE) {
                moving=false;
                v.getNavigation().stop();
                if (now >= nextAttackTick) {
                    nextAttackTick = now + ATTACK_COOLDOWN_TICKS;
                    v.swing(InteractionHand.MAIN_HAND);
                    float damage = effectiveDamage(level,v,threat,weapon);
                    if (threat.hurtServer(level, level.damageSources().mobAttack(v), damage)) {
                        Wood.damageTool(bag, weaponSlot);
                    }
                }
                return true;
            }

            if(style==MobTactics.Style.ARCHER && Backpack.isShield(v.getOffhandItem()))
                HandVisual.block(v);
            if(moving && now<nextMove) return true;
            nextMove=now+6;
            moving=true;
            if (doors != null) doors.preparePath(p, v, threat.blockPosition(), now);
            v.getNavigation().moveTo(threat, 0.90);
            return true;
        }

        void disarm(Villager v) {
            aimingId=-1;
            if (armed && v != null) {
                v.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                armed = false;
            }
        }
    }

    static boolean isSafeFood(ItemStack stack) {
        if (stack.isEmpty() || UNSAFE_OR_RESERVED_FOOD.contains(stack.getItem())) return false;
        FoodProperties food = stack.get(DataComponents.FOOD);
        return food != null && food.nutrition() > 0;
    }

    static float foodHealAmount(FoodProperties food) {
        if (food == null || food.nutrition() <= 0) return 0f;
        return Math.max(2.0f, food.nutrition() * 0.5f + Math.min(4.0f, food.saturation() * 0.25f));
    }

    static int bestFoodSlot(SimpleContainer bag, float missingHp, Map<Item, Integer> reserved) {
        int bestSlot = -1;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!isSafeFood(s)) continue;
            if (availableSurplus(bag, s.getItem(), reserved) <= 0) continue;
            FoodProperties fp = s.get(DataComponents.FOOD);
            float heal = foodHealAmount(fp);
            // Minimize waste on minor scratches while still picking nutritious foods when badly hurt.
            double waste = Math.max(0, heal - missingHp) * 1.6;
            double deficit = Math.max(0, missingHp - heal);
            double score = deficit + waste;
            if (score < bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    static final class HealState {
        static final int BITE_TICKS=32;
        private int nextEatTick,started,slot;
        private UUID eater;
        private ItemStack bite=ItemStack.EMPTY;

        boolean eating() { return !bite.isEmpty(); }
        void cancel(Villager v) {
            if (eating() && v.getUUID().equals(eater)
                    && ItemStack.isSameItemSameComponents(v.getMainHandItem(),bite))
                v.setItemSlot(EquipmentSlot.MAINHAND,ItemStack.EMPTY);
            bite=ItemStack.EMPTY;
            eater=null;
        }

        static boolean available(SimpleContainer bag,int slot,ItemStack bite,Map<Item,Integer> reserved) {
            return !bite.isEmpty() && ItemStack.isSameItemSameComponents(bag.getItem(slot),bite)
                && availableSurplus(bag,bite.getItem(),reserved)>0;
        }

        boolean tickHeal(Villager v, SimpleContainer bag, int now, Map<Item, Integer> reserved) {
            if (v==null || !v.isAlive() || now<nextEatTick) return false;
            float missing=v.getMaxHealth()-v.getHealth();
            if (!eating()) {
                if (missing<3 || now%Body.INTERVAL!=0) return false;
                slot=bestFoodSlot(bag,missing,reserved);
                if (slot<0) return false;
                bite=bag.getItem(slot).copyWithCount(1);
                eater=v.getUUID();
                started=now;
                v.getNavigation().stop();
                v.setItemSlot(EquipmentSlot.MAINHAND,bite.copy());
            }
            var food=bite.get(DataComponents.FOOD);
            if (!v.getUUID().equals(eater) || missing<=0 || food==null || now-started>BITE_TICKS+1
                || !available(bag,slot,bite,reserved) || !ItemStack.isSameItemSameComponents(v.getMainHandItem(),bite)) {
                cancel(v);
                return false;
            }
            if (now-started<BITE_TICKS) {
                if ((now-started)%5==0 && v.level() instanceof ServerLevel level) {
                    var mouth=v.getEyePosition().add(v.getLookAngle().scale(.32)).add(0,-.22,0);
                    level.sendParticles(new net.minecraft.core.particles.ItemParticleOption(
                        net.minecraft.core.particles.ParticleTypes.ITEM,bite.getItem()),
                        mouth.x,mouth.y,mouth.z,4,.06,.04,.06,.025);
                    level.playSound(null,v.getX(),v.getY(),v.getZ(),SoundEvents.GENERIC_EAT,SoundSource.NEUTRAL,.6f,1f);
                    v.swing(InteractionHand.MAIN_HAND);
                }
                return true;
            }
            bag.removeItem(slot,1);
            cancel(v);
            nextEatTick=now+EAT_COOLDOWN_TICKS;
            v.heal(foodHealAmount(food));
            v.level().playSound(null,v.getX(),v.getY(),v.getZ(),SoundEvents.PLAYER_BURP,SoundSource.NEUTRAL,.5f,1f);
            return true;
        }
    }

    static final class ShieldState {
        private int nextBlockTick;

        boolean tryBlock(Backpack backpack, Villager v, ServerLevel level, DamageSource source, float amount) {
            if (v == null || !v.isAlive() || amount <= 0) return false;
            int now = level.getServer().getTickCount();
            if (now < nextBlockTick) return false;
            if (source.is(DamageTypeTags.BYPASSES_SHIELD) || source.is(DamageTypeTags.BYPASSES_ARMOR) || source.getEntity() == null) {
                return false;
            }
            ItemStack offhand = backpack != null ? backpack.gear().getItem(4) : v.getItemBySlot(EquipmentSlot.OFFHAND);
            if (!Backpack.isShield(offhand)) return false;

            HandVisual.block(v);
            nextBlockTick = now + SHIELD_COOLDOWN_TICKS;
            level.playSound(null, v.getX(), v.getY(), v.getZ(),
                SoundEvents.SHIELD_BLOCK, SoundSource.NEUTRAL, 0.9f, 0.95f);

            if (offhand.isDamageableItem()) {
                ItemStack damaged = offhand.copy();
                int next = damaged.getDamageValue() + Math.max(1, Math.round(amount / 2.0f));
                if (next >= damaged.getMaxDamage()) damaged = ItemStack.EMPTY;
                else damaged.setDamageValue(next);
                if (backpack != null) {
                    backpack.updateOffhandStack(damaged);
                    backpack.syncToEntity(v);
                } else {
                    v.setItemSlot(EquipmentSlot.OFFHAND, damaged);
                }
            }
            return true;
        }
    }
}
