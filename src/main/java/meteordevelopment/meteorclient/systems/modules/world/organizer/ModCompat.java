/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world.organizer;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.screen.ScreenHandler;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Optional mods reached by reflection, so the client builds and runs without them.
 */
class ModCompat {
    private static final String BACKPACK = "com.tiviacz.travelersbackpack.";

    private static Object call(String type, String method, Class<?>[] types, Object target, Object... args) {
        try {
            return Class.forName(type).getMethod(method, types).invoke(target, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(type + "." + method, e);
        }
    }

    // Inventory Profiles Next

    /** Whether the player locked this inventory slot in Inventory Profiles Next. */
    static boolean isLocked(int inventoryIndex) {
        if (!FabricLoader.getInstance().isModLoaded("inventoryprofilesnext")) return false;

        String type = "org.anti_ad.mc.ipnext.event.LockSlotsHandler";
        try {
            Object handler = Class.forName(type).getField("INSTANCE").get(null);
            return (boolean) call(type, "getEnabled", new Class<?>[0], handler)
                && (boolean) call(type, "isSlotLocked", new Class<?>[] {int.class}, handler, inventoryIndex);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(type, e);
        }
    }

    // Traveler's Backpack

    static boolean hasBackpackMod() {
        return FabricLoader.getInstance().isModLoaded("travelersbackpack");
    }

    static boolean isBackpack(ItemStack stack) {
        if (stack.isEmpty() || !hasBackpackMod()) return false;
        try {
            return Class.forName(BACKPACK + "items.TravelersBackpackItem").isInstance(stack.getItem());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static ItemStack wornBackpack() {
        if (!hasBackpackMod()) return ItemStack.EMPTY;
        return (ItemStack) call(BACKPACK + "component.ComponentUtils", "getWearingBackpack", new Class<?>[] {PlayerEntity.class}, null, mc.player);
    }

    /** Upgrades can move, consume or hand back items when the backpack closes, so any upgrade rules it out. */
    static boolean hasUpgrades(ItemStack backpack) {
        NbtCompound nbt = backpack.getNbt();
        if (nbt == null) return false;
        return !stored(nbt, "Upgrades").isEmpty();
    }

    /** What one of the backpack's inventories holds. Empty slots may be saved as air entries. */
    private static NbtList stored(NbtCompound backpack, String inventory) {
        NbtList stored = new NbtList();
        for (NbtElement item : backpack.getCompound(inventory).getList("Items", NbtElement.COMPOUND_TYPE)) {
            if (!((NbtCompound) item).getString("id").equals("minecraft:air")) stored.add(item);
        }
        return stored;
    }

    /** Opens the worn backpack, or the one in an inventory slot, the way the mod's own key does. */
    static void openBackpack(Integer inventoryIndex) {
        Object[] args = inventoryIndex == null ? new Object[0] : new Object[] {inventoryIndex, false};
        call(BACKPACK + "network.ServerboundActionTagPacket", "create", new Class<?>[] {int.class, Object[].class}, null, inventoryIndex == null ? 1 : 2, args);
    }

    /** The inventory slot of the backpack an open menu shows, or -1 for the worn one. */
    static int openedSlot(ScreenHandler handler) {
        Object wrapper = wrapper(handler);
        String type = BACKPACK + "inventory.BackpackWrapper";
        Object context = call(type, "getOpenContext", new Class<?>[0], wrapper);
        boolean equipped = (boolean) call(BACKPACK + "inventory.OpenContext", "isEquipped", new Class<?>[0], context);
        return equipped ? -1 : (int) call(type, "getBackpackSlotIndex", new Class<?>[0], wrapper);
    }

    static ItemStack openedBackpack(ScreenHandler handler) {
        return (ItemStack) call(BACKPACK + "inventory.BackpackWrapper", "getBackpackStack", new Class<?>[0], wrapper(handler));
    }

    /** The same backpack, whatever the mod rewrites in it while it is open: contents, empty upgrade slots, looks. */
    static boolean isSameBackpack(ItemStack a, ItemStack b) {
        return a.getItem() == b.getItem() && a.getCount() == b.getCount() && Objects.equals(lasting(a), lasting(b));
    }

    private static NbtCompound lasting(ItemStack backpack) {
        NbtCompound nbt = backpack.getNbt() == null ? new NbtCompound() : backpack.getNbt().copy();
        // Opening it also writes its empty tool slots.
        NbtList tools = stored(nbt, "ToolsInventory");
        for (String key : List.of("Inventory", "Upgrades", "ToolsInventory", "RenderInfo")) nbt.remove(key);
        if (!tools.isEmpty()) nbt.put("Tools", tools);
        return nbt;
    }

    private static Object wrapper(ScreenHandler handler) {
        return call(handler.getClass().getName(), "getWrapper", new Class<?>[0], handler);
    }

    /** Storage slots of an open backpack the player marked as memory or unsortable. */
    static Set<Integer> reservedSlots(ScreenHandler handler) {
        Object wrapper = wrapper(handler);
        String type = BACKPACK + "inventory.BackpackWrapper";
        Set<Integer> reserved = new HashSet<>();
        for (Object slot : (List<?>) call(type, "getUnsortableSlots", new Class<?>[0], wrapper)) reserved.add((Integer) slot);
        for (Object memory : (List<?>) call(type, "getMemorySlots", new Class<?>[0], wrapper)) {
            reserved.add((Integer) call("com.mojang.datafixers.util.Pair", "getFirst", new Class<?>[0], memory));
        }
        return reserved;
    }
}
