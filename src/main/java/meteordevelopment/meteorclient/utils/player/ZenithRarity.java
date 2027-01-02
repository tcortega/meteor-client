/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import dev.shadowsoffire.apotheosis.Apotheosis;
import dev.shadowsoffire.apotheosis.adventure.affix.AffixHelper;
import dev.shadowsoffire.apotheosis.adventure.loot.LootRarity;
import dev.shadowsoffire.apotheosis.adventure.loot.RarityRegistry;
import dev.shadowsoffire.apotheosis.adventure.socket.gem.GemInstance;
import dev.shadowsoffire.apotheosis.adventure.socket.gem.GemItem;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.TextColor;
import net.minecraft.util.Identifier;
import org.jetbrains.annotations.Nullable;

public final class ZenithRarity {
    public static final Identifier RARE = new Identifier("zenith", "rare");
    private static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("zenith");

    private ZenithRarity() {}

    public record Match(int order, TextColor color) {}

    public static String[] ids() {
        String[] ids = PRESENT ? Zenith.ids() : null;
        return ids == null || ids.length == 0 ? new String[] { RARE.toString() } : ids;
    }

    /** The live Zenith color for rare or better stacks, or null if the stack does not qualify. */
    public static @Nullable TextColor getColor(ItemStack stack) {
        Match match = get(stack, RARE);
        return match == null ? null : match.color();
    }

    public static @Nullable Match get(ItemStack stack, Identifier minimum) {
        return PRESENT && !stack.isEmpty() ? Zenith.get(stack, minimum) : null;
    }

    private static class Zenith {
        static @Nullable String[] ids() {
            if (!Apotheosis.enableAdventure) return null;
            return RarityRegistry.INSTANCE.getValues().stream().sorted()
                .map(rarity -> RarityRegistry.INSTANCE.getKey(rarity).toString()).toArray(String[]::new);
        }

        static @Nullable Match get(ItemStack stack, Identifier minimum) {
            if (!Apotheosis.enableAdventure) return null;
            LootRarity threshold = RarityRegistry.INSTANCE.getValue(minimum);
            if (threshold == null) return null;

            LootRarity rarity = getRarity(stack);
            if (rarity == null || !rarity.isAtLeast(threshold)) return null;
            return new Match(rarity.ordinal(), rarity.getColor());
        }

        private static @Nullable LootRarity getRarity(ItemStack stack) {
            NbtCompound data = stack.getSubNbt(AffixHelper.AFFIX_DATA);
            if (data == null || !data.contains(AffixHelper.RARITY)) {
                return RarityRegistry.getMaterialRarity(stack.getItem()).getOptional().orElse(null);
            }

            // GemInstance calls AffixHelper.getRarity, which can delete a malformed ID from the stack.
            String id = data.getString(AffixHelper.RARITY);
            if (id.isEmpty() || !Identifier.isValid(id)) return null;
            LootRarity rarity = RarityRegistry.INSTANCE.getValue(RarityRegistry.convertId(id));
            if (rarity == null || !(stack.getItem() instanceof GemItem)) return rarity;

            GemInstance gem = GemInstance.unsocketed(stack);
            return gem.isValidUnsocketed() ? gem.rarity().get() : null;
        }
    }
}
