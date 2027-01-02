/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import meteordevelopment.meteorclient.systems.modules.player.TrinketSwapPlan.Problem;
import meteordevelopment.meteorclient.systems.modules.player.TrinketSwapPlan.Result;
import meteordevelopment.meteorclient.systems.modules.player.TrinketSwapPlan.Step;
import meteordevelopment.meteorclient.systems.modules.player.TrinketSwapPlan.Want;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrinketSwapPlanTest {
    private static final int GLOVE = 52, OFFHAND_GLOVE = 51;

    private final String[] slots = new String[53];

    @Test
    void borrowsAnOccupiedHotbarSlotAndPutsItsItemBack() {
        fillHotbar("food");
        slots[GLOVE] = "claws";
        slots[10] = "hook";

        Result<String> result = plan(want(GLOVE, "hook"));

        assertEquals(List.of(
            new Step<>(0, 10, 1, "food", "hook", true, false),
            new Step<>(0, GLOVE, 1, "hook", "claws", true, true),
            new Step<>(0, 10, 1, "claws", "food", true, false)
        ), result.steps());
    }

    @Test
    void sendsNothingWhenALaterPieceIsMissing() {
        slots[10] = "claws";

        Result<String> result = plan(want(GLOVE, "claws"), want(OFFHAND_GLOVE, "heater"));

        assertEquals(Problem.Missing, result.problem());
        assertEquals(1, result.want());
        assertEquals(List.of(), result.steps());
    }

    @Test
    void refusesToPickBetweenDifferentCopies() {
        slots[10] = "hook:named";
        slots[11] = "hook:plain";

        assertEquals(Problem.Ambiguous, plan(want(GLOVE, "hook")).problem());
    }

    @Test
    void needsAnEmptyHotbarSlotToMoveAWornPiece() {
        fillHotbar("food");
        slots[OFFHAND_GLOVE] = "claws";

        assertEquals(Problem.NoRoom, plan(want(GLOVE, "claws")).problem());
    }

    private void fillHotbar(String item) {
        for (int i = 0; i < 9; i++) slots[TrinketSwapPlan.HOTBAR + i] = item;
    }

    private static Want<String> want(int dest, String item) {
        return new Want<>(dest, stack -> stack.startsWith(item));
    }

    @SafeVarargs
    private Result<String> plan(Want<String>... wants) {
        return TrinketSwapPlan.plan(new TrinketSwapPlan.Inventory<>() {
            public String get(int slot) { return slots[slot]; }
            public List<Integer> worn() { return new ArrayList<>(List.of(OFFHAND_GLOVE, GLOVE)); }
            public int selected() { return 0; }
            public boolean locked(int slot) { return false; }
            public boolean movable(String item) { return true; }
            public boolean replaceable(String item) { return true; }
            public boolean canTake(int slot) { return true; }
            public boolean canPut(int slot, String item) { return true; }
            public boolean same(String a, String b) { return a.equals(b); }
        }, List.of(wants));
    }
}
