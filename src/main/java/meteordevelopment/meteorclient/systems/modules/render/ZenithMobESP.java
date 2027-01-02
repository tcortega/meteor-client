/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.settings.ProvidedStringSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ZenithRarity;
import meteordevelopment.meteorclient.utils.render.NametagUtils;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static net.minecraft.entity.EquipmentSlot.*;

public class ZenithMobESP extends Module {
    private static final EquipmentSlot[] SLOTS = { MAINHAND, OFFHAND, HEAD, CHEST, LEGS, FEET };
    private final List<Label> labels = new ArrayList<>();

    private final Setting<String> minimumRarity = settings.getDefaultGroup().add(new ProvidedStringSetting.Builder()
        .name("minimum-rarity")
        .description("Lowest Zenith rarity to highlight, inclusive.")
        .defaultValue(ZenithRarity.RARE.toString())
        .supplier(ZenithRarity::ids)
        .build()
    );

    public ZenithMobESP() {
        super(Categories.Render, "zenith-mob-esp", "Highlights monsters wearing or holding Zenith gear.");
    }

    record Piece(EquipmentSlot slot, ZenithRarity.Match rarity) {}
    private record Label(Vector3d pos, ItemStack stack, int color, long distance) {}

    static @Nullable Piece select(Function<EquipmentSlot, ZenithRarity.Match> lookup) {
        Piece best = null;
        for (EquipmentSlot slot : SLOTS) {
            ZenithRarity.Match match = lookup.apply(slot);
            if (match != null && (best == null || match.order() > best.rarity.order())) best = new Piece(slot, match);
        }
        return best;
    }

    @Override
    public void onDeactivate() {
        labels.clear();
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        labels.clear();
        Identifier minimum = Identifier.tryParse(minimumRarity.get());
        if (minimum == null) return;

        Vec3d player = mc.player.getLerpedPos(event.tickDelta);
        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof MobEntity mob) || !mob.isAlive() || mob.getType().getSpawnGroup() != SpawnGroup.MONSTER) continue;

            Piece best = select(slot -> ZenithRarity.get(mob.getEquippedStack(slot), minimum));
            if (best == null) continue;

            int color = 0xff000000 | best.rarity.color().getRgb();
            Box box = RenderUtils.drawEntityBox(event, mob, new Color(color).a(50), new Color(color));

            Vec3d center = box.getCenter();
            Vector3d pos = new Vector3d(center.x, box.maxY + 0.2, center.z);
            labels.add(new Label(pos, mob.getEquippedStack(best.slot), color, Math.round(player.distanceTo(center))));
        }
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        for (Label label : labels) drawLabel(event.drawContext, label);
        labels.clear();
    }

    private void drawLabel(DrawContext context, Label label) {
        Vector3d pos = label.pos;
        if (!NametagUtils.to2D(pos, 2)) return;
        int screenWidth = mc.getWindow().getFramebufferWidth();
        if (pos.x < 0 || pos.x > screenWidth || pos.y < 0 || pos.y > mc.getWindow().getFramebufferHeight()) return;

        ItemStack stack = label.stack.copy();
        String name = stack.getName().getString();
        String distance = " · " + label.distance + " m";
        int distanceWidth = mc.textRenderer.getWidth(distance);
        int maxName = Math.min(150, (int) (screenWidth / NametagUtils.scale) - distanceWidth - 30);
        if (mc.textRenderer.getWidth(name) > maxName) name = mc.textRenderer.trimToWidth(name, maxName - mc.textRenderer.getWidth("…")) + "…";

        int nameWidth = mc.textRenderer.getWidth(name);
        int width = 26 + nameWidth + distanceWidth;
        double half = width * NametagUtils.scale / 2;
        pos.x = MathHelper.clamp(pos.x, half, screenWidth - half);
        int x = -width / 2;
        NametagUtils.begin(pos, context);
        context.fill(x, -20, x + width, 0, 0xef07070b);
        context.fill(x, -20, x + 2, 0, label.color);
        RenderUtils.drawItem(context, stack, x + 4, -18, 1, false);
        context.drawTextWithShadow(mc.textRenderer, name, x + 22, -14, 0xffffff);
        context.drawTextWithShadow(mc.textRenderer, distance, x + 22 + nameWidth, -14, 0xdbdbe5);
        NametagUtils.end(context);
    }
}
