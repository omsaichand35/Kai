package companion;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Finds chests/barrels near Kai's Atlas home landmark and deposits surplus loot
 * while keeping Kai's best tools, weapon, torches, scaffold blocks, and healing food.
 */
final class HomeChest {
    private static final int KEEP_TORCHES = 16;
    private static final int KEEP_SCAFFOLD = 16;
    private static final int KEEP_FOOD = 8;
    private static final int KEEP_SAPLINGS = 8;
    private static final int KEEP_ARROWS = 32;

    record DepositResult(int movedItems, String summary) {}

    /**
     * Computes exact per-slot quantities in {@code bag} that are surplus and safe to deposit.
     */
    static Map<Integer, Integer> collectSurplusCounts(SimpleContainer bag, Set<Item> keepItems) {
        Set<Integer> protectedToolSlots = new HashSet<>();

        // Keep best tool for each ToolKind so Kai always stays ready to mine/chop/dig,
        // plus at most 1 spare backup pickaxe of the same best tier.
        int bestPickSlot = -1;
        int bestPickTier = 0;
        for (Tooling.ToolKind kind : Tooling.ToolKind.values()) {
            if (kind == Tooling.ToolKind.HAND) continue;
            int bestSlot = -1;
            int bestTier = 0;
            for (int i = 0; i < bag.getContainerSize(); i++) {
                ItemStack s = bag.getItem(i);
                if (s.isEmpty() || Tooling.toolKind(s.getItem()) != kind) continue;
                int tier = Tooling.toolTier(s.getItem());
                if (bestSlot < 0 || tier > bestTier) {
                    bestTier = tier;
                    bestSlot = i;
                }
            }
            if (bestSlot >= 0) {
                protectedToolSlots.add(bestSlot);
                if (kind == Tooling.ToolKind.PICKAXE) {
                    bestPickSlot = bestSlot;
                    bestPickTier = bestTier;
                }
            }
        }
        if (bestPickSlot >= 0) {
            for (int i = 0; i < bag.getContainerSize(); i++) {
                if (i == bestPickSlot) continue;
                ItemStack s = bag.getItem(i);
                if (!s.isEmpty() && Tooling.toolKind(s.getItem()) == Tooling.ToolKind.PICKAXE
                        && Tooling.toolTier(s.getItem()) >= bestPickTier) {
                    protectedToolSlots.add(i);
                    break;
                }
            }
        }

        int bestWeapon = Survival.bestWeaponSlot(bag);
        if (bestWeapon >= 0) protectedToolSlots.add(bestWeapon);
        int bestBow = Survival.bestBowSlot(bag);
        if (bestBow >= 0) protectedToolSlots.add(bestBow);

        int torchesLeft = KEEP_TORCHES;
        int scaffoldLeft = KEEP_SCAFFOLD;
        int foodLeft = KEEP_FOOD;
        int saplingsLeft = KEEP_SAPLINGS;
        int arrowsLeft = KEEP_ARROWS;
        boolean keptTable = false;
        boolean keptFurnace = false;
        boolean keptBed = false;
        boolean keptWaterBucket = bag.countItem(Items.WATER_BUCKET) > 0;
        boolean keptBucket = false;

        var surplus = new LinkedHashMap<Integer, Integer>();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty()) continue;
            if (protectedToolSlots.contains(i)) continue;
            Item item = s.getItem();
            if (keepItems != null && keepItems.contains(item)) continue;

            int keepCount = 0;
            if (item == Items.CRAFTING_TABLE && !keptTable) {
                keptTable = true;
                keepCount = 1;
            } else if (item == Items.FURNACE && !keptFurnace) {
                keptFurnace = true;
                keepCount = 1;
            } else if (Wingman.isBedItem(item) && !keptBed) {
                keptBed = true;
                keepCount = 1;
            } else if (item == Items.WATER_BUCKET && !keptBucket) {
                keptBucket = true;
                keepCount = 1;
            } else if (item == Items.BUCKET && !keptWaterBucket && !keptBucket) {
                keptBucket = true;
                keepCount = 1;
            } else if (item == Items.TORCH && torchesLeft > 0) {
                keepCount = Math.min(s.getCount(), torchesLeft);
                torchesLeft -= keepCount;
            } else if (Survival.isSafeFood(s) && foodLeft > 0) {
                keepCount = Math.min(s.getCount(), foodLeft);
                foodLeft -= keepCount;
            } else if (Forest.isSaplingItem(item) && saplingsLeft > 0) {
                keepCount = Math.min(s.getCount(), saplingsLeft);
                saplingsLeft -= keepCount;
            } else if (Survival.isArrowItem(item) && arrowsLeft > 0) {
                keepCount = Math.min(s.getCount(), arrowsLeft);
                arrowsLeft -= keepCount;
            } else if (Miner.scaffoldDropFor(Block.byItem(item)) != null && scaffoldLeft > 0) {
                keepCount = Math.min(s.getCount(), scaffoldLeft);
                scaffoldLeft -= keepCount;
            }

