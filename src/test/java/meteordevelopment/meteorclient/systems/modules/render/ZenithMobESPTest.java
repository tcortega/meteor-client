/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.utils.player.ZenithRarity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.text.TextColor;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;

import static net.minecraft.entity.EquipmentSlot.*;
import static org.junit.jupiter.api.Assertions.*;

class ZenithMobESPTest {
    @Test
    void choosesTheHighestQualifyingPieceOrNothing() {
        var gear = new EnumMap<EquipmentSlot, ZenithRarity.Match>(EquipmentSlot.class);
        assertNull(ZenithMobESP.select(gear::get));

        gear.put(MAINHAND, new ZenithRarity.Match(4, TextColor.fromRgb(0xffffff)));
        gear.put(LEGS, new ZenithRarity.Match(7, TextColor.fromRgb(0x112233)));
        gear.put(FEET, new ZenithRarity.Match(5, TextColor.fromRgb(0x445566)));
        var best = ZenithMobESP.select(gear::get);
        assertEquals(LEGS, best.slot());
        assertSame(gear.get(LEGS), best.rarity());
    }

    @Test
    void resolvesTiesInHandThenArmorOrder() {
        var gear = new EnumMap<EquipmentSlot, ZenithRarity.Match>(EquipmentSlot.class);
        for (var slot : EquipmentSlot.values()) gear.put(slot, new ZenithRarity.Match(1, TextColor.fromRgb(0)));

        for (var slot : new EquipmentSlot[] { MAINHAND, OFFHAND, HEAD, CHEST, LEGS, FEET }) {
            assertEquals(slot, ZenithMobESP.select(gear::get).slot());
            gear.remove(slot);
        }
    }
}
