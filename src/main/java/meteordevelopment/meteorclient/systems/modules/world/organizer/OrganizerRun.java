/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world.organizer;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalComposite;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.mixin.AbstractSignEditScreenAccessor;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.AutoArmor;
import meteordevelopment.meteorclient.systems.modules.combat.AutoTotem;
import meteordevelopment.meteorclient.systems.modules.combat.Offhand;
import meteordevelopment.meteorclient.systems.modules.misc.InventoryTweaks;
import meteordevelopment.meteorclient.systems.modules.player.AutoReplenish;
import meteordevelopment.meteorclient.systems.modules.world.AutoSign;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.SlotUtils;
import net.minecraft.block.*;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.block.enums.ChestType;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.*;
import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.resource.Resource;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.state.property.Property;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

import java.io.IOException;
import java.io.Reader;
import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * One organizing round. The script reads top to bottom on its own thread; every look at or touch of
 * the game happens on the client thread, which refuses further work once the round is stopped.
 */
class OrganizerRun {
    /** Ends the round; the message is shown to the player. */
    private static class Stop extends RuntimeException {
        Stop(String reason) {
            super(reason);
        }
    }

    /** Gives up on one storage or step; the round goes on. */
    private static class Skip extends RuntimeException {
        Skip(String reason) {
            super(reason);
        }
    }

    private static class Depot extends Planner.Storage {
        BlockPos pos, other;
        Block block;
        boolean used;
    }

