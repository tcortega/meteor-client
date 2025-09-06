/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world;

import net.minecraft.client.MinecraftClient;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.EnchantmentTags;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.Optional;

public record BookOffer(String id, int level, int price) implements Comparable<BookOffer> {

    public static BookOffer create(Enchantment enchantment) {
        MinecraftClient mc = MinecraftClient.getInstance();
        DynamicRegistryManager drm = mc.world.getRegistryManager();
        Registry<Enchantment> registry = drm.getOrThrow(RegistryKeys.ENCHANTMENT);
        Identifier id = registry.getId(enchantment);
        return new BookOffer("" + id, enchantment.getMaxLevel(), 64);
    }

    public Optional<? extends RegistryEntry<Enchantment>> getEnchantmentEntry() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null) return Optional.empty();

        DynamicRegistryManager drm = mc.world.getRegistryManager();
        Registry<Enchantment> registry = drm.getOrThrow(RegistryKeys.ENCHANTMENT);
        return registry.getEntry(Identifier.of(id));
    }

    public Enchantment getEnchantment() {
        return getEnchantmentEntry().map(RegistryEntry::value).orElse(null);
    }

    public String getEnchantmentName() {
        Enchantment enchantment = getEnchantment();
        if (enchantment == null) return id;

        Text description = enchantment.description();
        return description.getString();
    }

    public String getEnchantmentNameWithLevel() {
        Enchantment enchantment = getEnchantment();
        if (enchantment == null) return id + " " + level;

        String name = enchantment.description().getString();

        if (enchantment.getMaxLevel() > 1) {
            name += " " + getRomanNumeral(level);
        }

        return name;
    }

    private String getRomanNumeral(int number) {
        return switch (number) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            case 6 -> "VI";
            case 7 -> "VII";
            case 8 -> "VIII";
            case 9 -> "IX";
            case 10 -> "X";
            default -> String.valueOf(number);
        };
    }

    public String getFormattedPrice() {
        return price + " emerald" + (price == 1 ? "" : "s");
    }

    /**
     * Fully validates the book offer using the dynamic enchantment registry.
     * Will return false if called while the user is not in a world or server.
     */
    public boolean isFullyValid() {
        return isMostlyValid() && getEnchantmentEntry()
            .map(entry -> entry.isIn(EnchantmentTags.TRADEABLE)
                && level <= entry.value().getMaxLevel())
            .orElse(false);
    }

    /**
     * Tries to validate the book offer without using dynamic registries, which
     * aren't loaded until the user enters a world or server.
     */
    public boolean isMostlyValid() {
        return Identifier.tryParse(id) != null && level >= 1 && price >= 1 && price <= 64;
    }

    public boolean matches(String enchantId, int enchantLevel, int emeraldPrice) {
        return id.equals(enchantId) && level == enchantLevel && emeraldPrice <= price;
    }

    @Override
    public int compareTo(BookOffer other) {
        int idCompare = id.compareTo(other.id);
        if (idCompare != 0) return idCompare;

        return Integer.compare(level, other.level);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (obj == null || getClass() != obj.getClass()) return false;

        BookOffer other = (BookOffer) obj;
        return id.equals(other.id) && level == other.level;
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, level);
    }

    @Override
    public @NotNull String toString() {
        return getEnchantmentNameWithLevel() + " (" + getFormattedPrice() + ")";
    }
}
