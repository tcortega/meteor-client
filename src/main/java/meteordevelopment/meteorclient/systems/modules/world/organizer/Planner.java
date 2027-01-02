/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world.organizer;

import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.Slot;

import java.util.*;
import java.util.function.Function;

/**
 * Decides which storage holds what. It only reads the slots it is given.
 */
class Planner {
    static class Storage {
        /** Storage slots as last received from the server. */
        List<Slot> slots = List.of();
        /** Destination key, or null while it has none. */
        String key;
        int ordinal;
        /** True when the key was chosen now and still needs its sign. */
        boolean fresh;
        double distance;
    }

    private final Function<ItemStack, List<String>> keys;

    Planner(Function<ItemStack, List<String>> keys) {
        this.keys = keys;
    }

    boolean accepts(Storage storage, ItemStack stack) {
        return storage.key != null && keys.apply(stack).contains(storage.key);
    }

    /** Destinations for a stack: the exact item first, then by ordinal and distance. */
    <T extends Storage> List<T> destinations(List<T> storages, ItemStack stack) {
        List<String> wanted = keys.apply(stack);
        return storages.stream()
            .filter(storage -> storage.key != null && wanted.contains(storage.key))
            .sorted(Comparator.<T>comparingInt(storage -> wanted.indexOf(storage.key))
                .thenComparingInt(storage -> storage.ordinal)
                .thenComparingDouble(storage -> storage.distance))
            .toList();
    }

    /** How many items of this stack fit, using partial stacks, free slots and the real slot limits. */
    static int room(List<Slot> slots, ItemStack stack) {
        int room = 0;
        for (Slot slot : slots) {
            if (!slot.canInsert(stack)) continue;
            ItemStack there = slot.getStack();
            if (there.isEmpty()) room += slot.getMaxItemCount(stack);
            else if (ItemStack.canCombine(there, stack)) room += Math.max(0, slot.getMaxItemCount(stack) - there.getCount());
        }
        return room;
    }

    /**
     * Gives keys to unmarked storages. Marked ones are never changed.
     *
     * @param personal stacks the player allowed to be stored
     */
    void assign(List<? extends Storage> storages, List<ItemStack> personal) {
        assignByContents(storages, personal);

        while (true) {
            Map<String, Integer> leftovers = leftovers(storages, personal);
            Storage empty = storages.stream()
                .filter(storage -> storage.key == null && storage.slots.stream().noneMatch(Slot::hasStack))
                .min(Comparator.comparingDouble(storage -> storage.distance))
                .orElse(null);
            if (empty == null || leftovers.isEmpty()) return;

            String key = leftovers.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .findFirst().orElseThrow().getKey();
            give(storages, empty, key);
        }
    }

    private void assignByContents(List<? extends Storage> storages, List<ItemStack> personal) {
        record Candidate(Storage storage, String key, int weight) {}
        List<Candidate> candidates = new ArrayList<>();

        for (Storage storage : storages) {
            if (storage.key != null) continue;
            List<ItemStack> stacks = storage.slots.stream().map(Slot::getStack).filter(stack -> !stack.isEmpty()).toList();
            if (stacks.isEmpty()) continue;

            boolean single = stacks.stream().map(ItemStack::getItem).distinct().count() == 1;
            Map<String, Integer> weights = new TreeMap<>();
            for (ItemStack stack : stacks) {
                List<String> wanted = keys.apply(stack);
                weights.merge(single ? wanted.get(0) : wanted.get(wanted.size() - 1), 1, Integer::sum);
            }
            weights.forEach((key, weight) -> candidates.add(new Candidate(storage, key, weight)));
        }

        candidates.sort(Comparator.<Candidate, Boolean>comparing(candidate -> !candidate.key.equals(Labels.Category.GEMS.key()))
            .thenComparing(candidate -> -candidate.weight)
            .thenComparingDouble(candidate -> candidate.storage.distance)
            .thenComparing(candidate -> candidate.key));

        for (Candidate candidate : candidates) {
            if (candidate.storage.key != null) continue;

            // A key whose stacks all have somewhere to go already does not need a second storage.
            boolean needed = candidate.storage.slots.stream().map(Slot::getStack)
                .anyMatch(stack -> !stack.isEmpty() && keys.apply(stack).contains(candidate.key) && destinations(storages, stack).isEmpty());
            if (needed) give(storages, candidate.storage, candidate.key);
        }
    }

    private void give(List<? extends Storage> storages, Storage storage, String key) {
        storage.ordinal = 1 + storages.stream().filter(other -> key.equals(other.key)).mapToInt(other -> other.ordinal).max().orElse(0);
        storage.key = key;
        storage.fresh = true;
    }

    /** Stacks per key that the current destinations could not take, simulating every pending move. */
    private Map<String, Integer> leftovers(List<? extends Storage> storages, List<ItemStack> personal) {
        Map<Storage, List<ItemStack>> simulated = new IdentityHashMap<>();
        List<ItemStack> pending = new ArrayList<>();

        for (Storage storage : storages) {
            List<ItemStack> kept = new ArrayList<>();
            for (Slot slot : storage.slots) {
                ItemStack stack = slot.getStack();
                boolean stays = accepts(storage, stack);
                kept.add(stays ? stack.copy() : ItemStack.EMPTY);
                if (!stays && !stack.isEmpty()) pending.add(stack);
            }
            simulated.put(storage, kept);
        }
        pending.addAll(personal);

        Map<String, Integer> leftovers = new HashMap<>();
        for (ItemStack stack : pending) {
            int left = stack.getCount();
            for (Storage storage : destinations(storages, stack)) {
                List<ItemStack> contents = simulated.get(storage);
                for (int pass = 0; pass < 2 && left > 0; pass++) {
                    for (int i = 0; i < contents.size() && left > 0; i++) {
                        Slot slot = storage.slots.get(i);
                        ItemStack there = contents.get(i);
                        boolean fits = pass == 0 ? !there.isEmpty() && ItemStack.canCombine(there, stack) : there.isEmpty();
                        if (!fits || !slot.canInsert(stack)) continue;

                        int moved = Math.min(left, slot.getMaxItemCount(stack) - there.getCount());
                        if (moved <= 0) continue;
                        contents.set(i, stack.copyWithCount(there.getCount() + moved));
                        left -= moved;
                    }
                }
            }
            if (left > 0) {
                List<String> wanted = keys.apply(stack);
                leftovers.merge(wanted.get(wanted.size() - 1), 1, Integer::sum);
            }
        }
        return leftovers;
    }
}
