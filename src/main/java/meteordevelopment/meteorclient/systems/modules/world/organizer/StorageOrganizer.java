/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world.organizer;

import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.OpenScreenEvent;
import meteordevelopment.meteorclient.events.packets.InventoryEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.block.*;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.List;
import java.util.regex.Pattern;

public class StorageOrganizer extends Module {
    private static final Pattern IRON_CHESTS = Pattern.compile("(copper|iron|gold|diamond|crystal|obsidian|netherite|dirt)_(chest|barrel)");

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    final Setting<Integer> radius = sgGeneral.add(new IntSetting.Builder()
        .name("radius")
        .description("How far from where you start a storage block may be.")
        .defaultValue(12)
        .range(1, 32)
        .sliderRange(1, 32)
        .build()
    );

    final Setting<List<Block>> blocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("blocks")
        .description("Storage blocks to open. Others are never touched.")
        .defaultValue(Registries.BLOCK.getOrEmpty(new Identifier("ironchests", "diamond_chest")).map(List::of).orElse(List.of()).toArray(Block[]::new))
        .filter(StorageOrganizer::isSupported)
        .build()
    );

    final Setting<Boolean> depositInventory = sgGeneral.add(new BoolSetting.Builder()
        .name("deposit-inventory")
        .description("Stores items from your inventory.")
        .defaultValue(true)
        .build()
    );

    final Setting<Boolean> depositBackpack = sgGeneral.add(new BoolSetting.Builder()
        .name("deposit-backpack")
        .description("Stores the contents of your Traveler's Backpack. Needs deposit-inventory.")
        .defaultValue(false)
        .visible(depositInventory::get)
        .build()
    );

    final Setting<Boolean> excludeHotbar = sgGeneral.add(new BoolSetting.Builder()
        .name("exclude-hotbar")
        .description("Never uses or moves what is in your hotbar.")
        .defaultValue(true)
        .build()
    );

    final Setting<Boolean> excludeEquipped = sgGeneral.add(new BoolSetting.Builder()
        .name("exclude-equipped")
        .description("Never uses or moves the armor you are wearing.")
        .defaultValue(true)
        .build()
    );

    final Setting<Boolean> excludeOffhand = sgGeneral.add(new BoolSetting.Builder()
        .name("exclude-offhand")
        .description("Never uses or moves what is in your offhand.")
        .defaultValue(true)
        .build()
    );

    final Setting<Boolean> addFrames = sgGeneral.add(new BoolSetting.Builder()
        .name("add-frames")
        .description("Also shows the item in a frame on storage named after one item.")
        .defaultValue(true)
        .build()
    );

    private OrganizerRun current;

    public StorageOrganizer() {
        super(Categories.World, "storage-organizer", "Sorts nearby storage by item or type and labels it with signs, once per activation.");
    }

    static boolean isSupported(Block block) {
        if (block == Blocks.CHEST || block == Blocks.BARREL || block instanceof ShulkerBoxBlock) return true;
        Identifier id = Registries.BLOCK.getId(block);
        return id.getNamespace().equals("ironchests") && IRON_CHESTS.matcher(id.getPath()).matches();
    }

    @Override
    public void onActivate() {
        OrganizerRun run = new OrganizerRun(this);
        current = run;
        Thread thread = new Thread(run::run, "Storage Organizer");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void onDeactivate() {
        if (current == null) return;
        current.stop("desligado");
        current.cleanup();
        current = null;
    }

    /** A round is never resumed by loading a config or a profile. */
    @Override
    public Module fromTag(NbtCompound tag) {
        tag.putBoolean("active", false);
        return super.fromTag(tag);
    }

    void finished(OrganizerRun run) {
        if (current != run) return;
        current = null;
        if (isActive()) toggle();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (current != null) current.tick();
    }

    @EventHandler
    private void onInventory(InventoryEvent event) {
        if (current != null) current.onInventory(event.packet.getSyncId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    private void onOpenScreen(OpenScreenEvent event) {
        if (current != null && current.onScreen(event.screen)) event.cancel();
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        if (isActive()) toggle();
    }
}
