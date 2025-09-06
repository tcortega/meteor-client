/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LecternBlock;
import net.minecraft.client.gui.screen.ingame.MerchantScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.Entity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.minecraft.nbt.NbtElement;
import net.minecraft.network.packet.c2s.play.SelectMerchantTradeC2SPacket;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.EnchantmentTags;
import net.minecraft.screen.MerchantScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.village.TradeOffer;
import net.minecraft.village.TradeOfferList;
import net.minecraft.village.VillagerProfession;

import java.util.*;
import java.util.function.Consumer;

public class AutoLibrarian extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgBooks = settings.createGroup("Books");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // General settings
    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Maximum range for interacting with villagers and lecterns.")
        .defaultValue(4.5)
        .min(1)
        .max(6)
        .sliderRange(1, 6)
        .build()
    );

    private final Setting<Boolean> lockInTrade = sgGeneral.add(new BoolSetting.Builder()
        .name("lock-in-trade")
        .description("Whether to buy once when a desired offer is found to lock it in.")
        .defaultValue(true)
        .build()
    );

    private final Setting<UpdateMode> updateBooks = sgGeneral.add(new EnumSetting.Builder<UpdateMode>()
        .name("update-books")
        .description("How to update the wanted books list after finding a trade.")
        .defaultValue(UpdateMode.Remove)
        .build()
    );

    private final Setting<RotationMode> rotationMode = sgGeneral.add(new EnumSetting.Builder<RotationMode>()
        .name("rotation-mode")
        .description("How to handle rotations when interacting.")
        .defaultValue(RotationMode.ServerSide)
        .build()
    );

    private final Setting<Boolean> swingHand = sgGeneral.add(new BoolSetting.Builder()
        .name("swing-hand")
        .description("Whether to swing hand when interacting.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> repairMode = sgGeneral.add(new IntSetting.Builder()
        .name("repair-mode")
        .description("Minimum remaining uses on tool before stopping (0 to disable).")
        .defaultValue(50)
        .min(0)
        .max(200)
        .sliderRange(0, 200)
        .build()
    );

    // Books settings - Using simple string setting for now (TODO: improve UI later)
    private final Setting<String> wantedBooksString = sgBooks.add(new StringSetting.Builder()
        .name("wanted-books")
        .description("Format: minecraft:protection:4:30,minecraft:sharpness:5:35")
        .defaultValue("minecraft:protection:4:30,minecraft:sharpness:5:35,minecraft:efficiency:5:40,minecraft:mending:1:50,minecraft:unbreaking:3:25")
        .build()
    );
    
    private List<EnchantmentEntry> wantedBooks = new ArrayList<>();

    // Render settings
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
        .name("render")
        .description("Whether to render the target villager and lectern.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> villagerColor = sgRender.add(new ColorSetting.Builder()
        .name("villager-color")
        .description("Color for the target villager.")
        .defaultValue(new SettingColor(0, 255, 0, 100))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> lecternColor = sgRender.add(new ColorSetting.Builder()
        .name("lectern-color")
        .description("Color for the target lectern.")
        .defaultValue(new SettingColor(0, 255, 0, 100))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> experiencedColor = sgRender.add(new ColorSetting.Builder()
        .name("experienced-color")
        .description("Color for experienced villagers to skip.")
        .defaultValue(new SettingColor(255, 0, 0, 100))
        .visible(render::get)
        .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the shapes are rendered.")
        .defaultValue(ShapeMode.Both)
        .visible(render::get)
        .build()
    );

    // State machine
    private enum State {
        SearchingVillager,
        FindingLectern,
        Breaking,
        Placing,
        OpeningTrade,
        EvaluatingTrade,
        LockingIn,
        UpdatingList,
        Done
    }

    private State currentState = State.SearchingVillager;
    private VillagerEntity targetVillager = null;
    private BlockPos targetLectern = null;
    private final Set<VillagerEntity> experiencedVillagers = new HashSet<>();
    private int tickCounter = 0;
    private EnchantmentEntry foundBook = null;
    private int foundTradeIndex = -1;
    private boolean shouldBreak = false;
    private boolean shouldPlace = false;
    private int interactionCooldown = 0;
    private BlockPos breakingPos = null;
    private float breakProgress = 0;

    public AutoLibrarian() {
        super(Categories.World, "auto-librarian", "Automatically obtains desired librarian trades.");
    }

    @Override
    public void onActivate() {
        parseWantedBooks();
        if (wantedBooks.isEmpty()) {
            error("No valid wanted books configured! Check format: minecraft:protection:4:30");
            toggle();
            return;
        }
        
        currentState = State.SearchingVillager;
        targetVillager = null;
        targetLectern = null;
        experiencedVillagers.clear();
        tickCounter = 0;
        foundBook = null;
        foundTradeIndex = -1;
        shouldBreak = false;
        shouldPlace = false;
        interactionCooldown = 0;
        breakingPos = null;
        breakProgress = 0;
    }

    @Override
    public void onDeactivate() {
        if (breakingPos != null) {
            mc.interactionManager.cancelBlockBreaking();
            breakingPos = null;
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (interactionCooldown > 0) {
            interactionCooldown--;
            return;
        }

        tickCounter++;

        // State machine - one transition per tick
        switch (currentState) {
            case SearchingVillager -> searchForVillager();
            case FindingLectern -> findLectern();
            case Breaking -> breakLectern();
            case Placing -> placeLectern();
            case OpeningTrade -> openTradeScreen();
            case EvaluatingTrade -> evaluateTrade();
            case LockingIn -> lockInTrade();
            case UpdatingList -> updateWantedList();
            case Done -> {
                info("Done!");
                toggle();
            }
        }
    }

    private void searchForVillager() {
        VillagerEntity closest = null;
        double closestDistance = Double.MAX_VALUE;

        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof VillagerEntity villager)) continue;
            if (villager.isDead()) continue;
            if (experiencedVillagers.contains(villager)) continue;
            var prof = villager.getVillagerData().profession();
            boolean isLibrarian = prof.matchesKey(VillagerProfession.LIBRARIAN);
            if (!isLibrarian) continue;
            if (villager.getVillagerData().level() != 1) continue;

            double distance = mc.player.getPos().distanceTo(villager.getPos());
            if (distance > range.get()) continue;

            if (distance < closestDistance) {
                closest = villager;
                closestDistance = distance;
            }
        }

        if (closest != null) {
            targetVillager = closest;
            currentState = State.FindingLectern;
            info("Found novice librarian villager");
        } else {
            warning("No novice librarian villagers found in range. Make sure you have a novice (level 1) librarian nearby.");
            toggle();
        }
    }

    private void findLectern() {
        BlockPos closest = null;
        double closestDistance = Double.MAX_VALUE;

        BlockPos villagerPos = targetVillager.getBlockPos();
        int searchRadius = 10;

        for (BlockPos pos : BlockPos.iterate(
            villagerPos.add(-searchRadius, -2, -searchRadius),
            villagerPos.add(searchRadius, 2, searchRadius))) {

            BlockState state = mc.world.getBlockState(pos);
            if (!(state.getBlock() instanceof LecternBlock)) continue;

            double distance = targetVillager.getPos().distanceTo(Vec3d.ofCenter(pos));
            if (distance < closestDistance) {
                closest = pos.toImmutable();
                closestDistance = distance;
            }
        }

        if (closest != null) {
            targetLectern = closest;
            currentState = State.Breaking;
            shouldBreak = true;
            info("Found lectern at " + targetLectern.toShortString());
        } else {
            warning("No lectern found near the villager. Place a lectern near the villager.");
            toggle();
        }
    }

    private void breakLectern() {
        if (!shouldBreak || targetLectern == null) {
            currentState = State.Placing;
            return;
        }

        BlockState state = mc.world.getBlockState(targetLectern);
        if (state.isReplaceable() || state.isAir()) {
            shouldBreak = false;
            currentState = State.Placing;
            shouldPlace = true;
            if (breakingPos != null) {
                mc.interactionManager.cancelBlockBreaking();
                breakingPos = null;
            }
            return;
        }

        // Check tool durability
        ItemStack tool = mc.player.getMainHandStack();
        if (repairMode.get() > 0 && tool.isDamageable()) {
            int remaining = tool.getMaxDamage() - tool.getDamage();
            if (remaining < repairMode.get()) {
                warning("Tool durability too low (< " + repairMode.get() + " uses)");
                toggle();
                return;
            }
        }

        // Start or continue breaking
        if (breakingPos == null || !breakingPos.equals(targetLectern)) {
            breakingPos = targetLectern;
            breakProgress = 0;
        }

        if (rotationMode.get() != RotationMode.Off) {
            Vec3d target = Vec3d.ofCenter(targetLectern);
            float yaw = (float) Rotations.getYaw(target);
            float pitch = (float) Rotations.getPitch(target);

            if (rotationMode.get() == RotationMode.ServerSide) {
                Rotations.rotate(yaw, pitch, 50, () -> performBreak());
            } else {
                mc.player.setYaw(yaw);
                mc.player.setPitch(pitch);
                performBreak();
            }
        } else {
            performBreak();
        }
    }

    private void performBreak() {
        BlockUtils.breakBlock(targetLectern, swingHand.get());
        breakProgress += 0.1f;
    }

    private void placeLectern() {
        if (!shouldPlace || targetLectern == null) {
            currentState = State.OpeningTrade;
            return;
        }

        BlockState state = mc.world.getBlockState(targetLectern);
        if (state.getBlock() instanceof LecternBlock) {
            shouldPlace = false;
            currentState = State.OpeningTrade;
            interactionCooldown = 10;
            return;
        }

        if (!state.isReplaceable()) {
            // Wrong block in the way, go back to breaking
            shouldBreak = true;
            currentState = State.Breaking;
            return;
        }

        // Find lectern in inventory
        FindItemResult lecternItem = InvUtils.findInHotbar(Items.LECTERN);
        if (!lecternItem.found()) {
            error("No lectern in hotbar!");
            toggle();
            return;
        }

        // Place with sneak to avoid opening containers
        mc.player.setSneaking(true);
        boolean placed = BlockUtils.place(targetLectern, lecternItem, rotationMode.get() != RotationMode.Off, 50, swingHand.get(), true, true);
        mc.player.setSneaking(false);

        if (placed) {
            shouldPlace = false;
            currentState = State.OpeningTrade;
            interactionCooldown = 10;
        }
    }

    private void openTradeScreen() {
        if (targetVillager == null) {
            currentState = State.SearchingVillager;
            return;
        }

        double distance = mc.player.getPos().distanceTo(targetVillager.getPos());
        if (distance > range.get()) {
            warning("Villager out of range");
            currentState = State.SearchingVillager;
            return;
        }

        // Face and interact with villager
        Vec3d target = targetVillager.getPos().add(0, targetVillager.getHeight() / 2, 0);
        EntityHitResult hitResult = new EntityHitResult(targetVillager, target);

        if (rotationMode.get() != RotationMode.Off) {
            float yaw = (float) Rotations.getYaw(target);
            float pitch = (float) Rotations.getPitch(target);

            if (rotationMode.get() == RotationMode.ServerSide) {
                Rotations.rotate(yaw, pitch, 50, () -> {
                    mc.interactionManager.interactEntity(mc.player, targetVillager, Hand.MAIN_HAND);
                    if (swingHand.get()) mc.player.swingHand(Hand.MAIN_HAND);
                });
            } else {
                mc.player.setYaw(yaw);
                mc.player.setPitch(pitch);
                mc.interactionManager.interactEntity(mc.player, targetVillager, Hand.MAIN_HAND);
                if (swingHand.get()) mc.player.swingHand(Hand.MAIN_HAND);
            }
        } else {
            mc.interactionManager.interactEntity(mc.player, targetVillager, Hand.MAIN_HAND);
            if (swingHand.get()) mc.player.swingHand(Hand.MAIN_HAND);
        }

        interactionCooldown = 5;
        currentState = State.EvaluatingTrade;
    }

    private void evaluateTrade() {
        if (!(mc.currentScreen instanceof MerchantScreen)) {
            // Screen not open yet, wait
            if (tickCounter % 20 == 0) {
                currentState = State.OpeningTrade;
            }
            return;
        }

        MerchantScreenHandler handler = ((MerchantScreen) mc.currentScreen).getScreenHandler();

        // Check if villager is experienced (XP > 0)
        if (handler.getExperience() > 0) {
            experiencedVillagers.add(targetVillager);
            mc.player.closeHandledScreen();
            warning("Villager is already experienced, cannot retrain");
            targetVillager = null;
            currentState = State.SearchingVillager;
            return;
        }

        // Get trade offers
        TradeOfferList offers = handler.getRecipes();
        if (offers == null || offers.isEmpty()) {
            mc.player.closeHandledScreen();
            shouldBreak = true;
            currentState = State.Breaking;
            return;
        }

        // Look for enchanted book trades
        foundBook = null;
        foundTradeIndex = -1;

        for (int i = 0; i < offers.size(); i++) {
            TradeOffer offer = offers.get(i);
            ItemStack sellItem = offer.getSellItem();

            if (sellItem.getItem() != Items.ENCHANTED_BOOK) continue;

            // Parse enchantments from book using component system
            ItemEnchantmentsComponent enchantments = sellItem.get(DataComponentTypes.STORED_ENCHANTMENTS);
            if (enchantments == null || enchantments.isEmpty()) continue;

            // Use first enchantment (consistent with spec)
            var enchantEntry = enchantments.getEnchantmentEntries().iterator().next();
            String enchantId = enchantEntry.getKey().getIdAsString();
            int level = enchantEntry.getIntValue();

            // Get price (first buy item count - usually emeralds)
            ItemStack buyItem = offer.getDisplayedFirstBuyItem();
            int price = buyItem.getCount();

            // Check if this matches a wanted book
            for (EnchantmentEntry wanted : wantedBooks) {
                if (wanted.matches(enchantId, level, price)) {
                    foundBook = wanted;
                    foundTradeIndex = i;
                    info("Found wanted book: " + enchantId + " " + level + " for " + price + " emeralds");
                    break;
                }
            }

            if (foundBook != null) break;
        }

        if (foundBook != null) {
            if (lockInTrade.get()) {
                currentState = State.LockingIn;
            } else {
                mc.player.closeHandledScreen();
                currentState = State.UpdatingList;
            }
        } else {
            // No desired book found, reroll
            mc.player.closeHandledScreen();
            shouldBreak = true;
            currentState = State.Breaking;
        }
    }

    private void lockInTrade() {
        if (!(mc.currentScreen instanceof MerchantScreen)) {
            currentState = State.OpeningTrade;
            return;
        }

        MerchantScreenHandler handler = ((MerchantScreen) mc.currentScreen).getScreenHandler();

        // Select the trade
        mc.getNetworkHandler().sendPacket(new SelectMerchantTradeC2SPacket(foundTradeIndex));

        // Check if we have required items
        TradeOffer offer = handler.getRecipes().get(foundTradeIndex);
        boolean hasItems = true;

        ItemStack firstBuy = offer.getDisplayedFirstBuyItem();
        if (!hasRequiredItem(firstBuy)) {
            hasItems = false;
            warning("Missing required item: " + firstBuy.getItem().getName().getString());
        }

        ItemStack secondBuy = offer.getDisplayedSecondBuyItem();
        if (!secondBuy.isEmpty() && !hasRequiredItem(secondBuy)) {
            hasItems = false;
            warning("Missing required item: " + secondBuy.getItem().getName().getString());
        }

        if (hasItems) {
            // Click result slot to purchase
            mc.interactionManager.clickSlot(
                handler.syncId,
                2, // Result slot
                0, // Left click
                SlotActionType.PICKUP,
                mc.player
            );
            info("Locked in trade!");
        } else {
            warning("Cannot lock in trade - missing required items");
        }

        mc.player.closeHandledScreen();
        currentState = State.UpdatingList;
    }

    private boolean hasRequiredItem(ItemStack required) {
        if (required.isEmpty()) return true;

        int count = 0;
        for (int i = 0; i < mc.player.getInventory().size(); i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.getItem() == required.getItem()) {
                count += stack.getCount();
            }
        }
        return count >= required.getCount();
    }

    private void updateWantedList() {
        if (foundBook != null && updateBooks.get() != UpdateMode.Off) {
            switch (updateBooks.get()) {
                case Remove -> {
                    wantedBooks.remove(foundBook);
                    info("Removed " + foundBook.getDisplayName() + " from wanted list");
                    updateWantedBooksString();
                }
                case Price -> {
                    if (foundBook.maxPrice > 1) {
                        foundBook.maxPrice--;
                        info("Lowered max price for " + foundBook.getDisplayName() + " to " + foundBook.maxPrice);
                        updateWantedBooksString();
                    } else {
                        wantedBooks.remove(foundBook);
                        info("Removed " + foundBook.getDisplayName() + " from wanted list (price reached 1)");
                        updateWantedBooksString();
                    }
                }
            }
        }

        currentState = State.Done;
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!render.get()) return;

        // Render target villager
        if (targetVillager != null && !targetVillager.isDead()) {
            Box box = targetVillager.getBoundingBox();
            event.renderer.box(box, villagerColor.get(), villagerColor.get(), shapeMode.get(), 0);
        }

        // Render target lectern
        if (targetLectern != null) {
            event.renderer.box(targetLectern, lecternColor.get(), lecternColor.get(), shapeMode.get(), 0);
        }

        // Render experienced villagers
        for (VillagerEntity villager : experiencedVillagers) {
            if (villager != null && !villager.isDead()) {
                Box box = villager.getBoundingBox();
                event.renderer.box(box, experiencedColor.get(), experiencedColor.get(), shapeMode.get(), 0);
            }
        }

        // Render breaking progress
        if (breakingPos != null && breakProgress > 0) {
            double size = 1.0 - (breakProgress * 0.5);
            Box breakBox = new Box(
                breakingPos.getX() + (1 - size) / 2,
                breakingPos.getY() + (1 - size) / 2,
                breakingPos.getZ() + (1 - size) / 2,
                breakingPos.getX() + (1 + size) / 2,
                breakingPos.getY() + (1 + size) / 2,
                breakingPos.getZ() + (1 + size) / 2
            );

            // Color transitions from green to red
            int r = (int) (breakProgress * 255);
            int g = (int) ((1 - breakProgress) * 255);
            SettingColor breakColor = new SettingColor(r, g, 0, 100);

            event.renderer.box(breakBox, breakColor, breakColor, shapeMode.get(), 0);
        }
    }

    // Enums and inner classes
    public enum UpdateMode {
        Off,
        Remove,
        Price
    }

    public enum RotationMode {
        Off,
        ServerSide,
        ClientSide
    }

    private void parseWantedBooks() {
        wantedBooks.clear();
        String input = wantedBooksString.get();
        if (input == null || input.isEmpty()) return;
        
        for (String bookStr : input.split(",")) {
            String[] parts = bookStr.trim().split(":");
            if (parts.length < 3) continue;
            
            try {
                String id = parts.length >= 2 ? parts[0] + ":" + parts[1] : parts[0];
                int level = Integer.parseInt(parts[parts.length - 2]);
                int maxPrice = Integer.parseInt(parts[parts.length - 1]);
                
                Identifier enchantId = Identifier.tryParse(id);
                if (enchantId != null && level >= 1 && maxPrice >= 1 && maxPrice <= 64) {
                    // Use registry manager to get enchantment entry
                    if (mc.getNetworkHandler() != null) {
                        var registryManager = mc.getNetworkHandler().getRegistryManager();
                        var enchantRegistry = registryManager.getOptional(RegistryKeys.ENCHANTMENT);
                        if (enchantRegistry.isPresent()) {
                            var enchant = enchantRegistry.get().getEntry(enchantId);
                            if (enchant.isPresent()) {
                                wantedBooks.add(new EnchantmentEntry(enchant.get(), level, maxPrice));
                            }
                        }
                    }
                }
            } catch (NumberFormatException ignored) {}
        }
    }
    
    private void updateWantedBooksString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < wantedBooks.size(); i++) {
            EnchantmentEntry book = wantedBooks.get(i);
            if (i > 0) sb.append(",");
            sb.append(book.getId()).append(":").append(book.level).append(":").append(book.maxPrice);
        }
        wantedBooksString.set(sb.toString());
    }
    

}