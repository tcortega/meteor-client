/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world;

import net.minecraft.enchantment.Enchantment;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.text.Text;

import java.util.Objects;

public class EnchantmentEntry {
    public final RegistryEntry<Enchantment> enchantment;
    public final int level;
    public int maxPrice;

    public EnchantmentEntry(RegistryEntry<Enchantment> enchantment, int level, int maxPrice) {
        this.enchantment = enchantment;
        this.level = level;
        this.maxPrice = maxPrice;
    }

    public String getId() {
        return enchantment.getIdAsString();
    }

    public String getDisplayName() {
        // Simplified display name - just use the enchantment ID + level
        String id = getId();
        String name = id.contains(":") ? id.substring(id.lastIndexOf(":") + 1) : id;
        return name.replace("_", " ") + " " + level;
    }

    public boolean matches(String id, int lvl, int price) {
        return getId().equals(id) && level == lvl && price <= maxPrice;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EnchantmentEntry entry)) return false;
        return level == entry.level && enchantment.equals(entry.enchantment);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enchantment, level);
    }

    @Override
    public String toString() {
        return getDisplayName() + " (max: " + maxPrice + " emeralds)";
    }
}