/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.text.Text;
import org.junit.jupiter.api.Test;

import java.util.List;

import static net.minecraft.entity.attribute.EntityAttributeModifier.Operation.ADDITION;
import static net.minecraft.entity.attribute.EntityAttributeModifier.Operation.MULTIPLY_TOTAL;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LuckMarkerTest {
    // The Luck Marker examples use the values returned by Tierify 1.2.0 and Zenith Renewed 2.0.2, not tooltip text.
    @Test
    void addsFortunateAndSplendorOncePerModifier() {
        var gem = new EntityAttributeModifier("Splendor", 2.75, ADDITION);
        var affix = new EntityAttributeModifier("Fortunate", 1, ADDITION);
        var duplicate = new EntityAttributeModifier(gem.getId(), gem.getName(), gem.getValue(), gem.getOperation());

        assertEquals(List.of("3.75"), labels(gem, affix, duplicate));
    }

    @Test
    void separatesRoyaltyFromPointsAndPreservesItsDecimal() {
        var rare = new EntityAttributeModifier("Royalty", 0.05f, MULTIPLY_TOTAL);
        var epic = new EntityAttributeModifier("Royalty", 0.075f, MULTIPLY_TOTAL);
        var affix = new EntityAttributeModifier("Fortunate", 1, ADDITION);

        assertEquals(List.of("1", "5%"), labels(rare, affix));
        assertEquals(List.of("7.5%"), labels(epic));
    }

    @Test
    void keepsTheSignOfTheOriginalTierifyRod() {
        assertEquals(List.of("-3"), labels(new EntityAttributeModifier("tiered:common_fishing_1", -3, ADDITION)));
    }

    @Test
    void hidesMissingOrCancelledLuck() {
        assertEquals(List.of(), labels());
        assertEquals(List.of(), labels(
            new EntityAttributeModifier("tiered:common_fishing_1", -3, ADDITION),
            new EntityAttributeModifier("tiered:mythic_fishing_1", 3, ADDITION)
        ));
    }

    @Test
    void reservesTheCornerOnlyWhenDrawingARarity() {
        assertEquals(new LuckMarker.Layout(16, 0, false), LuckMarker.layout(14, 1, false, false));
        assertEquals(new LuckMarker.Layout(11, 0, false), LuckMarker.layout(11, 1, false, true));
        assertEquals(new LuckMarker.Layout(16, 5, false), LuckMarker.layout(12, 1, false, true));
    }

    @Test
    void separatesPointsAndPercentagesAboveTheCount() {
        assertEquals(new LuckMarker.Layout(16, 0, false), LuckMarker.layout(14, 2, false, false));
        assertEquals(new LuckMarker.Layout(11, 0, true), LuckMarker.layout(14, 2, false, true));
        assertEquals(new LuckMarker.Layout(11, 0, true), LuckMarker.layout(14, 2, true, true));
        assertEquals(new LuckMarker.Layout(16, 0, false), LuckMarker.layout(24, 2, true, false));
        assertEquals(new LuckMarker.Layout(11, 0, false), LuckMarker.layout(14, 1, true, true));
    }

    private static List<String> labels(EntityAttributeModifier... modifiers) {
        return LuckMarker.labels(List.of(modifiers)).stream().map(Text::getString).toList();
    }
}
