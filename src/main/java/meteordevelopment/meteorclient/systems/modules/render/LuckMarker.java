/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.misc.MeteorIdentifier;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.Texts;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

public class LuckMarker extends Module {
    private static final Style FONT = Style.EMPTY.withFont(new MeteorIdentifier("luck"));
    private static final Text GAP = Text.literal(" ").setStyle(FONT);

    public LuckMarker() {
        super(Categories.Render, "luck-marker", "Shows luck points and percentages on item icons.");
    }

    public static void draw(DrawContext context, TextRenderer renderer, ItemStack stack, int x, int y, boolean hasCount) {
        // A fishing rod can supply the same bonus in either hand, with a different UUID for each.
        var modifiers = stack.getAttributeModifiers(LivingEntity.getPreferredEquipmentSlot(stack));
        List<Text> labels = labels(modifiers.get(EntityAttributes.GENERIC_LUCK));
        if (labels.isEmpty()) return;

        Text line = Texts.join(labels, GAP);
        if (!hasCount && labels.size() == 2 && renderer.getWidth(line) > 16) {
            drawLine(context, renderer, labels.get(0), x, y);
            drawLine(context, renderer, labels.get(1), x, y + 6);
        } else {
            drawLine(context, renderer, line, x, y);
        }
    }

    static List<Text> labels(Collection<EntityAttributeModifier> modifiers) {
        if (modifiers.isEmpty()) return List.of();

        List<Text> labels = new ArrayList<>(2);
        BigDecimal points = BigDecimal.ZERO;
        // EntityAttributeModifier equality is by UUID. Equal amounts from different sources still stack.
        for (EntityAttributeModifier modifier : new LinkedHashSet<>(modifiers)) {
            double value = modifier.getValue();
            if (value == 0 || !Double.isFinite(value)) continue;

            // Zenith widens floats to doubles, e.g. Royalty's 0.075 becomes 0.07500000298023224.
            BigDecimal amount = (float) value == value ? new BigDecimal(Float.toString((float) value)) : BigDecimal.valueOf(value);
            if (modifier.getOperation() == EntityAttributeModifier.Operation.ADDITION) points = points.add(amount);
            else labels.add(label(amount.movePointRight(2), true));
        }
        if (points.signum() != 0) labels.add(0, label(points, false));
        return labels;
    }

    private static Text label(BigDecimal amount, boolean percent) {
        int color = amount.signum() < 0 ? 0xFF8181 : percent ? 0x85E7FF : 0x99FF75;
        return Text.literal(amount.stripTrailingZeros().toPlainString() + (percent ? "%" : "")).setStyle(FONT.withColor(color));
    }

    private static void drawLine(DrawContext context, TextRenderer renderer, Text line, int x, int y) {
        int width = renderer.getWidth(line);
        MatrixStack matrices = context.getMatrices();
        matrices.push();
        matrices.translate(x, y, 200);
        if (width > 16) matrices.scale(16f / width, 1, 1);
        context.fill(0, 0, width, 6, 0xFF10111B);
        // Minecraft aligns bitmap fonts to a seven pixel baseline. The marker's glyphs are five pixels tall.
        context.drawText(renderer, line, 0, -2, 0xFFFFFF, false);
        matrices.pop();
    }
}
