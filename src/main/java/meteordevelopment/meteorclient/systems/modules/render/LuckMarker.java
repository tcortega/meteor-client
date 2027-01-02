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
    static final int BACKGROUND = 0xFF10111B;
    private static final Style FONT = Style.EMPTY.withFont(new MeteorIdentifier("luck"));
    private static final MeteorIdentifier COMPACT_FONT = new MeteorIdentifier("luck_compact");
    private static final Text GAP = Text.literal(" ").setStyle(FONT);

    public LuckMarker() {
        super(Categories.Render, "luck-marker", "Shows luck points and percentages on item icons.");
    }

    public static void draw(DrawContext context, TextRenderer renderer, ItemStack stack, int x, int y, boolean hasCount, boolean hasRarity) {
        // A fishing rod can supply the same bonus in either hand, with a different UUID for each.
        var modifiers = stack.getAttributeModifiers(LivingEntity.getPreferredEquipmentSlot(stack));
        List<Text> labels = labels(modifiers.get(EntityAttributes.GENERIC_LUCK));
        if (labels.isEmpty()) return;

        Text line = Texts.join(labels, GAP);
        Layout layout = layout(renderer.getWidth(line), labels.size(), hasCount, hasRarity);
        if (layout.split) {
            // The count begins at y=9. Two four-pixel lines leave one pixel between them.
            int secondY = hasCount ? 5 : 6;
            drawLine(context, renderer, labels.get(0), x, y, layout.width, secondY);
            drawLine(context, renderer, labels.get(1), x, y + secondY, 16, hasCount ? 4 : 6);
        } else {
            drawLine(context, renderer, line, x, y + layout.y, layout.width, 6);
        }
    }

    record Layout(int width, int y, boolean split) {}

    static Layout layout(int width, int labels, boolean hasCount, boolean hasRarity) {
        int available = hasRarity ? 11 : 16;
        if (width > available) {
            if (labels == 2 && (!hasCount || hasRarity)) return new Layout(available, 0, true);
            if (hasRarity && !hasCount) return new Layout(16, 5, false);
        }
        return new Layout(available, 0, false);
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

    private static void drawLine(DrawContext context, TextRenderer renderer, Text line, int x, int y, int maxWidth, int height) {
        boolean compact = height < 6;
        if (compact) line = line.copy().setStyle(line.getStyle().withFont(COMPACT_FONT));

        int width = renderer.getWidth(line);
        MatrixStack matrices = context.getMatrices();
        matrices.push();
        matrices.translate(x, y, 200);
        if (width > maxWidth) matrices.scale((float) maxWidth / width, 1, 1);
        context.fill(0, 0, width, height, BACKGROUND);
        // Minecraft aligns bitmap fonts to a seven pixel baseline.
        context.drawText(renderer, line, 0, compact ? -3 : -2, 0xFFFFFF, false);
        matrices.pop();
    }
}
