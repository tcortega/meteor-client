/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Turns a set of wanted pieces into hotbar swaps, or into a refusal before anything is sent.
 * Slots are player screen handler ids. An empty slot holds null.
 */
final class TrinketSwapPlan {
    /** Screen handler ids of the first hotbar and main inventory slots. */
    static final int HOTBAR = 36, MAIN = 9;

    interface Inventory<T> {
        T get(int slot);
        /** Ids of the Trinkets slots. */
        List<Integer> worn();
        /** Selected hotbar index. */
        int selected();
        boolean locked(int slot);
        /** False for items that must not be moved at all. */
        boolean movable(T item);
        /** True for a worn piece this module may take off. */
        boolean replaceable(T item);
        boolean canTake(int slot);
        boolean canPut(int slot, T item);
        boolean same(T a, T b);
    }

    /** {@code dest} is -1 when the player has no such slot. */
    record Want<T>(int dest, Predicate<T> matches) {}

    /**
     * One swap of {@code slot} with hotbar index {@code hotbar}, and what both hold afterwards.
     * {@code borrowed} marks a hotbar slot only used on the way, {@code equips} the swap that wears the piece.
     */
    record Step<T>(int want, int slot, int hotbar, T slotAfter, T hotbarAfter, boolean borrowed, boolean equips) {}

    enum Problem { NoSlot, Missing, Ambiguous, Locked, Blocked, NoRoom }

    record Result<T>(List<Step<T>> steps, Problem problem, int want) {}

    static <T> Result<T> plan(Inventory<T> inventory, List<Want<T>> wants) {
        Map<Integer, T> moved = new HashMap<>();
        Set<Integer> done = new HashSet<>();
        List<Step<T>> steps = new ArrayList<>();

        for (Want<T> want : wants) {
            if (want.dest >= 0 && matches(want, inventory.get(want.dest))) done.add(want.dest);
        }

        for (int i = 0; i < wants.size(); i++) {
            Want<T> want = wants.get(i);
            if (done.contains(want.dest) && matches(want, state(inventory, moved, want.dest))) continue;

            Problem problem = move(inventory, moved, done, steps, want, i);
            if (problem != null) return new Result<>(List.of(), problem, i);
            done.add(want.dest);
        }

        return new Result<>(steps, null, -1);
    }

    private static <T> Problem move(Inventory<T> inventory, Map<Integer, T> moved, Set<Integer> done, List<Step<T>> steps, Want<T> want, int index) {
        if (want.dest < 0) return Problem.NoSlot;

        List<Integer> sources = new ArrayList<>();
        for (int slot = HOTBAR; slot < HOTBAR + 9; slot++) sources.add(slot);
        for (int slot = MAIN; slot < HOTBAR; slot++) sources.add(slot);
        sources.addAll(inventory.worn());
        sources.removeIf(slot -> slot == want.dest || done.contains(slot) || !matches(want, state(inventory, moved, slot)));

        if (sources.isEmpty()) return Problem.Missing;

        T piece = state(inventory, moved, sources.get(0));
        for (int slot : sources) {
            if (!inventory.same(piece, state(inventory, moved, slot))) return Problem.Ambiguous;
        }

        sources.removeIf(inventory::locked);
        if (sources.isEmpty() || inventory.locked(want.dest)) return Problem.Locked;

        int source = sources.get(0);
        piece = state(inventory, moved, source);
        T old = state(inventory, moved, want.dest);
        boolean fromWorn = inventory.worn().contains(source);

        if (old != null && !inventory.replaceable(old)) return Problem.Blocked;

        if (source >= HOTBAR && source < HOTBAR + 9) {
            return swap(inventory, moved, steps, index, want.dest, source - HOTBAR, false, true) ? null : Problem.Blocked;
        }

        // A worn piece cannot trade places with an ordinary item, so it needs an empty hotbar slot.
        int temp = -1;
        for (int i = 0; i < 9; i++) {
            if (i == inventory.selected() || inventory.locked(HOTBAR + i)) continue;

            T support = state(inventory, moved, HOTBAR + i);
            if (support == null) {
                temp = i;
                break;
            }
            if (temp == -1 && !fromWorn && inventory.movable(support) && inventory.canPut(source, support)) temp = i;
        }
        if (temp == -1) return Problem.NoRoom;

        if (!swap(inventory, moved, steps, index, source, temp, true, false)
            || !swap(inventory, moved, steps, index, want.dest, temp, true, true)) return Problem.Blocked;
        // Puts the borrowed item back and the removed piece where the new one was.
        if (!fromWorn && (state(inventory, moved, source) != null || state(inventory, moved, HOTBAR + temp) != null)
            && !swap(inventory, moved, steps, index, source, temp, true, false)) return Problem.Blocked;
        return null;
    }

    /** Whether the server would take this swap and neither item is one that must stay put. */
    static <T> boolean swappable(Inventory<T> inventory, int slot, T inSlot, int hotbar, T inHotbar) {
        int other = HOTBAR + hotbar;

        return !inventory.locked(slot) && !inventory.locked(other)
            && canLeave(inventory, slot, inSlot) && canLeave(inventory, other, inHotbar)
            && canEnter(inventory, slot, inHotbar) && canEnter(inventory, other, inSlot);
    }

    private static <T> boolean canLeave(Inventory<T> inventory, int slot, T item) {
        return item == null || (inventory.movable(item) && inventory.canTake(slot));
    }

    private static <T> boolean canEnter(Inventory<T> inventory, int slot, T item) {
        return item == null || inventory.canPut(slot, item);
    }

    private static <T> boolean swap(Inventory<T> inventory, Map<Integer, T> moved, List<Step<T>> steps, int want, int slot, int hotbar, boolean borrowed, boolean equips) {
        T inSlot = state(inventory, moved, slot);
        T inHotbar = state(inventory, moved, HOTBAR + hotbar);
        if (!swappable(inventory, slot, inSlot, hotbar, inHotbar)) return false;

        moved.put(slot, inHotbar);
        moved.put(HOTBAR + hotbar, inSlot);
        steps.add(new Step<>(want, slot, hotbar, inHotbar, inSlot, borrowed, equips));
        return true;
    }

    private static <T> T state(Inventory<T> inventory, Map<Integer, T> moved, int slot) {
        return moved.containsKey(slot) ? moved.get(slot) : inventory.get(slot);
    }

    private static <T> boolean matches(Want<T> want, T item) {
        return item != null && want.matches.test(item);
    }
}
