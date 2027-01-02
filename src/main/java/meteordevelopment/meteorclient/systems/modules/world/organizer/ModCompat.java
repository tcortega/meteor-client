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
        // Empty upgrade slots may be saved as air entries.
        NbtList items = nbt.getCompound("Upgrades").getList("Items", NbtElement.COMPOUND_TYPE);
        return items.stream().anyMatch(item -> !((NbtCompound) item).getString("id").equals("minecraft:air"));
    }

    /** Opens the worn backpack, or the one in an inventory slot, the way the mod's own key does. */
    static void openBackpack(Integer inventoryIndex) {
        Object[] args = inventoryIndex == null ? new Object[0] : new Object[] {inventoryIndex, false};
        call(BACKPACK + "network.ServerboundActionTagPacket", "create", new Class<?>[] {int.class, Object[].class}, null, inventoryIndex == null ? 1 : 2, args);
    }

    /** Storage slots of an open backpack the player marked as memory or unsortable. */
    static Set<Integer> reservedSlots(ScreenHandler handler) {
        Object wrapper = call(handler.getClass().getName(), "getWrapper", new Class<?>[0], handler);
        String type = BACKPACK + "inventory.BackpackWrapper";
        Set<Integer> reserved = new HashSet<>();
        for (Object slot : (List<?>) call(type, "getUnsortableSlots", new Class<?>[0], wrapper)) reserved.add((Integer) slot);
        for (Object memory : (List<?>) call(type, "getMemorySlots", new Class<?>[0], wrapper)) {
            reserved.add((Integer) call("com.mojang.datafixers.util.Pair", "getFirst", new Class<?>[0], memory));
        }
        return reserved;
    }
}
