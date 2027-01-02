/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.utils.render.RenderUtils;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LootESPTest {
    @Test
    void includesTheBoundaryButNotAHigherCenterOutsideIt() {
        // I5: the player stands on a slab four blocks from the Lootr chest.
        Vec3d player = new Vec3d(0.5, 100.5, 0.5);
        Vec3d chest = new BlockPos(0, 100, -4).toCenterPos();

        assertTrue(RenderUtils.inRange(player, chest, 5));
        assertTrue(RenderUtils.inRange(player, chest, 4));
        assertFalse(RenderUtils.inRange(player, chest, 3));
        assertFalse(RenderUtils.inRange(player, chest.add(0, 1, 0), 4));
    }

    @Test
    void showsExactChunkEquivalentsForTheBlockRadius() {
        // The radius control accepts individual blocks, not only whole chunks.
        assertEquals("128 blocks = 8 chunks", LootESP.rangeText(128));
        assertEquals("16 blocks = 1 chunk", LootESP.rangeText(16));
        assertEquals("17 blocks = 1.0625 chunks", LootESP.rangeText(17));
        assertEquals("1 block = 0.0625 chunks", LootESP.rangeText(1));
    }
}
