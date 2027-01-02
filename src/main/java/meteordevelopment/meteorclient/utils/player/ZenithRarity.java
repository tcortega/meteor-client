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
    private static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("zenith");

    private ZenithRarity() {}

    /** The live Zenith color for rare or better stacks, or null if the stack does not qualify. */
    public static @Nullable TextColor getColor(ItemStack stack) {
        return PRESENT && !stack.isEmpty() ? Zenith.getColor(stack) : null;
    }

    private static class Zenith {
        private static final Identifier RARE = new Identifier("zenith", "rare");

        static @Nullable TextColor getColor(ItemStack stack) {
            if (!Apotheosis.enableAdventure) return null;
            LootRarity rare = RarityRegistry.INSTANCE.getValue(RARE);
            if (rare == null) return null;

            LootRarity rarity = getRarity(stack);
            return rarity != null && rarity.isAtLeast(rare) ? rarity.getColor() : null;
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
