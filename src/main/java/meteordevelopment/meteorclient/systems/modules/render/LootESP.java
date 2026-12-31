/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WLabel;
import meteordevelopment.meteorclient.mixininterface.ILootrBlockEntity;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.network.packet.s2c.play.WorldTimeUpdateS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.zestyblaze.lootr.entity.LootrChestMinecartEntity;

import java.util.ArrayList;
import java.util.List;

public class LootESP extends Module {
    private final Color lineColor = new Color(255, 160, 0);
    private final Color sideColor = new Color(lineColor).a(50);
    private final List<LootrChestMinecartEntity> carts = new ArrayList<>();
    private WLabel rangeLabel;

    private final Setting<Integer> radius = settings.getDefaultGroup().add(new IntSetting.Builder()
        .name("radius")
        .description("Maximum distance in blocks to the center of a loaded container.")
        .defaultValue(128)
        .range(1, 512)
        .sliderRange(1, 128)
        .onChanged(blocks -> {
            if (rangeLabel != null) rangeLabel.set(rangeText(blocks));
        })
        .build()
    );

    public LootESP() {
        super(Categories.Render, "loot-esp", "Highlights Lootr containers not marked as opened by you.");
    }

    @Override
    public WLabel getWidget(GuiTheme theme) {
        rangeLabel = theme.label(rangeText(radius.get()));
        return rangeLabel;
    }

    static String rangeText(int blocks) {
        String chunks = blocks % 16 == 0 ? Integer.toString(blocks / 16) : Double.toString(blocks / 16.0);
        return blocks + (blocks == 1 ? " block" : " blocks") + " = " + chunks + (blocks == 16 ? " chunk" : " chunks");
    }

    @Override
    public void onDeactivate() {
        carts.clear();
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (!(event.packet instanceof WorldTimeUpdateS2CPacket)) return;

        // Lootr sends an existing mark just after the spawn bundle. A later server update
        // orders those packets without guessing a delay. Only isOpened reports the current mark.
        mc.execute(() -> {
            carts.clear();
            if (!isActive() || mc.world == null) return;
            for (Entity entity : mc.world.getEntities()) {
                if (entity instanceof LootrChestMinecartEntity cart) carts.add(cart);
            }
        });
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        Vec3d player = mc.player.getPos();
        int range = radius.get();

        for (BlockEntity block : Utils.blockEntities()) {
            if (!(block instanceof ILootrBlockEntity loot) || block.isRemoved() || !loot.meteor$isUnopenedBy(mc.player.getUuid())) continue;

            BlockPos pos = block.getPos();
            if (!inRange(player, pos.toCenterPos(), range)) continue;

            VoxelShape shape = block.getCachedState().getOutlineShape(mc.world, pos);
            if (!shape.isEmpty()) event.renderer.box(shape.getBoundingBox().offset(pos), sideColor, lineColor, ShapeMode.Both, 0);
        }

        for (LootrChestMinecartEntity cart : carts) {
            if (cart.isRemoved() || mc.world.getEntityById(cart.getId()) != cart || cart.isOpened()) continue;

            Box box = cart.getBoundingBox();
            if (!inRange(player, box.getCenter(), range)) continue;

            Vec3d offset = cart.getLerpedPos(event.tickDelta).subtract(cart.getPos());
            event.renderer.box(box.offset(offset), sideColor, lineColor, ShapeMode.Both, 0);
        }
    }

    static boolean inRange(Vec3d player, Vec3d center, int radius) {
        return player.squaredDistanceTo(center) <= radius * radius;
    }
}
