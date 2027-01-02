/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world.organizer;

import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.Slot;

import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;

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

    private final Predicate<String> nameable;

    /**
     * @param keys     the destinations that accept a stack, best first
     * @param nameable whether a sign can name a destination; no other is ever chosen
     */
    Planner(Function<ItemStack, List<String>> keys, Predicate<String> nameable) {
        this.keys = keys;
        this.nameable = nameable;
    }

    private List<String> choices(ItemStack stack) {
        return keys.apply(stack).stream().filter(nameable).toList();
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

        while (give(storages, leftovers(storages, personal))) {}
    }

    /** Gives the key with most stacks left over to the nearest empty storage that takes one of them. */
    private boolean give(List<? extends Storage> storages, Map<String, List<ItemStack>> leftovers) {
        List<? extends Storage> empty = storages.stream()
            .filter(storage -> storage.key == null && storage.slots.stream().noneMatch(Slot::hasStack))
            .sorted(Comparator.comparingDouble(storage -> storage.distance))
            .toList();
        List<String> order = leftovers.keySet().stream()
            .sorted(Comparator.<String>comparingInt(key -> -leftovers.get(key).size()).thenComparing(key -> key))
            .toList();

        for (String key : order) {
            for (Storage storage : empty) {
                if (leftovers.get(key).stream().anyMatch(stack -> room(storage.slots, stack) > 0)) {
                    give(storages, storage, key);
                    return true;
                }
            }
        }
        return false;
    }

    /** An unmarked storage with contents is named after them. */
    private void assignByContents(List<? extends Storage> storages, List<ItemStack> personal) {
        record Candidate(Storage storage, String key, int weight) {}
        List<Candidate> candidates = new ArrayList<>();

        for (Storage storage : storages) {
            if (storage.key != null) continue;
            List<ItemStack> stacks = storage.slots.stream().map(Slot::getStack).filter(stack -> !stack.isEmpty()).toList();

            boolean single = stacks.stream().map(ItemStack::getItem).distinct().count() == 1;
            Map<String, Integer> weights = new TreeMap<>();
            for (ItemStack stack : stacks) {
                List<String> wanted = choices(stack);
                if (!wanted.isEmpty()) weights.merge(single ? wanted.get(0) : wanted.get(wanted.size() - 1), 1, Integer::sum);
            }
            weights.forEach((key, weight) -> candidates.add(new Candidate(storage, key, weight)));
        }

        candidates.sort(Comparator.<Candidate, Boolean>comparing(candidate -> !candidate.key.equals(Labels.Category.GEMS.key()))
            .thenComparing(candidate -> -candidate.weight)
            .thenComparingDouble(candidate -> candidate.storage.distance)
            .thenComparing(candidate -> candidate.key));

        for (Candidate candidate : candidates) {
            if (candidate.storage.key != null) continue;

            // A key whose stacks all fit elsewhere, after everything else that is pending, needs no second storage.
            List<ItemStack> own = candidate.storage.slots.stream().map(Slot::getStack)
                .filter(stack -> !stack.isEmpty() && choices(stack).contains(candidate.key))
                .toList();
            List<ItemStack> demand = new ArrayList<>(personal);
            demand.addAll(own);
            boolean needed = leftovers(storages, demand).values().stream()
                .anyMatch(left -> left.stream().anyMatch(stack -> own.stream().anyMatch(mine -> mine == stack)));
            if (needed) give(storages, candidate.storage, candidate.key);
        }
    }

    private void give(List<? extends Storage> storages, Storage storage, String key) {
        storage.ordinal = 1 + storages.stream().filter(other -> key.equals(other.key)).mapToInt(other -> other.ordinal).max().orElse(0);
        storage.key = key;
        storage.fresh = true;
    }

    /**
     * Stacks per key that the current destinations could not take, simulating every pending move.
     * A slot is only counted free once its whole stack has somewhere to go.
     */
    private Map<String, List<ItemStack>> leftovers(List<? extends Storage> storages, List<ItemStack> personal) {
        // A class, not a record: two equal stacks are two moves.
        class Pending {
            final ItemStack stack;
            final Storage from;
            final int slot;

            Pending(ItemStack stack, Storage from, int slot) {
                this.stack = stack;
                this.from = from;
                this.slot = slot;
            }
        }
        Map<Storage, List<ItemStack>> simulated = new IdentityHashMap<>();
        List<Pending> pending = new ArrayList<>();

        for (Storage storage : storages) {
            simulated.put(storage, new ArrayList<>(storage.slots.stream().map(slot -> slot.getStack().copy()).toList()));
            if (storage.key == null) continue;
            for (int i = 0; i < storage.slots.size(); i++) {
                ItemStack stack = storage.slots.get(i).getStack();
                if (!stack.isEmpty() && !accepts(storage, stack)) pending.add(new Pending(stack, storage, i));
            }
        }
        personal.forEach(stack -> pending.add(new Pending(stack, null, 0)));

        // A move that had no room is tried again once others have freed some.
        Map<Pending, Integer> left = new LinkedHashMap<>();
        pending.forEach(move -> left.put(move, move.stack.getCount()));

        boolean progress = true;
        while (progress) {
            progress = false;
            for (Iterator<Map.Entry<Pending, Integer>> iterator = left.entrySet().iterator(); iterator.hasNext();) {
                Map.Entry<Pending, Integer> entry = iterator.next();
                Pending move = entry.getKey();
                int remaining = place(storages, simulated, move.stack, entry.getValue());
                if (remaining < entry.getValue()) progress = true;
                entry.setValue(remaining);
                if (remaining > 0) continue;

                if (move.from != null) simulated.get(move.from).set(move.slot, ItemStack.EMPTY);
                iterator.remove();
            }
        }

        Map<String, List<ItemStack>> leftovers = new HashMap<>();
        for (Pending move : left.keySet()) {
            List<String> wanted = choices(move.stack);
            if (!wanted.isEmpty()) leftovers.computeIfAbsent(wanted.get(wanted.size() - 1), key -> new ArrayList<>()).add(move.stack);
        }
        return leftovers;
    }

    /** Puts up to {@code left} items of a stack into the simulated destinations. Returns how many had no room. */
    private int place(List<? extends Storage> storages, Map<Storage, List<ItemStack>> simulated, ItemStack stack, int left) {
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
        return left;
    }
}