    private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};

    private final StorageOrganizer module;
    private final Object tickLock = new Object();
    private long ticks;
    private volatile String stopReason;

    // Settings and player state fixed when the round starts.
    private int radius;
    private Set<Block> blocks;
    private boolean fromInventory, fromBackpack, excludeHotbar, excludeEquipped, excludeOffhand, frames;
    private final Set<Integer> protectedSlots = new LinkedHashSet<>();
    private final Map<Integer, ItemStack> protectedStacks = new HashMap<>();
    private Vec3d start;
    private float health;
    private World world;
    /** The empty hotbar slot used as the hand and to carry one stack. */
    private int carry;
    private int selected;

    // What the round is doing right now.
    private boolean started;
    private boolean expectingContainer;
    private int syncedId;
    private boolean expectingSign;
    private SignBlockEntity editedSign;
    private IBaritone baritone;
    private Runnable restoreBaritone;

    private Labels labels;
    private Planner planner;
    private final List<Depot> depots = new ArrayList<>();
    /** Backpack storage slots as last received; null stacks are reserved. */
    private Map<Integer, ItemStack> backpack = new LinkedHashMap<>();
    private Integer backpackSlot;
    private final Map<String, Integer> skipped = new LinkedHashMap<>();
    private int moved, signs;

    OrganizerRun(StorageOrganizer module) {
        this.module = module;
    }

    // Client thread

    /** Checks the starting conditions and takes the snapshot the round is held to. */
    private void start() {
        if (mc.player == null || mc.world == null) throw new IllegalStateException("fora de um mundo");
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) throw new IllegalStateException("feche o menu aberto");
        if (!mc.interactionManager.getCurrentGameMode().isSurvivalLike()) throw new IllegalStateException("só funciona no modo sobrevivência");
        if (!mc.player.currentScreenHandler.getCursorStack().isEmpty()) throw new IllegalStateException("há um item no cursor");
        if (mc.player.isSneaking() || mc.player.hasVehicle()) throw new IllegalStateException("fique de pé, sem agachar nem montar");
        // These modules move items or answer the sign editor on their own.
        for (Class<? extends Module> other : List.of(AutoSign.class, AutoReplenish.class, AutoArmor.class, AutoTotem.class, Offhand.class)) {
            if (Modules.get().isActive(other)) throw new IllegalStateException("desligue o " + Modules.get().get(other).name);
        }
        if (Modules.get().get(InventoryTweaks.class).movesItemsOnOpen()) throw new IllegalStateException("desligue o auto-steal e o auto-dump do inventory-tweaks");

        baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (baritone.getPathingBehavior().isPathing() || baritone.getPathingControlManager().mostRecentInControl().isPresent() && baritone.getPathingControlManager().mostRecentInControl().get().isActive()) {
            throw new IllegalStateException("o Baritone já está em uso");
        }

        radius = module.radius.get();
        blocks = new HashSet<>(module.blocks.get());
        fromInventory = module.depositInventory.get();
        fromBackpack = module.depositBackpack.get();
        excludeHotbar = module.excludeHotbar.get();
        excludeEquipped = module.excludeEquipped.get();
        excludeOffhand = module.excludeOffhand.get();
        frames = module.addFrames.get();

        PlayerInventory inventory = mc.player.getInventory();
        start = mc.player.getPos();
        health = mc.player.getHealth();
        world = mc.world;
        selected = inventory.selectedSlot;

        carry = -1;
        for (int i = 0; i < 9; i++) {
            if (i != selected && inventory.getStack(i).isEmpty() && !ModCompat.isLocked(i)) {
                carry = i;
                break;
            }
        }
        if (carry == -1) throw new IllegalStateException("deixe uma vaga vazia e não selecionada na barra rápida");

        for (int i = 0; i < inventory.size(); i++) {
            boolean excluded = SlotUtils.isHotbar(i) ? excludeHotbar : SlotUtils.isArmor(i) ? excludeEquipped : i == PlayerInventory.OFF_HAND_SLOT && excludeOffhand;
            if (i != carry && (excluded || ModCompat.isLocked(i))) {
                protectedSlots.add(i);
                protectedStacks.put(i, inventory.getStack(i).copy());
            }
        }

        labels = new Labels(portugueseNames());
        planner = new Planner(stack -> Labels.keys(stack, Labels::category));
        started = true;
    }

    /** Runs every client tick and stops the round as soon as something else takes part in it. */
    void tick() {
        synchronized (tickLock) {
            ticks++;
            tickLock.notifyAll();
        }
        if (stopReason != null || !started) return;

        if (mc.player == null || mc.world != world) stop("saiu do mundo");
        else if (mc.player.isDead() || mc.player.getHealth() < health) stop("você sofreu dano");
        else if (movementPressed()) stop("você assumiu o controle");
        else if (mc.currentScreen != null && !isOwnScreen(mc.currentScreen)) stop("você abriu uma tela");
        else {
            health = mc.player.getHealth();
            for (int i : protectedSlots) {
                if (!ItemStack.areEqual(protectedStacks.get(i), mc.player.getInventory().getStack(i))) {
                    stop("um item protegido mudou");
                    return;
                }
            }
        }
    }

    private boolean isOwnScreen(Screen screen) {
        return expectingContainer && screen instanceof HandledScreen<?> handled && handled.getScreenHandler() != mc.player.playerScreenHandler;
    }

    private boolean movementPressed() {
        var options = mc.options;
        for (KeyBinding key : new KeyBinding[] {options.forwardKey, options.backKey, options.leftKey, options.rightKey, options.jumpKey, options.attackKey, options.useKey}) {
            if (key.isPressed()) return true;
        }
        return false;
    }

    void stop(String reason) {
        if (stopReason == null) stopReason = reason;
        synchronized (tickLock) {
            tickLock.notifyAll();
        }
    }

    void onInventory(int syncId) {
        syncedId = syncId;
    }

    /** Takes the editor of the sign the round just placed, so that no screen opens and nothing is sent twice. */
    boolean onScreen(Screen screen) {
        if (!expectingSign || !(screen instanceof AbstractSignEditScreen)) return false;
        editedSign = ((AbstractSignEditScreenAccessor) screen).getSign();
        return true;
    }

    /** Lets go of the keys, the path and the menu the round holds. */
    void cleanup() {
        if (restoreBaritone != null) {
            baritone.getPathingBehavior().cancelEverything();
            restoreBaritone.run();
            restoreBaritone = null;
        }
        if (mc.player == null || !started) return;

        mc.options.sneakKey.setPressed(false);
        if (expectingContainer && mc.player.currentScreenHandler != mc.player.playerScreenHandler) mc.player.closeHandledScreen();
        expectingContainer = false;
        expectingSign = false;
        // A slot the player chose meanwhile is theirs to keep.
        if (mc.player.getInventory().selectedSlot == carry) mc.player.getInventory().selectedSlot = selected;
    }

    // Worker thread

    void run() {
        String outcome;
        try {
            // Turned on from the click GUI or the chat, the round begins once that screen closes.
            while (!until(() -> mc.currentScreen == null, 20)) {}
            run(this::start);
            organize();
            outcome = "Organização concluída";
        } catch (IllegalStateException e) {
            outcome = "Organização não iniciada: " + e.getMessage();
        } catch (Stop e) {
            outcome = "Organização interrompida: " + e.getMessage();
        } catch (Skip e) {
            outcome = "Organização interrompida: " + e.getMessage();
        } catch (Throwable e) {
            MeteorClient.LOG.error("Storage Organizer failed", e);
            outcome = "Organização interrompida por um erro (veja o log)";
        }

        String result = outcome;
        mc.execute(() -> finish(result));
    }

    private void finish(String outcome) {
        cleanup();
        if (mc.player != null && !started) module.info("%s.", outcome);
        else if (mc.player != null) {
            ItemStack carried = mc.player.getInventory().getStack(carry);
            module.info("%s. Depósitos usados: %d. Pilhas movidas: %d. Placas: %d. Pendentes: %d.", outcome,
                depots.stream().filter(depot -> depot.used).count(), moved, signs, pending());
            if (!carried.isEmpty()) module.info("A pilha em trânsito (%s) ficou na vaga %d da barra.", carried.getName().getString(), carry + 1);
            skipped.forEach((reason, count) -> module.info("Ignorado (%d): %s.", count, reason));
        }
        module.finished(this);
    }

    private void organize() {
        discover();
        if (depots.isEmpty()) {
            if (skipped.isEmpty()) throw new Stop("nenhum depósito selecionado no raio");
            return;
        }

        for (Depot depot : new ArrayList<>(depots)) {
            try {
                open(depot);
                close();
            } catch (Skip e) {
                skip(depot, e.getMessage());
            }
        }
        if (fromInventory && fromBackpack) {
            try {
                readBackpack();
            } catch (Skip e) {
                backpack.clear();
                skip("mochila não lida: " + e.getMessage());
            }
        }

        run(() -> planner.assign(depots, new ArrayList<>(personal().values())));

        for (Depot depot : new ArrayList<>(depots)) {
            if (!get(() -> depot.fresh)) continue;
            try {
                label(depot);
                depot.used = true;
            } catch (Skip e) {
                // Without its sign the storage gets nothing.
                depot.key = null;
                skip("sem placa: " + e.getMessage());
            }
        }

        move();
    }

    // Discovery

    private void discover() {
        run(() -> {
            Set<BlockPos> seen = new HashSet<>();
            for (BlockEntity entity : Utils.blockEntities()) {
                BlockPos pos = entity.getPos();
                BlockState state = mc.world.getBlockState(pos);
                if (!blocks.contains(state.getBlock()) || !StorageOrganizer.isSupported(state.getBlock()) || !inRange(pos) || seen.contains(pos)) continue;

                Depot depot = new Depot();
                depot.pos = pos.toImmutable();
                depot.block = state.getBlock();
                depot.other = otherHalf(state, pos);
                seen.add(depot.pos);

                if (depot.other != null) {
                    seen.add(depot.other);
                    BlockState half = mc.world.getBlockState(depot.other);
                    if (half.getBlock() != state.getBlock() || !inRange(depot.other)) {
                        skip("baú duplo com uma metade fora do raio ou não carregada");
                        continue;
                    }
                }

                depot.distance = start.squaredDistanceTo(depot.pos.toCenterPos());
                String veto = veto(depot);
                if (veto != null) skip(veto);
                else depots.add(depot);
            }
            depots.sort(Comparator.<Depot>comparingDouble(depot -> depot.distance).thenComparing(depot -> depot.pos));
        });
    }

    private boolean inRange(BlockPos pos) {
        return start.squaredDistanceTo(pos.toCenterPos()) <= radius * radius;
    }

    private static BlockPos otherHalf(BlockState state, BlockPos pos) {
        if (!(state.getBlock() instanceof ChestBlock) || state.get(ChestBlock.CHEST_TYPE) == ChestType.SINGLE) return null;
        return pos.offset(ChestBlock.getFacing(state)).toImmutable();
    }

    /** Reads the marks and lock of a storage, setting its key. Returns why it must be left alone, if it must. */
    private String veto(Depot depot) {
        for (BlockPos pos : halves(depot)) {
            BlockState state = mc.world.getBlockState(pos);
            if (state.getBlock() != depot.block) return "o bloco mudou";
            for (Property<?> property : state.getProperties()) {
                if (property.getName().equals("lock") && state.get(property).toString().equalsIgnoreCase("locked")) return "baú trancado";
            }
        }

        List<Labels.Sign> read = new ArrayList<>();
        List<ItemStack> framed = new ArrayList<>();
        for (BlockPos pos : halves(depot)) {
            for (Direction direction : Direction.values()) {
                BlockPos at = pos.offset(direction);
                if (!isAttachedSign(mc.world.getBlockState(at), direction)) continue;
                if (!(mc.world.getBlockEntity(at) instanceof SignBlockEntity sign)) return "placa ilegível";

                Labels.Sign front = labels.read(lines(sign, true));
                Labels.Sign back = labels.read(lines(sign, false));
                if (front == null && back == null) return "placa em branco";
                read.add(front);
                read.add(back);
            }
            for (ItemFrameEntity frame : mc.world.getEntitiesByClass(ItemFrameEntity.class, new Box(pos).expand(1), frame ->
                frame.getDecorationBlockPos().offset(frame.getHorizontalFacing().getOpposite()).equals(pos))) {
                framed.add(frame.getHeldItemStack());
            }
        }

        Labels.Sign mark = labels.combine(read, framed, Labels::category);
        if (mark == null) {
            depot.key = null;
            return null;
        }
        if (mark.key().equals(Labels.IGNORE)) return "marcado com [ignorar]";
        if (mark.key().equals(Labels.UNKNOWN)) return "sinalização não reconhecida ou conflitante";
        depot.key = mark.key();
        depot.ordinal = mark.ordinal();
        return null;
    }

    private static List<BlockPos> halves(Depot depot) {
        return depot.other == null ? List.of(depot.pos) : List.of(depot.pos, depot.other);
    }

    private static boolean isAttachedSign(BlockState state, Direction fromStorage) {
        Block block = state.getBlock();
        if (block instanceof WallSignBlock) return state.get(WallSignBlock.FACING) == fromStorage;
        if (block instanceof WallHangingSignBlock) return fromStorage.getAxis().isHorizontal();
        if (block instanceof SignBlock) return fromStorage == Direction.UP;
        if (block instanceof HangingSignBlock) return fromStorage == Direction.DOWN;
        return false;
    }

    private static List<String> lines(SignBlockEntity sign, boolean front) {
        return Arrays.stream(sign.getText(front).getMessages(false)).map(Text::getString).toList();
    }

    // Walking

    /** Baritone stops anywhere inside the block it was sent to, so a goal must work from all its corners. */
    private boolean worksFrom(BlockPos feet, Predicate<Vec3d> sees) {
        for (double x : new double[] {0.05, 0.95}) {
            for (double z : new double[] {0.05, 0.95}) {
                if (!sees.test(new Vec3d(feet.getX() + x, feet.getY() + mc.player.getStandingEyeHeight(), feet.getZ() + z))) return false;
            }
        }
        return true;
    }

    /** A click on the target that nothing blocks and that is within reach from the eye, or null. */
    private BlockHitResult hit(Vec3d eye, BlockPos target, Direction face) {
        VoxelShape shape = mc.world.getBlockState(target).getOutlineShape(mc.world, target);
        if (shape.isEmpty()) return null;
        Box box = shape.getBoundingBox().offset(target);
        double reach = mc.interactionManager.getReachDistance() - 0.25;

        for (Direction side : face == null ? Direction.values() : new Direction[] {face}) {
            Vec3d center = box.getCenter();
            Vec3d surface = new Vec3d(
                side.getOffsetX() == 0 ? center.x : side.getOffsetX() > 0 ? box.maxX : box.minX,
                side.getOffsetY() == 0 ? center.y : side.getOffsetY() > 0 ? box.maxY : box.minY,
                side.getOffsetZ() == 0 ? center.z : side.getOffsetZ() > 0 ? box.maxZ : box.minZ);
            // A sign covers the middle of a face, so also try above and below it.
            for (double lift : side.getAxis().isHorizontal() ? new double[] {0, -0.38, 0.38} : new double[] {0}) {
                Vec3d point = surface.add(0, lift * box.getYLength(), 0);
                if (eye.distanceTo(point) > reach) continue;
                Vec3d past = point.add(point.subtract(eye).normalize().multiply(0.1));
                BlockHitResult result = mc.world.raycast(new RaycastContext(eye, past, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
                if (result.getType() == HitResult.Type.BLOCK && result.getBlockPos().equals(target) && (face == null || result.getSide() == face)) return result;
            }
        }
        return null;
    }

    private boolean standable(BlockPos feet) {
        return mc.world.getBlockState(feet.down()).isSideSolidFullSquare(mc.world, feet.down(), Direction.UP) && passable(feet) && passable(feet.up());
    }

    private boolean passable(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.getCollisionShape(mc.world, pos).isEmpty();
    }

    /** Walks, without changing the world, until the given eye test passes. */
    private void walk(BlockPos target, Predicate<Vec3d> sees) {
        if (get(() -> sees.test(mc.player.getEyePos()))) return;

        run(() -> {
            List<Goal> goals = new ArrayList<>();
            for (BlockPos feet : BlockPos.iterate(target.add(-5, -4, -5), target.add(5, 3, 5))) {
                if (standable(feet) && worksFrom(feet, sees)) goals.add(new GoalBlock(feet.toImmutable()));
            }
            if (goals.isEmpty()) throw new Skip("sem lugar seguro de onde alcançar");

            Settings settings = BaritoneAPI.getSettings();
            List<Runnable> restore = new ArrayList<>();
            set(restore, settings.allowBreak, false);
            set(restore, settings.allowPlace, false);
            set(restore, settings.allowInventory, false);
            set(restore, settings.allowParkour, false);
            set(restore, settings.allowParkourPlace, false);
            set(restore, settings.allowDownward, false);
            set(restore, settings.allowDiagonalDescend, false);
            set(restore, settings.allowDiagonalAscend, false);
            set(restore, settings.allowWaterBucketFall, false);
            set(restore, settings.assumeWalkOnWater, false);
            set(restore, settings.maxFallHeightNoWater, 1);
            set(restore, settings.rightClickContainerOnArrival, false);
            set(restore, settings.enterPortal, false);
            restoreBaritone = () -> restore.forEach(Runnable::run);
            baritone.getCustomGoalProcess().setGoalAndPath(new GoalComposite(goals.toArray(Goal[]::new)));
        });

        try {
            int[] idle = {0};
            boolean arrived = until(() -> {
                var path = baritone.getPathingBehavior().getPath();
                if (path.isPresent() && path.get().positions().stream().anyMatch(this::hazard)) throw new Skip("o caminho passa por água, lava, porta ou queda");
                if (sees.test(mc.player.getEyePos()) && mc.player.isOnGround()) return true;
                idle[0] = baritone.getPathingBehavior().isPathing() || baritone.getPathingBehavior().getInProgress().isPresent() ? 0 : idle[0] + 1;
                if (idle[0] > 40) throw new Skip("sem caminho seguro");
                return false;
            }, 20 * 30);
            if (!arrived) throw new Skip("o caminho demorou demais");
        } finally {
            if (stopReason == null) {
                run(() -> {
                    baritone.getPathingBehavior().cancelEverything();
                    restoreBaritone.run();
                    restoreBaritone = null;
                });
                until(() -> mc.player.isOnGround() && mc.player.getVelocity().horizontalLengthSquared() < 1e-4, 20);
            }
        }
    }

    private static <T> void set(List<Runnable> restore, Settings.Setting<T> setting, T value) {
        T before = setting.value;
        restore.add(() -> setting.value = before);
        setting.value = value;
    }

    private boolean hazard(BlockPos pos) {
        Block block = mc.world.getBlockState(pos).getBlock();
        return !mc.world.getFluidState(pos).isEmpty() || !mc.world.getFluidState(pos.down()).isEmpty()
            || block instanceof DoorBlock || block instanceof FenceGateBlock || block instanceof TrapdoorBlock;
    }

    // Menus

    private void requireEmptyCarry() {
        run(() -> {
            if (!mc.player.getInventory().getStack(carry).isEmpty()) throw new Stop("a vaga de transporte foi ocupada");
        });
    }

    /**
     * Acts with the carry slot in hand and lets go of it in the same tick, so that refill mods never see
     * the hand run out and pull another stack into it.
     */
    private void withCarryInHand(Runnable action) {
        PlayerInventory inventory = mc.player.getInventory();
        int before = inventory.selectedSlot;
        inventory.selectedSlot = carry;
        try {
            action.run();
        } finally {
            inventory.selectedSlot = before == carry ? selected : before;
        }
    }

    private void look(Vec3d point) {
        Vec3d delta = point.subtract(mc.player.getEyePos());
        mc.player.setYaw((float) Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90);
        mc.player.setPitch((float) -Math.toDegrees(Math.atan2(delta.y, delta.horizontalLength())));
    }

    /** Walks to a storage, opens it and waits for its full contents. */
    private void open(Depot depot) {
        walk(depot.pos, eye -> hit(eye, depot.pos, null) != null || depot.other != null && hit(eye, depot.other, null) != null);
        run(() -> {
            String veto = vetoAgain(depot);
            if (veto != null) throw new Skip(veto);

            BlockHitResult hit = hit(mc.player.getEyePos(), depot.pos, null);
            if (hit == null && depot.other != null) hit = hit(mc.player.getEyePos(), depot.other, null);
            if (hit == null) throw new Skip("sem visão do depósito");

            look(hit.getPos());
            expectContainer();
            BlockHitResult click = hit;
            withCarryInHand(() -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, click));
        });
        awaitContainer();

        run(() -> {
            ScreenHandler handler = mc.player.currentScreenHandler;
            List<Slot> slots = handler.slots.stream().filter(slot -> slot.inventory != mc.player.getInventory()).toList();
            boolean known = handler instanceof GenericContainerScreenHandler && (depot.block instanceof ChestBlock || depot.block instanceof BarrelBlock)
                && slots.size() == (depot.other == null ? 27 : 54)
                || handler instanceof ShulkerBoxScreenHandler && depot.block instanceof ShulkerBoxBlock
                || handler.getClass().getSimpleName().equals("GenericChestMenu") && Registries.BLOCK.getId(depot.block).getNamespace().equals("ironchests");
            if (!known) throw new Skip("menu desconhecido");
            depot.slots = slots;
        });
    }

    /** Reads the marks again right before an action; a key chosen this round has no sign yet and stays. */
    private String vetoAgain(Depot depot) {
        String key = depot.key;
        int ordinal = depot.ordinal;
        String veto = veto(depot);
        if (veto == null && depot.key != null && !depot.key.equals(key)) veto = "a sinalização mudou";
        depot.key = key;
        depot.ordinal = ordinal;
        return veto;
    }

    private void expectContainer() {
        expectingContainer = true;
        syncedId = -1;
    }

    private void awaitContainer() {
        boolean opened = until(() -> mc.player.currentScreenHandler != mc.player.playerScreenHandler
            && mc.player.currentScreenHandler.syncId == syncedId, 60);
        if (!opened) {
            run(() -> {
                if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) throw new Stop("o menu não sincronizou");
                expectingContainer = false;
            });
            throw new Skip("não abriu");
        }
        waitTicks(2);
    }

    private void close() {
        run(() -> {
            requireOpen();
            if (!mc.player.currentScreenHandler.getCursorStack().isEmpty()) throw new Stop("há um item no cursor");
            mc.player.closeHandledScreen();
            expectingContainer = false;
        });
        waitTicks(3);
    }

    private void requireOpen() {
        if (mc.player.currentScreenHandler == mc.player.playerScreenHandler) throw new Stop("o menu foi fechado");
    }

    private static List<ItemStack> contents(List<Slot> slots) {
        return slots.stream().map(slot -> slot.getStack().copy()).toList();
    }

    /** Opens a storage and stops the round if it no longer holds what was last read. */
    private void reopen(Depot depot) {
        List<ItemStack> before = get(() -> contents(depot.slots));
        open(depot);
        run(() -> {
            List<ItemStack> now = contents(depot.slots);
            if (now.size() != before.size()) throw new Stop("o depósito mudou");
            for (int i = 0; i < now.size(); i++) {
                if (!ItemStack.areEqual(before.get(i), now.get(i))) throw new Stop("outra pessoa mexeu no depósito");
            }
        });
    }

    private void click(int slotId, int button, SlotActionType type) {
        requireOpen();
        mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, slotId, button, type, mc.player);
    }

    private static int playerSlotId(ScreenHandler handler, int inventoryIndex) {
        for (Slot slot : handler.slots) {
            if (slot.inventory == mc.player.getInventory() && slot.getIndex() == inventoryIndex) return slot.id;
        }
        throw new Stop("o menu não mostra o inventário");
    }

    private static int count(List<ItemStack> stacks, ItemStack kind) {
        return stacks.stream().filter(stack -> ItemStack.canCombine(stack, kind)).mapToInt(ItemStack::getCount).sum();
    }

    // Personal items

    private boolean isMaterial(ItemStack stack) {
        return !stack.hasNbt() && (stack.getItem() instanceof SignItem || stack.isOf(Items.ITEM_FRAME));
    }

    /** Stacks the player allowed the round to store, by inventory index. */
    private Map<Integer, ItemStack> personal() {
        Map<Integer, ItemStack> stacks = new LinkedHashMap<>();
        if (!fromInventory) return stacks;

        PlayerInventory inventory = mc.player.getInventory();
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.isEmpty() || i == carry || protectedSlots.contains(i) || ModCompat.isBackpack(stack)) continue;
            if (SlotUtils.isMain(i) && isMaterial(stack)) continue;
            // Curse of Binding and the like.
            if (SlotUtils.isArmor(i) && !mc.player.playerScreenHandler.getSlot(8 - (i - SlotUtils.ARMOR_START)).canTakeItems(mc.player)) continue;
            stacks.put(i, stack.copy());
        }
        return stacks;
    }

    /** Swaps an inventory slot with the carry slot while no container is open. */
    private void swapWithCarry(int inventoryIndex) {
        run(() -> {
            if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) throw new Stop("há um menu aberto");
            int id = SlotUtils.isHotbar(inventoryIndex) ? 36 + inventoryIndex
                : SlotUtils.isArmor(inventoryIndex) ? 8 - (inventoryIndex - SlotUtils.ARMOR_START)
                : inventoryIndex == PlayerInventory.OFF_HAND_SLOT ? SlotUtils.OFFHAND : inventoryIndex;
            mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, id, carry, SlotActionType.SWAP, mc.player);
        });
        waitTicks(3);
    }

    // Backpack

    private boolean openBackpack() {
        int[] found = {-1};
        boolean any = get(() -> {
            ItemStack worn = ModCompat.wornBackpack();
            if (worn.isEmpty()) {
                for (int i = 0; i < 36; i++) {
                    // The mod opens the first backpack it finds, so a protected one rules out the rest.
                    if (!ModCompat.isBackpack(mc.player.getInventory().getStack(i))) continue;
                    if (protectedSlots.contains(i)) throw new Skip("está em um espaço protegido");
                    found[0] = i;
                    worn = mc.player.getInventory().getStack(i);
                    break;
                }
            }
            if (worn.isEmpty()) return false;
            if (ModCompat.hasUpgrades(worn)) throw new Skip("tem melhorias instaladas");
            return true;
        });
        if (!any) return false;

        run(() -> {
            backpackSlot = found[0] < 0 ? null : found[0];
            expectContainer();
            ModCompat.openBackpack(backpackSlot);
        });
        awaitContainer();
        run(() -> {
            if (!mc.player.currentScreenHandler.getClass().getSimpleName().equals("BackpackItemMenu")) throw new Stop("menu de mochila desconhecido");
        });
        return true;
    }

    private List<Slot> backpackSlots() {
        return mc.player.currentScreenHandler.slots.stream().filter(slot -> slot.getClass().getSimpleName().equals("BackpackSlotItemHandler")).toList();
    }

    private void readBackpack() {
        if (!openBackpack()) return;
        run(() -> {
            Set<Integer> reserved = ModCompat.reservedSlots(mc.player.currentScreenHandler);
            List<Slot> slots = backpackSlots();
            for (int i = 0; i < slots.size(); i++) {
                if (!reserved.contains(i) && slots.get(i).hasStack() && slots.get(i).canTakeItems(mc.player)) backpack.put(slots.get(i).id, slots.get(i).getStack().copy());
            }
        });
        close();
    }

    // Moving

    /** Where a stack fits whole, possibly across several destinations. */
    private boolean fits(List<Depot> destinations, ItemStack stack) {
        return destinations.stream().mapToInt(depot -> Planner.room(depot.slots, stack)).sum() >= stack.getCount();
    }

    private List<Depot> destinations(ItemStack stack, Depot except) {
        return planner.destinations(depots, stack).stream().filter(depot -> depot != except).toList();
    }

    private record Source(Depot depot, int index, boolean backpack, ItemStack stack) {
        /** True for a slot that a storage menu shows among the player's own. */
        boolean staysInReach() {
            return depot == null && !backpack && (SlotUtils.isHotbar(index) || SlotUtils.isMain(index));
        }
    }

    private List<Source> sources() {
        List<Source> sources = new ArrayList<>();
        for (Depot depot : depots) {
            for (int i = 0; i < depot.slots.size(); i++) {
                ItemStack stack = depot.slots.get(i).getStack();
                if (!stack.isEmpty() && !planner.accepts(depot, stack) && depot.slots.get(i).canTakeItems(mc.player)) sources.add(new Source(depot, i, false, stack.copy()));
            }
        }
        backpack.forEach((id, stack) -> sources.add(new Source(null, id, true, stack)));
        personal().forEach((i, stack) -> sources.add(new Source(null, i, false, stack)));
        return sources;
    }

    private void move() {
        Set<String> failed = new HashSet<>();
        while (true) {
            Source next = get(() -> {
                for (Source source : sources()) {
                    if (failed.contains(id(source))) continue;
                    List<Depot> destinations = destinations(source.stack, source.depot);
                    // A stack that has to leave its origin must fit elsewhere; one that stays in reach may go in part.
                    boolean ready = source.staysInReach()
                        ? destinations.stream().anyMatch(depot -> Planner.room(depot.slots, source.stack) > 0)
                        : fits(destinations, source.stack);
                    if (ready) return source;
                }
                return null;
            });
            if (next == null) return;

            try {
                move(next);
            } catch (Skip e) {
                failed.add(id(next));
                skip(e.getMessage());
                if (!get(() -> mc.player.getInventory().getStack(carry).isEmpty())) throw new Stop("não deu para entregar a pilha em trânsito");
            }
        }
    }

    private static String id(Source source) {
        return (source.depot != null ? source.depot.pos.toShortString() : source.backpack ? "backpack" : "player") + ":" + source.index;
    }

    private void move(Source source) {
        if (source.depot != null) {
            reopen(source.depot);
            run(() -> {
                if (!mc.player.getInventory().getStack(carry).isEmpty()) throw new Stop("a vaga de transporte foi ocupada");
                click(source.depot.slots.get(source.index).id, carry, SlotActionType.SWAP);
            });
            waitTicks(2);
            close();
            // The next full read from the server is what confirms the click.
            open(source.depot);
            run(() -> {
                if (source.depot.slots.get(source.index).hasStack() || !ItemStack.areEqual(mc.player.getInventory().getStack(carry), source.stack)) {
                    throw new Stop("a retirada não foi confirmada");
                }
            });
            close();
            source.depot.used = true;
            deliver(carry, source.stack, source.depot);
        }
        else if (source.backpack) {
            if (!openBackpack()) throw new Stop("a mochila sumiu");
            run(() -> {
                Slot slot = mc.player.currentScreenHandler.getSlot(source.index);
                if (!ItemStack.areEqual(slot.getStack(), source.stack)) throw new Stop("a mochila mudou");
                if (!mc.player.getInventory().getStack(carry).isEmpty()) throw new Stop("a vaga de transporte foi ocupada");
                click(source.index, carry, SlotActionType.SWAP);
            });
            waitTicks(2);
            close();
            if (!openBackpack()) throw new Stop("a mochila sumiu");
            run(() -> {
                if (mc.player.currentScreenHandler.getSlot(source.index).hasStack() || !ItemStack.areEqual(mc.player.getInventory().getStack(carry), source.stack)) {
                    throw new Stop("a retirada da mochila não foi confirmada");
                }
            });
            close();
            backpack.remove(source.index);
            deliver(carry, source.stack, null);
        }
        else if (source.staysInReach()) {
            Depot depot = get(() -> destinations(source.stack, null).stream().filter(d -> Planner.room(d.slots, source.stack) > 0).findFirst().orElse(null));
            if (depot == null) throw new Skip("sem espaço");
            if (transfer(source.index, source.stack, depot) == 0) throw new Skip("o depósito não aceitou o item");
        }
        else {
            // A container menu has no armor or offhand slots, so the piece travels through the carry slot.
            requireEmptyCarry();
            swapWithCarry(source.index);
            if (!get(() -> ItemStack.areEqual(mc.player.getInventory().getStack(carry), source.stack))) throw new Skip("não foi possível tirar o equipamento");
            deliver(carry, source.stack, null);
        }
        moved++;
    }

    /** Stores the whole carried stack, filling the destinations in order. */
    private void deliver(int index, ItemStack stack, Depot from) {
        int left = stack.getCount();
        for (Depot depot : get(() -> destinations(stack, from))) {
            if (left == 0) return;
            if (get(() -> Planner.room(depot.slots, stack)) == 0) continue;
            left -= transfer(index, stack.copyWithCount(left), depot);
        }
        if (left > 0) throw new Stop("o destino não recebeu a pilha inteira");
    }

    /** Quick moves a player slot into a storage and confirms both sides by reading it again. Returns the amount stored. */
    private int transfer(int index, ItemStack stack, Depot depot) {
        reopen(depot);
        int[] expected = {0, 0};
        run(() -> {
            if (!ItemStack.areEqual(mc.player.getInventory().getStack(index), stack)) throw new Stop("o item de origem mudou");
            expected[0] = Math.min(stack.getCount(), Planner.room(depot.slots, stack));
            expected[1] = count(contents(depot.slots), stack) + expected[0];
            if (expected[0] > 0) click(playerSlotId(mc.player.currentScreenHandler, index), 0, SlotActionType.QUICK_MOVE);
        });
        waitTicks(2);
        close();
        if (expected[0] == 0) return 0;

        open(depot);
        run(() -> {
            ItemStack left = mc.player.getInventory().getStack(index);
            if (count(contents(depot.slots), stack) != expected[1]
                || left.getCount() != stack.getCount() - expected[0]) throw new Stop("a transferência não foi confirmada");
        });
        close();
        depot.used = true;
        return expected[0];
    }

    private int pending() {
        return sources().size();
    }

    // Signs and frames

    private int material(Predicate<ItemStack> wanted) {
        for (int i = SlotUtils.MAIN_START; i <= SlotUtils.MAIN_END; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!protectedSlots.contains(i) && isMaterial(stack) && wanted.test(stack)) return i;
        }
        return -1;
    }

    private record Face(BlockPos support, Direction side) {
        BlockPos pos() {
            return support.offset(side);
        }
    }

    /** Free horizontal faces, the front of the storage first. */
    private List<Face> faces(Depot depot) {
        BlockState state = mc.world.getBlockState(depot.pos);
        Direction front = state.getProperties().stream()
            .filter(property -> property.getName().equals("facing"))
            .map(property -> state.get(property) instanceof Direction direction && direction.getAxis().isHorizontal() ? direction : null)
            .filter(Objects::nonNull)
            .findFirst().orElse(Direction.NORTH);

        List<Face> faces = new ArrayList<>();
        for (Direction side : new Direction[] {front, front.rotateYClockwise(), front.rotateYCounterclockwise(), front.getOpposite()}) {
            for (BlockPos support : halves(depot)) {
                Face face = new Face(support, side);
                BlockPos at = face.pos();
                if (!mc.world.getBlockState(at).isAir() || !mc.world.getOtherEntities(null, new Box(at)).isEmpty()) continue;
                boolean redstone = Arrays.stream(Direction.values()).anyMatch(direction -> {
                    BlockState near = mc.world.getBlockState(at.offset(direction));
                    return near.getBlock() instanceof ObserverBlock || near.getBlock() instanceof RedstoneWireBlock || near.getBlock() instanceof AbstractRedstoneGateBlock;
                });
                if (!redstone) faces.add(face);
            }
        }
        return faces;
    }

    /** Walks to the first usable face and uses the material slot on it, sneaking, as a player would. */
    private Face attach(Depot depot, int materialSlot, Predicate<Face> usable, Runnable beforeClick) {
        for (Face face : get(() -> faces(depot).stream().filter(usable).toList())) {
            try {
                walk(face.support, eye -> hit(eye, face.support, face.side) != null);
            } catch (Skip e) {
                continue;
            }

            requireEmptyCarry();
            swapWithCarry(materialSlot);
            run(() -> mc.options.sneakKey.setPressed(true));
            try {
                waitTicks(3);
                run(() -> {
                    BlockHitResult hit = hit(mc.player.getEyePos(), face.support, face.side);
                    if (hit == null || !mc.world.getBlockState(face.pos()).isAir() || !isMaterial(mc.player.getInventory().getStack(carry))) {
                        throw new Skip("a face deixou de estar livre");
                    }
                    look(hit.getPos());
                    beforeClick.run();
                    withCarryInHand(() -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit));
                });
                waitTicks(3);
            } finally {
                if (stopReason == null) {
                    run(() -> mc.options.sneakKey.setPressed(false));
                    // Puts the rest of the material back where it came from.
                    swapWithCarry(materialSlot);
                }
            }
            return face;
        }
        throw new Skip("sem face livre e alcançável");
    }

    private void label(Depot depot) {
        String[] lines = get(() -> labels.lines(depot.key, depot.ordinal, mc.textRenderer::getWidth));
        if (lines == null) throw new Skip("o nome não cabe na placa");
        int sign = get(() -> material(stack -> stack.getItem() instanceof SignItem));
        if (sign == -1) throw new Skip("falta uma placa no inventário principal");

        Face face;
        try {
            face = attach(depot, sign,
                candidate -> Blocks.OAK_WALL_SIGN.getDefaultState().with(WallSignBlock.FACING, candidate.side).canPlaceAt(mc.world, candidate.pos()),
                () -> {
                    expectingSign = true;
                    editedSign = null;
                });

            if (!until(() -> editedSign != null, 40)) throw new Skip("o editor da placa não abriu");
        } finally {
            run(() -> expectingSign = false);
        }

        Face placed = face;
        run(() -> {
            if (!editedSign.getPos().equals(placed.pos())) throw new Stop("o editor aberto é de outra placa");
            mc.player.networkHandler.sendPacket(new UpdateSignC2SPacket(placed.pos(), true, lines[0], lines[1], lines[2], lines[3]));
        });
        boolean written = until(() -> mc.world.getBlockEntity(placed.pos()) instanceof SignBlockEntity entity
            && lines(entity, true).equals(List.of(lines)), 60);
        if (!written) throw new Skip("o texto da placa não foi confirmado");
        signs++;

        if (frames && depot.key.startsWith("item:")) {
            try {
                frame(depot);
            } catch (Skip e) {
                skip("sem moldura: " + e.getMessage());
            }
        }
    }

    /** Shows one common item of the label in a frame on a second face. The sign is enough without it. */
    private void frame(Depot depot) {
        Identifier id = new Identifier(depot.key.substring(5));
        Predicate<ItemStack> exemplar = stack -> Registries.ITEM.getId(stack.getItem()).equals(id) && !stack.hasNbt() && stack.getMaxCount() > 1 && stack.getCount() > 1;
        int[] slots = get(() -> new int[] {
            material(stack -> stack.isOf(Items.ITEM_FRAME)),
            personal().entrySet().stream().filter(entry -> SlotUtils.isMain(entry.getKey()) && exemplar.test(entry.getValue()))
                .mapToInt(Map.Entry::getKey).findFirst().orElse(-1)
        });
        if (slots[0] == -1) return;
        if (slots[1] == -1) throw new Skip("falta um item comum sobrando no inventário principal");

        Face face = attach(depot, slots[0], candidate -> true, () -> {});
        Supplier<ItemFrameEntity> placed = () -> mc.world.getEntitiesByClass(ItemFrameEntity.class, new Box(face.pos()),
            entity -> entity.getHorizontalFacing() == face.side).stream().findFirst().orElse(null);
        if (!until(() -> placed.get() != null, 40)) throw new Skip("a moldura não apareceu");

        requireEmptyCarry();
        swapWithCarry(slots[1]);
        run(() -> {
            ItemFrameEntity frame = placed.get();
            if (frame == null || !frame.getHeldItemStack().isEmpty() || !exemplar.test(mc.player.getInventory().getStack(carry))) throw new Skip("a moldura mudou");
            look(frame.getBoundingBox().getCenter());
            withCarryInHand(() -> mc.interactionManager.interactEntity(mc.player, frame, Hand.MAIN_HAND));
        });
        boolean shown = until(() -> placed.get() != null && !placed.get().getHeldItemStack().isEmpty(), 40);
        swapWithCarry(slots[1]);
        if (!shown) throw new Skip("o item não entrou na moldura");
    }

    // Reporting

    private void skip(String reason) {
        skipped.merge(reason, 1, Integer::sum);
    }

    private void skip(Depot depot, String reason) {
        depots.remove(depot);
        skip(reason);
    }

    private static Map<String, String> portugueseNames() {
        Map<String, String> translations = new HashMap<>();
        for (String namespace : mc.getResourceManager().getAllNamespaces()) {
            for (Resource resource : mc.getResourceManager().getAllResources(new Identifier(namespace, "lang/pt_br.json"))) {
                try (Reader reader = resource.getReader()) {
                    JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                    json.entrySet().forEach(entry -> {
                        if (entry.getValue().isJsonPrimitive()) translations.put(entry.getKey(), entry.getValue().getAsString());
                    });
                } catch (IOException | RuntimeException e) {
                    MeteorClient.LOG.warn("Could not read pt_br names of {}", namespace, e);
                }
            }
        }

        Map<String, String> names = new HashMap<>();
        for (Item item : Registries.ITEM) {
            String name = translations.get(item.getTranslationKey());
            if (name != null) names.put(Registries.ITEM.getId(item).toString(), name);
        }
        return names;
    }

    // Thread plumbing

    private void check() {
        if (stopReason != null) throw new Stop(stopReason);
    }

    private <T> T get(Supplier<T> task) {
        try {
            return mc.submit(() -> {
                check();
                return task.get();
            }).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw e;
        }
    }

    private void run(Runnable task) {
        get(() -> {
            task.run();
            return null;
        });
    }

    private void waitTicks(int amount) {
        synchronized (tickLock) {
            long until = ticks + amount;
            while (ticks < until && stopReason == null) {
                try {
                    tickLock.wait();
                } catch (InterruptedException e) {
                    throw new Stop("interrompido");
                }
            }
        }
        check();
    }

    private boolean until(BooleanSupplier condition, int timeout) {
        for (int i = 0; i < timeout; i++) {
            if (get(condition::getAsBoolean)) return true;
            waitTicks(1);
        }
        return false;
    }
}
