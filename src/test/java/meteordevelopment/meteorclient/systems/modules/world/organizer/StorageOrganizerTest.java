/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world.organizer;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.screen.slot.Slot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class StorageOrganizerTest {
    private static Labels labels;
    private static Function<ItemStack, Labels.Category> categories;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
        labels = new Labels(Map.of(
            "minecraft:stone", "Pedra",
            "minecraft:iron_ore", "Minério de ferro",
            "minecraft:red_bed", "Cama",
            "minecraft:blue_bed", "Cama"
        ));
        // Item tags only exist once a server sends them.
        categories = stack -> stack.isOf(Items.IRON_ORE) || stack.isOf(Items.COPPER_ORE) ? Labels.Category.ORES
            : stack.isOf(Items.EMERALD) ? Labels.Category.GEMS
            : Labels.category(stack);
    }

    private static Planner.Storage storage(double distance, ItemStack... stacks) {
        SimpleInventory inventory = new SimpleInventory(3);
        for (int i = 0; i < stacks.length; i++) inventory.setStack(i, stacks[i]);

        Planner.Storage storage = new Planner.Storage();
        storage.distance = distance;
        storage.slots = new ArrayList<>();
        for (int i = 0; i < 3; i++) storage.slots.add(new Slot(inventory, i, 0, 0));
        return storage;
    }

    private static ItemStack of(Item item, int count) {
        return new ItemStack(item, count);
    }

    private static Planner planner() {
        return new Planner(stack -> Labels.keys(stack, categories), key -> true);
    }

    @Test
    void readsBackTheSignItWrites() {
        String[] lines = labels.lines("cat:GEMS", 2, text -> text.length() * 10);
        assertArrayEquals(new String[] {"Gemas do", "Zenith", "", "[Meteor] T2"}, lines);
        assertEquals(new Labels.Sign("cat:GEMS", 2), labels.read(List.of(lines)));
        assertEquals(new Labels.Sign("item:minecraft:stone", 0), labels.read(List.of("", "pedra", "", "")));

        assertEquals(Labels.IGNORE, labels.read(List.of("meu baú", "[IGNORAR]", "", "")).key());
        assertEquals(Labels.UNKNOWN, labels.read(List.of("coisas do João", "", "", "")).key());
        assertEquals(Labels.UNKNOWN, labels.read(List.of("Pedra", "", "", "[Meteor] T1")).key());
        // Two items share this name, so it points to neither.
        assertEquals(Labels.UNKNOWN, labels.read(List.of("Cama", "", "", "")).key());
        assertNull(labels.read(List.of("", "", "", "")));
    }

    @Test
    void leavesConflictingOrVagueMarksAlone() {
        Labels.Sign ores = new Labels.Sign("cat:ORES", 0);
        assertNull(labels.combine(List.of(), List.of(), categories));
        assertEquals("item:minecraft:stone", labels.combine(List.of(), List.of(of(Items.STONE, 1)), categories).key());
        assertEquals("cat:ORES", labels.combine(List.of(ores), List.of(of(Items.IRON_ORE, 1)), categories).key());
        assertEquals(Labels.UNKNOWN, labels.combine(List.of(ores), List.of(of(Items.STONE, 1)), categories).key());
        assertEquals(Labels.UNKNOWN, labels.combine(List.of(ores, new Labels.Sign("cat:FOOD", 0)), List.of(), categories).key());
        assertEquals(Labels.UNKNOWN, labels.combine(List.of(), List.of(ItemStack.EMPTY), categories).key());
    }

    @Test
    void countsPartialStacksAndSmallStackLimits() {
        Planner.Storage full = storage(1, of(Items.STONE, 54), of(Items.DIRT, 64), of(Items.DIRT, 64));
        assertEquals(10, Planner.room(full.slots, of(Items.STONE, 10)));
        assertEquals(16, Planner.room(storage(1, of(Items.DIRT, 1), of(Items.DIRT, 1)).slots, of(Items.ENDER_PEARL, 1)));

        ItemStack named = of(Items.STONE, 1);
        named.getOrCreateNbt().putString("k", "v");
        assertEquals(0, Planner.room(full.slots, named));
    }

    @Test
    void givesGemsAndOresTheirOwnStorageAndKeepsMarks() {
        Planner.Storage a = storage(1, of(Items.IRON_ORE, 48), of(Items.COPPER_ORE, 10), of(Items.EMERALD, 1));
        Planner.Storage b = storage(2, of(Items.EMERALD, 1), of(Items.EMERALD, 1), of(Items.IRON_ORE, 12));
        Planner.Storage c = storage(3, of(Items.STONE, 24));
        Planner.Storage empty = storage(4);
        planner().assign(List.of(a, b, c, empty), List.of(of(Items.STONE, 3)));

        assertEquals("cat:ORES", a.key);
        assertEquals("cat:GEMS", b.key);
        assertEquals("item:minecraft:stone", c.key);
        // Nothing overflows, so the empty storage stays unlabeled.
        assertNull(empty.key);

        Planner.Storage marked = storage(1, of(Items.STONE, 1));
        marked.key = "cat:ORES";
        planner().assign(List.of(marked), List.of());
        assertEquals("cat:ORES", marked.key);
        assertFalse(marked.fresh);
    }

    @Test
    void addsASecondStorageOnlyForWhatDoesNotFit() {
        Planner.Storage first = storage(1, of(Items.IRON_ORE, 64), of(Items.IRON_ORE, 64), of(Items.IRON_ORE, 60));
        first.key = "cat:ORES";
        first.ordinal = 1;
        Planner.Storage spare = storage(2);

        planner().assign(List.of(first, spare), List.of(of(Items.IRON_ORE, 4)));
        assertNull(spare.key);

        planner().assign(List.of(first, spare), List.of(of(Items.IRON_ORE, 5)));
        assertEquals("cat:ORES", spare.key);
        assertEquals(2, spare.ordinal);
    }

    @Test
    void namesOnlyWhatFitsASignAndOnlyStorageThatTakesIt() {
        Planner planner = new Planner(stack -> Labels.keys(stack, categories), key -> !key.startsWith("item:"));
        Planner.Storage ore = storage(1, of(Items.IRON_ORE, 1));
        planner.assign(List.of(ore), List.of());
        assertEquals("cat:ORES", ore.key);

        // The nearer empty storage refuses every item, as a shulker box refuses shulker boxes.
        Planner.Storage refusing = storage(1);
        SimpleInventory closed = new SimpleInventory(3);
        refusing.slots.replaceAll(slot -> new Slot(closed, slot.getIndex(), 0, 0) {
            @Override
            public boolean canInsert(ItemStack stack) {
                return false;
            }
        });
        Planner.Storage spare = storage(2);
        planner.assign(List.of(refusing, spare), List.of(of(Items.IRON_ORE, 1)));
        assertNull(refusing.key);
        assertEquals("cat:ORES", spare.key);
    }

    @Test
    void countsWhatAllPendingStacksNeedBeforeSparingASecondStorage() {
        // Room for one more stone, and a whole stack of it waits unmarked.
        Planner.Storage nearlyFull = storage(1, of(Items.STONE, 64), of(Items.STONE, 64), of(Items.STONE, 63));
        nearlyFull.key = "item:minecraft:stone";
        nearlyFull.ordinal = 1;
        Planner.Storage unmarked = storage(2, of(Items.STONE, 64));
        planner().assign(List.of(nearlyFull, unmarked), List.of());
        assertEquals("item:minecraft:stone", unmarked.key);
    }

    @Test
    void triesAgainOnceAnotherMoveHasFreedRoom() {
        // Stone takes the last food slot and leaves for its own storage, so the bread fits without a new one.
        Planner.Storage source = storage(1, of(Items.BREAD, 64));
        source.key = "cat:ORES";
        Planner.Storage food = storage(2, of(Items.APPLE, 64), of(Items.APPLE, 64), of(Items.STONE, 64));
        food.key = "cat:FOOD";
        Planner.Storage stone = storage(3);
        stone.key = "item:minecraft:stone";
        Planner.Storage spare = storage(4);
        planner().assign(List.of(source, food, stone, spare), List.of());
        assertNull(spare.key);
    }

    @Test
    void readsAirOnlyUpgradeSlotsAsNoUpgrades() {
        assertFalse(ModCompat.hasUpgrades(backpack("minecraft:air")));
        assertTrue(ModCompat.hasUpgrades(backpack("travelersbackpack:tanks_upgrade")));
    }

    private static ItemStack backpack(String upgrade) {
        NbtCompound item = new NbtCompound();
        item.putString("id", upgrade);
        NbtList items = new NbtList();
        items.add(item);
        NbtCompound upgrades = new NbtCompound();
        upgrades.put("Items", items);
        ItemStack stack = of(Items.LEATHER, 1);
        stack.getOrCreateNbt().put("Upgrades", upgrades);
        return stack;
    }
}
