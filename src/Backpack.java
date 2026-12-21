package companion;

import com.mojang.serialization.DataResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.*;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.*;
import net.minecraft.world.item.equipment.Equippable;

/**
 * Manages Kai's persistent 36-slot chest UI backpack:
 * slots 0..26 & 32..35 expose a 31-slot general storage container used by crafting/mining,
 * while slots 27..31 synchronize Kai's HEAD, CHEST, LEGS, FEET, and OFFHAND gear.
 */
final class Backpack {
    static final int STORAGE_SIZE = 31;
    static final int GEAR_SIZE = 5;
    static final int UI_SIZE = 36;
    static final int GEAR_UI_START = 27;

    private static final Map<Item, Integer> ARMOR_RANK = Map.ofEntries(
        Map.entry(Items.LEATHER_HELMET, 10), Map.entry(Items.LEATHER_CHESTPLATE, 10),
        Map.entry(Items.LEATHER_LEGGINGS, 10), Map.entry(Items.LEATHER_BOOTS, 10),
        Map.entry(Items.GOLDEN_HELMET, 20), Map.entry(Items.GOLDEN_CHESTPLATE, 20),
        Map.entry(Items.GOLDEN_LEGGINGS, 20), Map.entry(Items.GOLDEN_BOOTS, 20),
        Map.entry(Items.COPPER_HELMET, 25), Map.entry(Items.COPPER_CHESTPLATE, 25),
        Map.entry(Items.COPPER_LEGGINGS, 25), Map.entry(Items.COPPER_BOOTS, 25),
        Map.entry(Items.CHAINMAIL_HELMET, 30), Map.entry(Items.CHAINMAIL_CHESTPLATE, 30),
        Map.entry(Items.CHAINMAIL_LEGGINGS, 30), Map.entry(Items.CHAINMAIL_BOOTS, 30),
        Map.entry(Items.TURTLE_HELMET, 35),
        Map.entry(Items.IRON_HELMET, 40), Map.entry(Items.IRON_CHESTPLATE, 40),
        Map.entry(Items.IRON_LEGGINGS, 40), Map.entry(Items.IRON_BOOTS, 40),
        Map.entry(Items.DIAMOND_HELMET, 60), Map.entry(Items.DIAMOND_CHESTPLATE, 60),
        Map.entry(Items.DIAMOND_LEGGINGS, 60), Map.entry(Items.DIAMOND_BOOTS, 60),
        Map.entry(Items.NETHERITE_HELMET, 80), Map.entry(Items.NETHERITE_CHESTPLATE, 80),
        Map.entry(Items.NETHERITE_LEGGINGS, 80), Map.entry(Items.NETHERITE_BOOTS, 80)
    );

    private final Path file;
    private final RegistryAccess registryAccess;
    private final SimpleContainer storage = trackedContainer(STORAGE_SIZE);
    private final SimpleContainer gear = trackedContainer(GEAR_SIZE);
    private int openViewers;
    private boolean dirty;

    private SimpleContainer trackedContainer(int size) {
        return new SimpleContainer(size) {
            @Override
            public void setChanged() {
                super.setChanged();
                dirty = true;
            }
        };
    }

    Backpack() {
        this.file = null;
        this.registryAccess = null;
    }

    private Backpack(Path file, RegistryAccess registryAccess) {
        this.file = file;
        this.registryAccess = registryAccess;
        load();
    }

    static Backpack open(Path worldRoot, RegistryAccess registryAccess) {
        return new Backpack(worldRoot.resolve("kai-backpack.dat"), registryAccess);
    }

    SimpleContainer storage() { return storage; }
    SimpleContainer gear() { return gear; }
    boolean isMenuOpen() { return openViewers > 0; }
    void markDirty() { dirty = true; }

    void flushIfDirty() {
        if (dirty) save();
    }

