/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ZenithRarity;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.text.TextColor;
import net.minecraft.util.math.Vec3d;

public class RareItemESP extends Module {
    private final Color lineColor = new Color();
    private final Color sideColor = new Color();

    private final Setting<Integer> radius = settings.getDefaultGroup().add(new IntSetting.Builder()
        .name("radius")
        .description("Maximum distance in blocks to the center of a dropped item.")
        .defaultValue(32)
        .range(1, 96)
        .sliderRange(1, 96)
        .build()
    );

    public RareItemESP() {
        super(Categories.Render, "rare-item-ESP", "Highlights rare or better drops in their Zenith rarity color.");
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        Vec3d player = mc.player.getPos();
        int range = radius.get();

        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof ItemEntity item) || item.isRemoved()) continue;
            if (!RenderUtils.inRange(player, item.getBoundingBox().getCenter(), range)) continue;

            TextColor color = ZenithRarity.getColor(item.getStack());
            if (color == null) continue;

            int rgb = color.getRgb() & 0xFFFFFF;
            lineColor.set(Color.toRGBAR(rgb), Color.toRGBAG(rgb), Color.toRGBAB(rgb), 255);
            sideColor.set(lineColor).a(50);
            RenderUtils.drawEntityBox(event, item, sideColor, lineColor);
        }
    }
}
