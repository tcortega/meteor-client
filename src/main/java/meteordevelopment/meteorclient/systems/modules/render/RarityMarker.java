/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ZenithRarity;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.ItemStack;
import net.minecraft.text.TextColor;

public class RarityMarker extends Module {
    public RarityMarker() {
        super(Categories.Render, "rarity-marker", "Marks rare or better items with their Zenith rarity color.");
    }

    public static boolean draw(DrawContext context, ItemStack stack, int x, int y) {
        TextColor color = ZenithRarity.getColor(stack);
        if (color == null) return false;

        context.fill(x + 12, y, x + 15, y + 5, 200, LuckMarker.BACKGROUND);
        context.fill(x + 11, y + 1, x + 16, y + 4, 200, LuckMarker.BACKGROUND);
        context.fill(x + 12, y + 1, x + 15, y + 4, 200, 0xFF000000 | color.getRgb());
        return true;
    }
}
