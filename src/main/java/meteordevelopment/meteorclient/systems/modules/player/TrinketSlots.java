/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import dev.emi.trinkets.TrinketSlot;
import dev.emi.trinkets.api.SlotAttributes;
import dev.emi.trinkets.api.SlotReference;
import dev.emi.trinkets.api.SlotType;
import dev.emi.trinkets.api.TrinketInventory;
import dev.emi.trinkets.api.TrinketsApi;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.Slot;

/** Everything that links against Trinkets. Only call this when Trinkets is loaded. */
final class TrinketSlots {
    private TrinketSlots() {}

    /** Stable name of a Trinkets slot, such as {@code hand/glove/0}, or null for any other slot. */
    static String position(Slot slot) {
        if (!(slot instanceof TrinketSlot trinket) || !(slot.inventory instanceof TrinketInventory)) return null;

        SlotType type = trinket.getType();
        return type.getGroup() + "/" + type.getName() + "/" + slot.getIndex();
    }

    /** True for a piece that adds or removes slots when worn there, which makes Trinkets drop whatever no longer fits. */
    static boolean changesSlots(ItemStack stack, Slot slot, LivingEntity entity) {
        var reference = new SlotReference((TrinketInventory) slot.inventory, slot.getIndex());
        var modifiers = TrinketsApi.getTrinket(stack.getItem()).getModifiers(stack, reference, entity, SlotAttributes.getUuid(reference));

        return modifiers.keySet().stream().anyMatch(attribute -> attribute instanceof SlotAttributes.SlotEntityAttribute);
    }
}