            int send = s.getCount() - keepCount;
            if (send > 0) surplus.put(i, send);
        }
        return surplus;
    }

    static int countSurplusItems(SimpleContainer bag, Set<Item> keepItems) {
        int sum = 0;
        for (int n : collectSurplusCounts(bag, keepItems).values()) sum += n;
        return sum;
    }

    static int emptySlots(SimpleContainer bag) {
        int empty = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (bag.getItem(i).isEmpty()) empty++;
        }
        return empty;
    }

    static Container resolveStorageContainer(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return null;
        BlockState state = level.getBlockState(pos);
        Block b = state.getBlock();
        if (b instanceof ChestBlock cb) {
            return ChestBlock.getContainer(cb, state, level, pos, false);
        }
        if (b == Blocks.BARREL || b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST || b == Blocks.COPPER_CHEST) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof Container c && !(be instanceof AbstractFurnaceBlockEntity)) {
                return c;
            }
        }
        return null;
    }

    static List<BlockPos> findNearbyChests(ServerLevel level, BlockPos anchor, BlockPos sorterOrigin) {
        var found = new ArrayList<BlockPos>();
        for (BlockPos pos : BlockPos.withinManhattan(anchor, 8, 4, 8)) {
            if (resolveStorageContainer(level, pos) != null) {
                found.add(pos.immutable());
            }
        }
        BlockPos origin = sorterOrigin != null ? sorterOrigin : anchor;
        found.sort(Comparator.comparingDouble(pos -> pos.distSqr(origin)));
        return found;
    }

    static boolean canAcceptAny(Container dest, SimpleContainer bag, Map<Integer, Integer> surplus) {
        for (var e : surplus.entrySet()) {
            ItemStack sample = bag.getItem(e.getKey());
            if (sample.isEmpty()) continue;
            for (int d = 0; d < dest.getContainerSize(); d++) {
                ItemStack ds = dest.getItem(d);
                if (ds.isEmpty()) return true;
                if (ItemStack.isSameItemSameComponents(ds, sample) && ds.getCount() < ds.getMaxStackSize()) {
                    return true;
                }
            }
        }
        return false;
    }

    static DepositResult depositIntoContainer(SimpleContainer bag, Container dest, Map<Integer, Integer> surplus) {
        if (bag == null || dest == null || surplus.isEmpty()) return new DepositResult(0, "");
        int totalMoved = 0;
        var breakdown = new LinkedHashMap<Item, Integer>();

        for (var e : surplus.entrySet()) {
            int slot = e.getKey();
            int toSend = e.getValue();
            if (toSend <= 0) continue;
            ItemStack src = bag.getItem(slot);
            if (src.isEmpty()) continue;

            int remaining = Math.min(toSend, src.getCount());
            int movedThisSlot = 0;

            // Merge onto matching existing stacks first.
            for (int d = 0; d < dest.getContainerSize() && remaining > 0; d++) {
                ItemStack existing = dest.getItem(d);
                if (existing.isEmpty() || !ItemStack.isSameItemSameComponents(existing, src)) continue;
                int room = Math.min(dest.getMaxStackSize(), existing.getMaxStackSize()) - existing.getCount();
                if (room <= 0) continue;
                int add = Math.min(remaining, room);
                existing.grow(add);
                remaining -= add;
                movedThisSlot += add;
            }

            // Fill empty chest slots with any remainder.
            for (int d = 0; d < dest.getContainerSize() && remaining > 0; d++) {
                if (!dest.getItem(d).isEmpty()) continue;
                int maxPut = Math.min(remaining, Math.min(dest.getMaxStackSize(), src.getMaxStackSize()));
                if (maxPut <= 0) break;
                dest.setItem(d, src.copyWithCount(maxPut));
                remaining -= maxPut;
                movedThisSlot += maxPut;
            }

            if (movedThisSlot > 0) {
                bag.removeItem(slot, movedThisSlot);
                totalMoved += movedThisSlot;
                breakdown.merge(src.getItem(), movedThisSlot, Integer::sum);
            }
        }

        if (totalMoved > 0) {
            dest.setChanged();
            bag.setChanged();
        }
        var summary = new StringJoiner(", ");
        int shown = 0;
        for (var e : breakdown.entrySet()) {
            summary.add(e.getValue() + " x " + e.getKey().getName(new ItemStack(e.getKey())).getString());
            if (++shown >= 4) break;
        }
        if (breakdown.size() > 4) summary.add("+" + (breakdown.size() - 4) + " more");
        return new DepositResult(totalMoved, summary.toString());
    }

    static final class DepositState {
        private BlockPos targetChest;
        private int deadline;
        private int nextAutoTick;
        private boolean manualRequest;

        boolean active() { return targetChest != null; }
        void cancel() { targetChest = null; manualRequest = false; }

        String requestManual(ServerPlayer p, Villager v, Atlas atlas, java.nio.file.Path worldRoot,
                             SimpleContainer bag, Set<Item> keepItems, int now) {
            var surplus = collectSurplusCounts(bag, keepItems);
            if (surplus.isEmpty()) return "My bag only holds tools, food, and essentials right now.";
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            String dim = level.dimension().identifier().toString();
            Atlas.Spot home = atlas.loadSpot(worldRoot, "home");

            BlockPos chosen = null;
            boolean usedHome = false;
            if (home != null && home.dimension().equals(dim) && home.pos().distSqr(v.blockPosition()) <= 72 * 72) {
                chosen = pickAcceptingChest(level, home.pos(), v.blockPosition(), bag, surplus);
                usedHome = chosen != null;
            }
            if (chosen == null) {
                chosen = pickAcceptingChest(level, v.blockPosition(), v.blockPosition(), bag, surplus);
            }
            if (chosen == null) {
                return (home == null || !home.dimension().equals(dim))
                    ? "I need a chest nearby or a 'home' landmark with chests ('Kai, set home here')."
                    : "No chests with free room near home.";
            }
            targetChest = chosen;
            deadline = now + 600;
            manualRequest = true;
            return usedHome
                ? "Heading to your home chest to deposit surplus loot."
                : "Heading to the nearby chest to store surplus loot.";
        }

        void maybeAutoStart(ServerPlayer p, Villager v, Atlas atlas, java.nio.file.Path worldRoot,
                            SimpleContainer bag, Set<Item> keepItems, int now) {
            if (targetChest != null || now < nextAutoTick) return;
            nextAutoTick = now + 400;

            var surplus = collectSurplusCounts(bag, keepItems);
            int total = 0;
            for (int n : surplus.values()) total += n;
            if (total < 4 || (emptySlots(bag) > 14 && total < 16)) return;

            ServerLevel level = ChunkAnchor.levelOf(v, p);
            Atlas.Spot home = atlas.loadSpot(worldRoot, "home");
            if (home == null || !home.dimension().equals(level.dimension().identifier().toString())) return;
            if (home.pos().distSqr(v.blockPosition()) > 22 * 22) return;

            BlockPos chosen = pickAcceptingChest(level, home.pos(), v.blockPosition(), bag, surplus);
            if (chosen != null) {
                targetChest = chosen;
                deadline = now + 400;
                manualRequest = false;
            }
        }

        boolean tick(ServerPlayer p, Villager v, SimpleContainer bag, Set<Item> keepItems, int now, Backpack backpack) {
            return tick(p, v, bag, keepItems, now, backpack, null);
        }

        boolean tick(ServerPlayer p, Villager v, SimpleContainer bag, Set<Item> keepItems, int now, Backpack backpack,
                     Doors.PassageController doors) {
            if (targetChest == null) return false;
            if (now >= deadline) {
                if (manualRequest) Kai.say(p, "Couldn't reach the chest in time.");
                cancel();
                return false;
            }
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            Container chest = resolveStorageContainer(level, targetChest);
            if (chest == null) {
                cancel();
                return false;
            }
            if (doors != null) doors.tick(p, v, targetChest, now);
            Vec3 center = Vec3.atCenterOf(targetChest);
            if (v.getEyePosition().distanceTo(center) > 3.2) {
                v.getNavigation().moveTo(center.x, targetChest.getY(), center.z, 0.72);
                v.getLookControl().setLookAt(center.x, center.y, center.z);
                return true;
            }

            v.getNavigation().stop();
            v.getLookControl().setLookAt(center.x, center.y, center.z);
            var surplus = collectSurplusCounts(bag, keepItems);
            DepositResult res = depositIntoContainer(bag, chest, surplus);
            boolean wasManual = manualRequest;
            cancel();
            if (res.movedItems() > 0) {
                if (backpack != null) {
                    backpack.markDirty();
                    backpack.flushIfDirty();
                }
                v.swing(InteractionHand.MAIN_HAND);
                level.playSound(null, targetChest.getX() + 0.5, targetChest.getY() + 0.5, targetChest.getZ() + 0.5,
                    SoundEvents.CHEST_CLOSE, SoundSource.BLOCKS, 0.5f, 1.0f);
                Kai.say(p, "Stored " + res.movedItems() + " surplus items in home chest (" + res.summary() + ").");
            } else if (wasManual) {
                Kai.say(p, "The chest doesn't have room for those items.");
            }
            return false;
        }

        private static BlockPos pickAcceptingChest(ServerLevel level, BlockPos anchor, BlockPos origin,
                                                   SimpleContainer bag, Map<Integer, Integer> surplus) {
            for (BlockPos pos : findNearbyChests(level, anchor, origin)) {
                Container c = resolveStorageContainer(level, pos);
                if (c != null && canAcceptAny(c, bag, surplus)) return pos;
            }
            return null;
        }
    }
}