    static int gearIndexForSlot(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> 0;
            case CHEST -> 1;
            case LEGS -> 2;
            case FEET -> 3;
            case OFFHAND -> 4;
            default -> -1;
        };
    }

    static EquipmentSlot slotForGearIndex(int gearIndex) {
        return switch (gearIndex) {
            case 0 -> EquipmentSlot.HEAD;
            case 1 -> EquipmentSlot.CHEST;
            case 2 -> EquipmentSlot.LEGS;
            case 3 -> EquipmentSlot.FEET;
            case 4 -> EquipmentSlot.OFFHAND;
            default -> null;
        };
    }

    static EquipmentSlot armorSlotFor(ItemStack stack) {
        if (stack.isEmpty()) return null;
        Equippable eq = stack.get(DataComponents.EQUIPPABLE);
        if (eq == null) return null;
        EquipmentSlot s = eq.slot();
        return (s == EquipmentSlot.HEAD || s == EquipmentSlot.CHEST
            || s == EquipmentSlot.LEGS || s == EquipmentSlot.FEET) ? s : null;
    }

    static int armorScore(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        Integer ranked = ARMOR_RANK.get(stack.getItem());
        if (ranked != null) return ranked;
        return armorSlotFor(stack) != null ? 5 : 0;
    }

    static boolean isShield(ItemStack stack) {
        return !stack.isEmpty() && (stack.getItem() == Items.SHIELD || stack.getItem() instanceof ShieldItem);
    }

    static boolean mayPlaceInUiGearSlot(int gearIndex, ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (gearIndex == 4) {
            return isShield(stack)
                || stack.getItem() == Items.TORCH
                || stack.getItem() == Items.SOUL_TORCH
                || stack.getItem() == Items.COPPER_TORCH
                || stack.getItem() == Items.TOTEM_OF_UNDYING;
        }
        EquipmentSlot expected = slotForGearIndex(gearIndex);
        return expected != null && armorSlotFor(stack) == expected;
    }

    /**
     * Automatically equips stronger armor and shields from general storage when free or upgrading,
     * unless a player currently has Kai's menu open rearranging items manually.
     */
    boolean autoEquipFromStorage(Villager v) {
        if (openViewers > 0) return false;
        boolean changed = false;

        // Upgrade armor slots (HEAD, CHEST, LEGS, FEET).
        for (int g = 0; g < 4; g++) {
            EquipmentSlot slot = slotForGearIndex(g);
            ItemStack current = gear.getItem(g);
            if (!current.isEmpty() && armorSlotFor(current) != slot) {
                ItemStack leftover = storage.addItem(current.copy());
                if (leftover.isEmpty()) {
                    gear.setItem(g, ItemStack.EMPTY);
                    current = ItemStack.EMPTY;
                    changed = true;
                }
            }
            int currentScore = armorScore(current);
            int currentRemaining = current.isDamageableItem()
                ? current.getMaxDamage() - current.getDamageValue()
                : Integer.MAX_VALUE;
            boolean currentCritical = !current.isEmpty() && current.isDamageableItem()
                && currentRemaining <= Math.max(8, current.getMaxDamage() / 5);
            int bestStorageIdx = -1;
            int bestScore = currentScore;
            for (int i = 0; i < storage.getContainerSize(); i++) {
                ItemStack cand = storage.getItem(i);
                if (cand.isEmpty() || armorSlotFor(cand) != slot) continue;
                int score = ARMOR_RANK.getOrDefault(cand.getItem(), 0);
                if (score <= 0) continue; // Ignore pumpkins/skulls for auto-equip.
                int candRemaining = cand.isDamageableItem()
                    ? cand.getMaxDamage() - cand.getDamageValue()
                    : Integer.MAX_VALUE;
                boolean swapWornSameTier = score == bestScore && currentCritical
                    && candRemaining > currentRemaining + 20;
                if (score > bestScore || swapWornSameTier) {
                    bestScore = score;
                    bestStorageIdx = i;
                }
            }
            if (bestStorageIdx >= 0) {
                ItemStack upgrade = storage.removeItem(bestStorageIdx, 1);
                if (!current.isEmpty()) {
                    ItemStack overflow = storage.addItem(current.copy());
                    if (!overflow.isEmpty()) {
                        storage.setItem(bestStorageIdx, upgrade);
                        continue;
                    }
                }
                gear.setItem(g, upgrade);
                changed = true;
                if (v != null) playEquipSound(v, upgrade);
            }
        }

        // Auto-equip Shield into OFFHAND (gear slot 4) if OFFHAND is empty.
        ItemStack offhand = gear.getItem(4);
        if (offhand.isEmpty()) {
            for (int i = 0; i < storage.getContainerSize(); i++) {
                ItemStack cand = storage.getItem(i);
                if (!isShield(cand)) continue;
                gear.setItem(4, storage.removeItem(i, 1));
                changed = true;
                break;
            }
        }
        return changed;
    }

    private static void playEquipSound(Villager v, ItemStack armor) {
        Equippable eq = armor.get(DataComponents.EQUIPPABLE);
        if (eq != null && v.level() != null && !v.level().isClientSide()) {
            v.level().playSound(null, v.getX(), v.getY(), v.getZ(), eq.equipSound(), SoundSource.NEUTRAL, 0.7f, 1.0f);
        }
    }

    /**
     * Pushes Kai's gear container onto the live Villager entity slots and prevents death-drop duplication.
     */
    void syncToEntity(Villager v) {
        if (v == null) return;
        for (int g = 0; g < GEAR_SIZE; g++) {
            EquipmentSlot slot = slotForGearIndex(g);
            ItemStack target = gear.getItem(g);
            ItemStack worn = v.getItemBySlot(slot);
            if (!ItemStack.matches(worn, target)) {
                v.setItemSlot(slot, target.isEmpty() ? ItemStack.EMPTY : target.copy());
            }
            if (v instanceof Mob mob) {
                mob.setDropChance(slot, 0.0f);
            }
        }
        if (v instanceof Mob mob) {
            mob.setDropChance(EquipmentSlot.MAINHAND, 0.0f);
        }
    }

    /**
     * Pulls modified offhand durability (for example after blocking hits with a Shield) back into gear.
     */
    void updateOffhandStack(ItemStack updated) {
        gear.setItem(4, updated.isEmpty() ? ItemStack.EMPTY : updated.copy());
        dirty = true;
    }

    boolean migrateLegacy(SimpleContainer oldVillagerBag) {
        if (oldVillagerBag == null) return false;
        boolean moved = false;
        for (int i = 0; i < oldVillagerBag.getContainerSize(); i++) {
            ItemStack s = oldVillagerBag.getItem(i);
            if (s.isEmpty()) continue;
            ItemStack leftover = storage.addItem(s.copy());
            if (leftover.getCount() != s.getCount()) {
                oldVillagerBag.setItem(i, leftover);
                moved = true;
            }
        }
        if (moved) save();
        return moved;
    }

    Container uiContainer() {
        return new Container() {
            private SimpleContainer delegate(int slot) {
                return slot >= GEAR_UI_START && slot < GEAR_UI_START + GEAR_SIZE ? gear : storage;
            }

            private int localIndex(int slot) {
                if (slot < GEAR_UI_START) return slot;
                if (slot < GEAR_UI_START + GEAR_SIZE) return slot - GEAR_UI_START;
                return slot - GEAR_SIZE; // Maps 32..35 -> storage 27..30
            }

            @Override public int getContainerSize() { return UI_SIZE; }
            @Override public boolean isEmpty() { return storage.isEmpty() && gear.isEmpty(); }
            @Override public ItemStack getItem(int slot) { return delegate(slot).getItem(localIndex(slot)); }
            @Override public ItemStack removeItem(int slot, int amount) {
                ItemStack res = delegate(slot).removeItem(localIndex(slot), amount);
                if (!res.isEmpty()) dirty = true;
                return res;
            }
            @Override public ItemStack removeItemNoUpdate(int slot) {
                ItemStack res = delegate(slot).removeItemNoUpdate(localIndex(slot));
                if (!res.isEmpty()) dirty = true;
                return res;
            }
            @Override public void setItem(int slot, ItemStack stack) {
                delegate(slot).setItem(localIndex(slot), stack);
                dirty = true;
            }
            @Override public void setChanged() { storage.setChanged(); gear.setChanged(); dirty = true; }
            @Override public boolean stillValid(Player player) { return true; }
            @Override public void clearContent() { storage.clearContent(); gear.clearContent(); dirty = true; }
        };
    }

    void openMenu(ServerPlayer player, Villager kai, Runnable afterClose) {
        if (kai == null || !kai.isAlive()) return;
        Container ui = uiContainer();
        Component title = Component.literal("Kai | Bag (Row4: H C L B Shield)");
        player.openMenu(new SimpleMenuProvider((syncId, playerInv, p) -> new ChestMenu(MenuType.GENERIC_9x4, syncId, playerInv, ui, 4) {
            {
                for (int g = 0; g < GEAR_SIZE; g++) {
                    int uiSlot = GEAR_UI_START + g;
                    int gearIdx = g;
                    Slot orig = this.slots.get(uiSlot);
                    Slot replacement = new Slot(ui, uiSlot, orig.x, orig.y) {
                        @Override public boolean mayPlace(ItemStack stack) {
                            return mayPlaceInUiGearSlot(gearIdx, stack);
                        }
                        @Override public int getMaxStackSize() {
                            return gearIdx == 4 ? 64 : 1;
                        }
                    };
                    replacement.index = orig.index;
                    this.slots.set(uiSlot, replacement);
                }
                openViewers++;
                if (kai.level() != null && !kai.level().isClientSide()) {
                    kai.level().playSound(null, kai.getX(), kai.getY(), kai.getZ(),
                        SoundEvents.CHEST_OPEN, SoundSource.NEUTRAL, 0.55f, 1.15f);
                }
            }

            @Override
            public void slotsChanged(Container container) {
                super.slotsChanged(container);
                syncToEntity(kai);
                flushIfDirty();
            }

            @Override
            public boolean stillValid(Player p) {
                return kai.isAlive() && !kai.isRemoved() && p.distanceTo(kai) <= 8.0;
            }

            @Override
            public void removed(Player p) {
                super.removed(p);
                openViewers = Math.max(0, openViewers - 1);
                syncToEntity(kai);
                save();
                afterClose.run();
                if (kai.level() != null && !kai.level().isClientSide()) {
                    kai.level().playSound(null, kai.getX(), kai.getY(), kai.getZ(),
                        SoundEvents.CHEST_CLOSE, SoundSource.NEUTRAL, 0.55f, 1.15f);
                }
            }
        }, title));
    }

    private void load() {
        if (file == null || registryAccess == null || !Files.exists(file)) return;
        try {
            CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            RegistryOps<Tag> ops = registryAccess.createSerializationContext(NbtOps.INSTANCE);
            readContainer(root.getListOrEmpty("storage"), storage, ops);
            readContainer(root.getListOrEmpty("gear"), gear, ops);
            dirty = false;
        } catch (IOException | RuntimeException ignored) {
            storage.clearContent();
            gear.clearContent();
        }
    }

    void save() {
        if (file == null || registryAccess == null) return;
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            RegistryOps<Tag> ops = registryAccess.createSerializationContext(NbtOps.INSTANCE);
            var root = new CompoundTag();
            root.put("storage", writeContainer(storage, ops));
            root.put("gear", writeContainer(gear, ops));
            NbtIo.writeCompressed(root, file);
            dirty = false;
        } catch (IOException ignored) {
            // Do not crash gameplay on transient disk errors.
        }
    }

    private static ListTag writeContainer(SimpleContainer container, RegistryOps<Tag> ops) {
        var list = new ListTag();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack s = container.getItem(i);
            if (s.isEmpty()) continue;
            DataResult<Tag> enc = ItemStack.OPTIONAL_CODEC.encodeStart(ops, s);
            Optional<Tag> tag = enc.result();
            if (tag.isEmpty()) continue;
            var entry = new CompoundTag();
            entry.putInt("Slot", i);
            entry.put("Item", tag.get());
            list.add(entry);
        }
        return list;
    }

    private static void readContainer(ListTag list, SimpleContainer container, RegistryOps<Tag> ops) {
        container.clearContent();
        for (Tag element : list) {
            if (!(element instanceof CompoundTag entry)) continue;
            int slot = entry.getIntOr("Slot", -1);
            if (slot < 0 || slot >= container.getContainerSize()) continue;
            Tag itemTag = entry.get("Item");
            if (itemTag == null) continue;
            ItemStack.OPTIONAL_CODEC.parse(ops, itemTag).result().ifPresent(s -> {
                if (!s.isEmpty()) container.setItem(slot, s);
            });
        }
    }
}
