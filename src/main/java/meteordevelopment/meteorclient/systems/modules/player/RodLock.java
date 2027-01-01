/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import meteordevelopment.meteorclient.events.entity.player.InteractItemEvent;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.item.FishingRodItem;
import net.minecraft.util.ActionResult;

public class RodLock extends Module {
    public RodLock() {
        super(Categories.Player, "rod-lock", "Prevents you from using fishing rods in either hand. Overrides Auto Fish.");
    }

    @EventHandler
    private void onInteractItem(InteractItemEvent event) {
        if (mc.player.getStackInHand(event.hand).getItem() instanceof FishingRodItem) event.toReturn = ActionResult.PASS;
    }
}
