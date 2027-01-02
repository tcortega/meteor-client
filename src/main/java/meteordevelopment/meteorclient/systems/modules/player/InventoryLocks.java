/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Method;

/** The slots the player locked in Inventory Profiles Next, by player inventory index. */
final class InventoryLocks {
    private static final boolean LOADED = FabricLoader.getInstance().isModLoaded("inventoryprofilesnext");
    private static Object handler;
    private static Method isSlotLocked;

    private InventoryLocks() {}

    static boolean isLocked(int index) {
        if (!LOADED) return false;

        try {
            if (isSlotLocked == null) {
                Class<?> type = Class.forName("org.anti_ad.mc.ipnext.event.LockSlotsHandler");
                handler = type.getField("INSTANCE").get(null);
                isSlotLocked = type.getMethod("isSlotLocked", int.class);
            }

            return (boolean) isSlotLocked.invoke(handler, index);
        }
        catch (ReflectiveOperationException e) {
            // An unreadable lock list must not be treated as empty.
            return true;
        }
    }
}
