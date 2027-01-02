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
import meteordevelopment.meteorclient.systems.modules.player.AutoEat;
import meteordevelopment.meteorclient.systems.modules.player.AutoGap;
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
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.mob.ShulkerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.*;
import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.util.Rarity;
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
import java.util.function.Consumer;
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
        /** True once its mark was read from the world or confirmed after writing it. */
        boolean marked;
        boolean used;
    }

    /** What the signs and frames of a storage say, or why it must be left alone. */
    private record Reading(String veto, Labels.Sign mark) {}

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
    /** The empty hotbar slot that carries one stack, or -1 when only direct deposits are possible. */
    private int carry;

    // What the round is doing right now.
    private boolean started;
    private boolean sneaking;
    private boolean awaitingMenu;
    /** The one menu this round opened and still holds. */
    private ScreenHandler menu;
    private int revision;
    private int syncedId;
    private BlockPos expectedSign;
    private SignBlockEntity editedSign;
    private IBaritone baritone;
    private Goal goal;
    private Runnable restoreBaritone;

    private Labels labels;
    private Planner planner;
    private final List<Depot> depots = new ArrayList<>();
    /** Every storage slot of the backpack as last read, and the same slots of its open menu. */
    private List<ItemStack> bag;
    private List<Slot> bagSlots = List.of();
    private Set<Integer> reserved = Set.of();
    /** The inventory slot of the backpack, or -1 for the worn one. */
    private int bagSlot = -1;
    /** That backpack as first read, which every later opening has to match. */
    private ItemStack bagIdentity;
    /** The frame this round has just placed and not filled yet, which says nothing so far. */
    private ItemFrameEntity emptyFrame;
    /** The sign and the frame face of the round's own marks still being made. */
    private BlockPos ownSign;
    private Face framePlace;
    private final Map<String, Integer> skipped = new LinkedHashMap<>();
    private int moved, signs;

    OrganizerRun(StorageOrganizer module) {
        this.module = module;
    }

    // Client thread

    /** Why something else would move or use items during a round, or null. */
    private static String conflict() {
        // These modules move, use or drop items, or answer the sign editor on their own.
        for (Class<? extends Module> other : List.of(AutoSign.class, AutoReplenish.class, AutoArmor.class, AutoTotem.class, Offhand.class, AutoEat.class, AutoGap.class)) {
            if (Modules.get().isActive(other)) return "desligue o " + Modules.get().get(other).name;
        }
        if (Modules.get().get(InventoryTweaks.class).movesItemsByItself()) return "desligue o auto-steal, o auto-dump e o auto-drop do inventory-tweaks";
        return null;
    }

    /** Checks the starting conditions and takes the snapshot the round is held to. */
    private void start() {
        if (mc.player == null || mc.world == null) throw new IllegalStateException("fora de um mundo");
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) throw new IllegalStateException("feche o menu aberto");
        if (!mc.interactionManager.getCurrentGameMode().isSurvivalLike()) throw new IllegalStateException("só funciona no modo sobrevivência");
        if (!mc.player.currentScreenHandler.getCursorStack().isEmpty()) throw new IllegalStateException("há um item no cursor");
        if (mc.player.isSneaking() || mc.player.hasVehicle()) throw new IllegalStateException("fique de pé, sem agachar nem montar");
        String conflict = conflict();
        if (conflict != null) throw new IllegalStateException(conflict);

        baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (baritoneBusy()) throw new IllegalStateException("o Baritone já está em uso");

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

        carry = -1;
        boolean free = false;
        for (int i = 0; i < 9; i++) {
            if (!inventory.getStack(i).isEmpty() || ModCompat.isLocked(i)) continue;
            free = true;
            if (carry == -1 && i != inventory.selectedSlot) carry = i;
        }
        if (!free) throw new IllegalStateException("deixe uma vaga vazia na barra rápida");

        for (int i = 0; i < inventory.size(); i++) {
            boolean excluded = SlotUtils.isHotbar(i) ? excludeHotbar : SlotUtils.isArmor(i) ? excludeEquipped : i == PlayerInventory.OFF_HAND_SLOT && excludeOffhand;
            if (i != carry && (excluded || ModCompat.isLocked(i))) {
                protectedSlots.add(i);
                protectedStacks.put(i, inventory.getStack(i).copy());
            }
        }

        labels = new Labels(portugueseNames());
        planner = new Planner(stack -> Labels.keys(stack, Labels::category),
            key -> labels.lines(key, 1, mc.textRenderer::getWidth) != null);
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
        else if (menu != null && mc.player.currentScreenHandler != menu) stop("o menu mudou");
        else if (conflict() != null) stop(conflict());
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

    private boolean baritoneBusy() {
        return baritone.getPathingBehavior().isPathing()
            || baritone.getPathingControlManager().mostRecentInControl().map(control -> control.isActive()).orElse(false);
    }

    private boolean isOwnScreen(Screen screen) {
        if (!(screen instanceof HandledScreen<?> handled) || handled.getScreenHandler() == mc.player.playerScreenHandler) return false;
        return awaitingMenu || handled.getScreenHandler() == menu;
    }

    private boolean movementPressed() {
        var options = mc.options;
        for (KeyBinding key : new KeyBinding[] {options.forwardKey, options.backKey, options.leftKey, options.rightKey, options.jumpKey, options.attackKey, options.useKey}) {
            if (key.isPressed()) return true;
        }
        return !sneaking && options.sneakKey.isPressed();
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

    /** The first frame to show up on the clicked face is the round's; another one there ends the round. */
    void onEntityAdded(Entity entity) {
        if (framePlace == null || !(entity instanceof ItemFrameEntity frame)
            || !frame.getDecorationBlockPos().equals(framePlace.pos()) || frame.getHorizontalFacing() != framePlace.side) return;
        if (emptyFrame == null) emptyFrame = frame;
        else stop("apareceu outra moldura");
    }

    void onEntityRemoved(Entity entity) {
        if (entity == emptyFrame) stop("a moldura mudou");
    }

    /** Takes the editor of the sign the round just placed. Any other editor is left alone, which stops the round. */
    boolean onScreen(Screen screen) {
        if (expectedSign == null || !(screen instanceof AbstractSignEditScreen)) return false;
        AbstractSignEditScreenAccessor editor = (AbstractSignEditScreenAccessor) screen;
        // The sign was placed facing the player, so the server asks for its front.
        if (!editor.getSign().getPos().equals(expectedSign) || !editor.isFront()) return false;
        editedSign = editor.getSign();
        expectedSign = null;
        return true;
    }

    /** Lets go of the keys, the path and the menu the round holds, and of nothing else. */
    void cleanup() {
        stopWalking();
        if (mc.player == null || !started) return;

        if (sneaking) mc.options.sneakKey.setPressed(false);
        sneaking = false;
        if (menu != null && mc.player.currentScreenHandler == menu) mc.player.closeHandledScreen();
        menu = null;
        awaitingMenu = false;
        expectedSign = null;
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
            ItemStack carried = carry < 0 ? ItemStack.EMPTY : mc.player.getInventory().getStack(carry);
            module.info("%s. Depósitos usados: %d. Pilhas movidas: %d. Placas: %d. Pendentes: %d.", outcome,
                depots.stream().filter(depot -> depot.used).count(), moved, signs, pending());
            if (!carried.isEmpty()) module.info("A pilha em trânsito (%s) ficou na vaga %d da barra.", carried.getName().getString(), carry + 1);
            long stranded = carry >= 0 ? 0 : sources().stream().filter(source -> !source.staysInReach()).count();
            if (stranded > 0) module.info("Sem vaga de transporte livre na barra: %d pilhas pendentes não puderam ser levadas.", stranded);
            long kept = bag == null || fromBackpack ? 0 : bag.stream().filter(stack -> !stack.isEmpty()).count();
            if (kept > 0) module.info("Na mochila, sem retirar: %d pilhas.", kept);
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
        if (ModCompat.hasBackpackMod()) {
            try {
                readBackpack();
            } catch (Skip e) {
                bag = null;
                skip("mochila não lida: " + e.getMessage());
            }
        }

        run(() -> {
            List<ItemStack> allowed = new ArrayList<>(personal().values());
            bagSources().forEach(source -> allowed.add(source.stack));
            planner.assign(depots, allowed);
        });

        for (Depot depot : new ArrayList<>(depots)) {
            if (!get(() -> depot.fresh)) continue;
            try {
                label(depot);
                depot.used = true;
            } catch (Skip e) {
                // Without a confirmed sign nothing goes in or out.
                if (!depot.marked) run(() -> depot.key = null);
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
                Reading reading = read(depot);
                if (reading.veto != null) {
                    skip(reading.veto);
                    continue;
                }
                if (reading.mark != null) {
                    depot.key = reading.mark.key();
                    depot.ordinal = reading.mark.ordinal();
                    depot.marked = true;
                }
                depots.add(depot);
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

    private Reading read(Depot depot) {
        for (BlockPos pos : halves(depot)) {
            for (Direction direction : Direction.values()) {
                if (!loaded(pos.offset(direction))) return new Reading("entorno não carregado", null);
            }
            BlockState state = mc.world.getBlockState(pos);
            if (state.getBlock() != depot.block) return new Reading("o bloco mudou", null);
            BlockPos pair = otherHalf(state, pos);
            BlockPos expected = depot.other == null ? null : pos.equals(depot.pos) ? depot.other : depot.pos;
            if (!Objects.equals(pair, expected)) return new Reading("o par do baú duplo mudou", null);
            for (Property<?> property : state.getProperties()) {
                if (property.getName().equals("lock") && state.get(property).toString().equalsIgnoreCase("locked")) return new Reading("baú trancado", null);
            }
        }

        List<Labels.Sign> read = new ArrayList<>();
        List<ItemStack> framed = new ArrayList<>();
        for (BlockPos pos : halves(depot)) {
            for (Direction direction : Direction.values()) {
                BlockPos at = pos.offset(direction);
                if (!isAttachedSign(mc.world.getBlockState(at), direction)) continue;
                if (!(mc.world.getBlockEntity(at) instanceof SignBlockEntity sign)) return new Reading("placa ilegível", null);

                Labels.Sign front = labels.read(lines(sign, true));
                Labels.Sign back = labels.read(lines(sign, false));
                if (front == null && back == null) {
                    if (at.equals(ownSign)) continue;
                    return new Reading("placa em branco", null);
                }
                read.add(front);
                read.add(back);
            }
            for (ItemFrameEntity frame : mc.world.getEntitiesByClass(ItemFrameEntity.class, new Box(pos).expand(1), frame ->
                (frame != emptyFrame || !frame.getHeldItemStack().isEmpty()) && frame.getDecorationBlockPos().offset(frame.getHorizontalFacing().getOpposite()).equals(pos))) {
                framed.add(frame.getHeldItemStack());
            }
        }

        Labels.Sign mark = labels.combine(read, framed, Labels::category);
        if (mark != null && mark.key().equals(Labels.IGNORE)) return new Reading("marcado com [ignorar]", null);
        if (mark != null && mark.key().equals(Labels.UNKNOWN)) return new Reading("sinalização não reconhecida ou conflitante", null);
        return new Reading(null, mark);
    }

    /** Stops the round unless the storage is still the one read, with the mark it is expected to have. */
    private void verify(Depot depot) {
        Reading reading = read(depot);
        if (reading.veto != null) throw new Stop(reading.veto);
        Labels.Sign expected = depot.marked ? new Labels.Sign(depot.key, depot.ordinal) : null;
        if (!Objects.equals(reading.mark, expected)) throw new Stop("a sinalização mudou");
    }

    /** {@link #verify}, plus the storage still in view and within reach: checked in the tick of every action. */
    private void requireTarget(Depot depot) {
        verify(depot);
        if (hit(mc.player.getEyePos(), depot) == null) throw new Stop("o depósito saiu do alcance");
    }

    private static boolean loaded(BlockPos pos) {
        return mc.world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private static List<BlockPos> halves(Depot depot) {
        return depot.other == null ? List.of(depot.pos) : List.of(depot.pos, depot.other);
    }

    private static boolean isAttachedSign(BlockState state, Direction fromStorage) {
        Block block = state.getBlock();
        if (block instanceof WallSignBlock) return state.get(WallSignBlock.FACING) == fromStorage;
        // Hangs from the blocks at its two ends, across the direction it faces.
        if (block instanceof WallHangingSignBlock) return fromStorage.getAxis().isHorizontal() && fromStorage.getAxis() != state.get(WallHangingSignBlock.FACING).getAxis();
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
                if (loaded(feet) && standable(feet) && worksFrom(feet, sees)) goals.add(new GoalBlock(feet.toImmutable()));
            }
            if (goals.isEmpty()) throw new Skip("sem lugar seguro de onde alcançar");
            if (baritoneBusy()) throw new Stop("o Baritone já está em uso");

            Settings settings = BaritoneAPI.getSettings();
            List<Runnable> restore = new ArrayList<>();
            set(restore, settings.allowBreak, false);
            set(restore, settings.allowBreakAnyway, new ArrayList<>());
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
            List<Block> avoid = new ArrayList<>(settings.blocksToAvoid.value);
            for (Block block : Registries.BLOCK) {
                // Baritone takes a modded chest for passable, as it is not a full cube, and gets stuck on it.
                if (triggers(block) || StorageOrganizer.isSupported(block)) avoid.add(block);
            }
            set(restore, settings.blocksToAvoid, avoid);
            restoreBaritone = () -> restore.forEach(Runnable::run);
            goal = new GoalComposite(goals.toArray(Goal[]::new));
            baritone.getCustomGoalProcess().setGoalAndPath(goal);
        });

        try {
            int[] idle = {0};
            boolean arrived = until(() -> {
                var process = baritone.getCustomGoalProcess();
                var control = baritone.getPathingControlManager().mostRecentInControl();
                if (control.isPresent() && control.get().isActive() && control.get() != process || process.getGoal() != null && process.getGoal() != goal) {
                    throw new Stop("outro módulo assumiu o Baritone");
                }
                var path = baritone.getPathingBehavior().getPath();
                if (path.isPresent() && path.get().positions().stream().anyMatch(this::hazard)) throw new Skip("o caminho não é seguro");
                if (sees.test(mc.player.getEyePos()) && mc.player.isOnGround()) return true;
                idle[0] = baritone.getPathingBehavior().isPathing() || baritone.getPathingBehavior().getInProgress().isPresent() ? 0 : idle[0] + 1;
                if (idle[0] > 40) throw new Skip("sem caminho seguro");
                return false;
            }, 20 * 30);
            if (!arrived) throw new Skip("o caminho demorou demais");
        } finally {
            if (stopReason == null) {
                run(this::stopWalking);
                until(() -> mc.player.isOnGround() && mc.player.getVelocity().horizontalLengthSquared() < 1e-4, 20);
            }
        }
    }

    /** Cancels the route only while it is still this round's, and puts the settings back. */
    private void stopWalking() {
        if (restoreBaritone == null) return;
        var process = baritone.getCustomGoalProcess();
        if (process.getGoal() == goal && baritone.getPathingControlManager().mostRecentInControl().map(control -> control == process).orElse(true)) {
            baritone.getPathingBehavior().cancelEverything();
        }
        restoreBaritone.run();
        restoreBaritone = null;
    }

    private static boolean triggers(Block block) {
        return block instanceof DoorBlock || block instanceof FenceGateBlock || block instanceof TrapdoorBlock
            || block instanceof AbstractPressurePlateBlock || block instanceof TripwireBlock;
    }

    private static <T> void set(List<Runnable> restore, Settings.Setting<T> setting, T value) {
        T before = setting.value;
        restore.add(() -> setting.value = before);
        setting.value = value;
    }

    private boolean hazard(BlockPos pos) {
        if (!loaded(pos)) return true;
        Block block = mc.world.getBlockState(pos).getBlock();
        Block below = mc.world.getBlockState(pos.down()).getBlock();
        return !mc.world.getFluidState(pos).isEmpty() || !mc.world.getFluidState(pos.down()).isEmpty() || triggers(block)
            || block instanceof AbstractFireBlock || block instanceof SweetBerryBushBlock || block instanceof CobwebBlock
            || block == Blocks.POWDER_SNOW || below == Blocks.MAGMA_BLOCK || below instanceof CampfireBlock || below instanceof CactusBlock;
    }

    // Menus

    private BlockHitResult hit(Vec3d eye, Depot depot) {
        BlockHitResult hit = hit(eye, depot.pos, null);
        return hit != null || depot.other == null ? hit : hit(eye, depot.other, null);
    }

    private void requireEmptyCarry() {
        run(() -> {
            if (!mc.player.getInventory().getStack(carry).isEmpty()) throw new Stop("a vaga de transporte foi ocupada");
        });
    }

    /**
     * Acts with an empty hotbar slot in hand, or the carried stack when there is none: a click on a
     * container without sneaking never uses it. The hand is let go of in the same tick, so that refill
     * mods never see it run out and pull another stack into it.
     */
    private void withHand(int slot, Runnable action) {
        PlayerInventory inventory = mc.player.getInventory();
        int before = inventory.selectedSlot;
        inventory.selectedSlot = slot;
        try {
            action.run();
        } finally {
            inventory.selectedSlot = before;
        }
    }

    private int emptyHandSlot() {
        for (int i = 0; i < 9; i++) {
            if (i != carry && mc.player.getInventory().getStack(i).isEmpty() && !ModCompat.isLocked(i)) return i;
        }
        if (carry < 0) throw new Stop("sem mão livre");
        return carry;
    }

    private void look(Vec3d point) {
        Vec3d delta = point.subtract(mc.player.getEyePos());
        mc.player.setYaw((float) Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90);
        mc.player.setPitch((float) -Math.toDegrees(Math.atan2(delta.y, delta.horizontalLength())));
    }

    /** The server's own rule for each storage with a lid; barrels, AE2 chests and drawers always open. */
    private boolean lidBlocked(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock) return ChestBlock.isChestBlocked(mc.world, pos);
        if (state.getBlock() instanceof ShulkerBoxBlock) {
            Box lid = ShulkerEntity.calculateBoundingBox(state.get(ShulkerBoxBlock.FACING), 0, 0.5f).offset(pos).contract(1.0E-6);
            return !mc.world.isSpaceEmpty(lid);
        }
        // Iron Chests are not ChestBlocks; a solid block above shuts their chests.
        Identifier id = Registries.BLOCK.getId(state.getBlock());
        return id.getNamespace().equals("ironchests") && id.getPath().endsWith("_chest")
            && mc.world.getBlockState(pos.up()).isSolidBlock(mc.world, pos.up());
    }

    /** Walks to a storage, opens it and waits for its full contents, which must be the ones last seen. */
    private void open(Depot depot) {
        walk(depot.pos, eye -> hit(eye, depot) != null);
        List<ItemStack> known = new ArrayList<>();
        run(() -> {
            verify(depot);
            for (BlockPos pos : halves(depot)) {
                // A blocked chest never answers, which would look like a late menu.
                if (lidBlocked(pos)) throw new Skip("a tampa está bloqueada");
            }

            BlockHitResult hit = hit(mc.player.getEyePos(), depot);
            if (hit == null) throw new Skip("sem visão do depósito");
            if (mc.player.isSneaking()) throw new Stop("você está agachado");

            known.addAll(contents(depot.slots));
            look(hit.getPos());
            expectMenu();
            withHand(emptyHandSlot(), () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit));
        });
        awaitMenu(handler -> isMenuOf(depot, handler, storageSlots(handler).size()));

        run(() -> {
            depot.slots = storageSlots(menu);
            if (!known.isEmpty()) requireUnchanged(known, depot.slots);
        });
    }

    private static List<Slot> storageSlots(ScreenHandler handler) {
        return handler.slots.stream().filter(slot -> slot.inventory != mc.player.getInventory()).toList();
    }

    private static void requireUnchanged(List<ItemStack> known, List<Slot> slots) {
        if (!same(known, contents(slots))) throw new Stop("outra pessoa mexeu no depósito");
    }

    private static boolean isMenuOf(Depot depot, ScreenHandler handler, int size) {
        String namespace = Registries.BLOCK.getId(depot.block).getNamespace();
        if (namespace.equals("ironchests")) return handler.getClass().getName().equals("tech.thatgravyboat.ironchests.common.blocks.GenericChestMenu");
        if (namespace.equals("ae2")) return handler.getClass().getName().equals("appeng.menu.implementations.SkyChestMenu");
        if (depot.block instanceof ShulkerBoxBlock) return handler.getClass() == ShulkerBoxScreenHandler.class;
        return handler.getClass() == GenericContainerScreenHandler.class && size == (depot.other == null ? 27 : 54);
    }

    private void expectMenu() {
        if (menu != null || mc.player.currentScreenHandler != mc.player.playerScreenHandler) throw new Stop("há um menu aberto");
        awaitingMenu = true;
        syncedId = -1;
    }

    /**
     * Takes the menu that answers, only if it is the one asked for: any other is left as it is. One that does
     * not arrive in time could still arrive later, so the round ends there.
     */
    private void awaitMenu(Predicate<ScreenHandler> expected) {
        boolean opened = until(() -> {
            ScreenHandler handler = mc.player.currentScreenHandler;
            if (handler == mc.player.playerScreenHandler || handler.syncId != syncedId) return false;
            if (!expected.test(handler)) throw new Stop("abriu um menu inesperado");
            menu = handler;
            awaitingMenu = false;
            return true;
        }, 60);
        if (!opened) throw new Stop("o menu não abriu a tempo");
        waitTicks(2);
        run(() -> revision = menu.getRevision());
    }

    private void close() {
        run(() -> {
            requireOpen();
            if (!menu.getCursorStack().isEmpty()) throw new Stop("há um item no cursor");
            mc.player.closeHandledScreen();
            menu = null;
        });
        waitTicks(3);
    }

    private void requireOpen() {
        if (menu == null || mc.player.currentScreenHandler != menu) throw new Stop("o menu foi fechado");
    }

    private static List<ItemStack> contents(List<Slot> slots) {
        return slots.stream().map(slot -> slot.getStack().copy()).toList();
    }

    private List<ItemStack> inventory() {
        List<ItemStack> stacks = new ArrayList<>();
        for (int i = 0; i < mc.player.getInventory().size(); i++) stacks.add(mc.player.getInventory().getStack(i).copy());
        return stacks;
    }

    private static boolean same(List<ItemStack> a, List<ItemStack> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!ItemStack.areEqual(a.get(i), b.get(i))) return false;
        }
        return true;
    }

    /**
     * One click in a storage or backpack menu. It is opened, clicked in the same tick as the last checks of
     * the block, its marks, the view and the menu, then read again: the server confirms nothing else.
     *
     * @param depot the storage clicked in, or null for the backpack
     * @param click checks the move and clicks; returns false when it did not click
     */
    private void act(Runnable open, Depot depot, BooleanSupplier click) {
        open.run();

        Supplier<List<Slot>> slots = () -> depot == null ? bagSlots : depot.slots;
        List<ItemStack> storage = new ArrayList<>();
        List<ItemStack> inventory = new ArrayList<>();
        boolean clicked = get(() -> {
            requireOpen();
            if (menu.getRevision() != revision || !menu.getCursorStack().isEmpty()) throw new Stop("outra pessoa mexeu no depósito");
            if (depot != null) requireTarget(depot);
            boolean result = click.getAsBoolean();
            // Copied now: whatever another player changes from here on must not pass for ours.
            storage.addAll(contents(slots.get()));
            inventory.addAll(inventory());
            return result;
        });
        waitTicks(2);
        close();
        if (clicked) confirm(() -> {
            open.run();
            run(() -> requireUnchanged(storage, slots.get()));
        }, inventory);
    }

    /**
     * Opens again and stops the round unless the server holds exactly what was expected. Opening compares
     * the storage with what it held before closing; a click also compares it with its own copy.
     */
    private void confirm(Runnable open, List<ItemStack> expected) {
        try {
            open.run();
        } catch (Skip e) {
            throw new Stop("não deu para conferir o último clique (" + e.getMessage() + ")");
        }
        run(() -> {
            List<ItemStack> now = inventory();
            for (int i = 0; i < now.size(); i++) {
                // Only the backpack the round opens may have rewritten its own data.
                boolean same = i == bagSlot ? ModCompat.isSameBackpack(expected.get(i), now.get(i)) : ItemStack.areEqual(expected.get(i), now.get(i));
                if (!same) throw new Stop("o servidor não confirmou o último passo");
            }
        });
        close();
    }

    private void click(int slotId, int button, SlotActionType type) {
        requireOpen();
        mc.interactionManager.clickSlot(menu.syncId, slotId, button, type, mc.player);
    }

    private static int playerSlotId(ScreenHandler handler, int inventoryIndex) {
        for (Slot slot : handler.slots) {
            if (slot.inventory == mc.player.getInventory() && slot.getIndex() == inventoryIndex) return slot.id;
        }
        throw new Stop("o menu não mostra o inventário");
    }

    // Personal items

    private boolean isSignMaterial(ItemStack stack) {
        return !stack.hasNbt() && stack.getItem() instanceof SignItem && !(stack.getItem() instanceof HangingSignItem);
    }

    private boolean isMaterial(ItemStack stack) {
        return isSignMaterial(stack) || !stack.hasNbt() && stack.isOf(Items.ITEM_FRAME);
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
            if (SlotUtils.isArmor(i) && !mc.player.playerScreenHandler.getSlot(playerSlotId(mc.player.playerScreenHandler, i)).canTakeItems(mc.player)) continue;
            stacks.put(i, stack.copy());
        }
        return stacks;
    }

    /**
     * Swaps an inventory slot with the carry slot while no container is open, only if both still hold what
     * they are expected to. The server answers only when it disagrees: see {@link #borrow}.
     */
    private void swapWithCarry(Depot depot, int inventoryIndex, ItemStack there, ItemStack carried) {
        run(() -> {
            requireTarget(depot);
            ScreenHandler handler = mc.player.playerScreenHandler;
            if (mc.player.currentScreenHandler != handler || !handler.getCursorStack().isEmpty()) throw new Stop("há um menu aberto");
            if (!ItemStack.areEqual(mc.player.getInventory().getStack(inventoryIndex), there)
                || !ItemStack.areEqual(mc.player.getInventory().getStack(carry), carried)) {
                throw new Stop("o item reservado ou a vaga de transporte mudou");
            }
            mc.interactionManager.clickSlot(handler.syncId, playerSlotId(handler, inventoryIndex), carry, SlotActionType.SWAP, mc.player);
        });
        waitTicks(3);
    }

    /** Brings a reserved stack to the carry slot and has the server confirm it before it is used. */
    private void borrow(Depot depot, int inventoryIndex, ItemStack expected) {
        swapWithCarry(depot, inventoryIndex, expected, ItemStack.EMPTY);
        confirm(() -> open(depot), get(this::inventory));
    }

    // Backpack

    /** Opens the worn backpack, else the first carried one; after the first read, only that same one. */
    private void openBackpack() {
        int[] found = {-1};
        run(() -> {
            ItemStack worn = ModCompat.wornBackpack();
            if (worn.isEmpty()) {
                for (int i = 0; i < 36 && found[0] < 0; i++) {
                    // The mod opens the first backpack it finds, so a protected one rules out the rest.
                    if (!ModCompat.isBackpack(mc.player.getInventory().getStack(i))) continue;
                    if (protectedSlots.contains(i)) throw new Skip("está em um espaço protegido");
                    found[0] = i;
                }
                if (found[0] >= 0) worn = mc.player.getInventory().getStack(found[0]);
            }
            if (bag != null && (found[0] != bagSlot || !ModCompat.isSameBackpack(worn, bagIdentity))) throw new Stop("a mochila foi trocada ou mudou de lugar");
            if (worn.isEmpty()) throw new Skip("não há mochila");
            if (ModCompat.hasUpgrades(worn)) throw new Skip("tem melhorias instaladas");
        });

        List<ItemStack> known = new ArrayList<>();
        run(() -> {
            bagSlot = found[0];
            known.addAll(contents(bagSlots));
            expectMenu();
            ModCompat.openBackpack(bagSlot < 0 ? null : bagSlot);
        });
        awaitMenu(handler -> handler.getClass().getName().equals("com.tiviacz.travelersbackpack.inventory.menu.BackpackItemMenu")
            && ModCompat.openedSlot(handler) == bagSlot
            && ModCompat.isSameBackpack(ModCompat.openedBackpack(handler), bagIdentity == null ? bagStack() : bagIdentity));
        run(() -> {
            Set<Integer> now = ModCompat.reservedSlots(menu);
            if (bag != null && !now.equals(reserved)) throw new Stop("os espaços reservados da mochila mudaram");
            reserved = now;
            bagSlots = menu.slots.stream().filter(slot -> slot.getClass().getSimpleName().equals("BackpackSlotItemHandler")).toList();
            if (!known.isEmpty()) requireUnchanged(known, bagSlots);
        });
    }

    private ItemStack bagStack() {
        return bagSlot < 0 ? ModCompat.wornBackpack() : mc.player.getInventory().getStack(bagSlot);
    }

    private void readBackpack() {
        boolean any = get(() -> !ModCompat.wornBackpack().isEmpty()
            || mc.player.getInventory().main.stream().anyMatch(ModCompat::isBackpack));
        if (!any) return;

        openBackpack();
        run(() -> {
            bag = contents(bagSlots);
            bagIdentity = ModCompat.openedBackpack(menu).copy();
        });
        close();
        run(() -> {
            if (!ModCompat.isSameBackpack(bagStack(), bagIdentity)) throw new Stop("a mochila foi trocada ou mudou de lugar");
        });
    }

    /** Backpack stacks the player allowed the round to store. */
    private List<Source> bagSources() {
        List<Source> sources = new ArrayList<>();
        if (bag == null || !fromBackpack) return sources;
        for (int i = 0; i < bagSlots.size(); i++) {
            ItemStack stack = bagSlots.get(i).getStack();
            if (!reserved.contains(i) && !stack.isEmpty() && bagSlots.get(i).canTakeItems(mc.player)) sources.add(new Source(null, i, true, stack.copy()));
        }
        return sources;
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
            // Nothing leaves a storage without a confirmed mark.
            if (!depot.marked) continue;
            for (int i = 0; i < depot.slots.size(); i++) {
                ItemStack stack = depot.slots.get(i).getStack();
                if (!stack.isEmpty() && !planner.accepts(depot, stack) && depot.slots.get(i).canTakeItems(mc.player)) sources.add(new Source(depot, i, false, stack.copy()));
            }
        }
        sources.addAll(bagSources());
        personal().forEach((i, stack) -> sources.add(new Source(null, i, false, stack)));
        return sources;
    }

    private void move() {
        Set<String> failed = new HashSet<>();
        while (true) {
            Source next = get(() -> {
                for (Source source : sources()) {
                    // Without a carry slot only the direct deposits can be made.
                    if (failed.contains(id(source)) || carry < 0 && !source.staysInReach()) continue;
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
                if (carry >= 0 && !get(() -> mc.player.getInventory().getStack(carry).isEmpty())) throw new Stop("não deu para entregar a pilha em trânsito");
            }
        }
    }

    private static String id(Source source) {
        return (source.depot != null ? source.depot.pos.toShortString() : source.backpack ? "backpack" : "player") + ":" + source.index;
    }

    private void move(Source source) {
        if (source.depot != null || source.backpack) {
            Runnable open = source.backpack ? this::openBackpack : () -> open(source.depot);
            requireEmptyCarry();
            act(open, source.depot, () -> {
                Slot slot = (source.backpack ? bagSlots : source.depot.slots).get(source.index);
                if (!mc.player.getInventory().getStack(carry).isEmpty()) throw new Stop("a vaga de transporte foi ocupada");
                if (!ItemStack.areEqual(slot.getStack(), source.stack) || !slot.canTakeItems(mc.player) || source.backpack && reserved.contains(source.index)) {
                    throw new Stop("a origem mudou");
                }
                click(slot.id, carry, SlotActionType.SWAP);
                return true;
            });
            if (source.depot != null) source.depot.used = true;
            deliver(source.stack, source.depot);
        }
        else if (source.staysInReach()) {
            Depot depot = get(() -> destinations(source.stack, null).stream().filter(d -> Planner.room(d.slots, source.stack) > 0).findFirst().orElse(null));
            if (depot == null) throw new Skip("sem espaço");
            if (transfer(source.index, source.stack, depot) == 0) throw new Skip("o depósito não aceitou o item");
        }
        else {
            // A container menu has no armor or offhand slots, so the piece travels through the carry slot.
            // It stays on until a destination that takes all of it is in reach and confirmed.
            Depot depot = null;
            for (Depot candidate : get(() -> destinations(source.stack, null).stream().filter(d -> Planner.room(d.slots, source.stack) >= source.stack.getCount()).toList())) {
                open(candidate);
                boolean room = get(() -> Planner.room(candidate.slots, source.stack) >= source.stack.getCount());
                close();
                if (room) {
                    depot = candidate;
                    break;
                }
            }
            if (depot == null) throw new Skip("sem espaço");
            requireEmptyCarry();
            borrow(depot, source.index, source.stack);
            if (transfer(carry, source.stack, depot) != source.stack.getCount()) throw new Stop("o destino não recebeu a pilha inteira");
        }
        moved++;
    }

    /** Stores the whole carried stack, filling the destinations in order. */
    private void deliver(ItemStack stack, Depot from) {
        int left = stack.getCount();
        for (Depot depot : get(() -> destinations(stack, from))) {
            if (left == 0) return;
            if (get(() -> Planner.room(depot.slots, stack)) == 0) continue;
            left -= transfer(carry, stack.copyWithCount(left), depot);
        }
        if (left > 0) throw new Stop("o destino não recebeu a pilha inteira");
    }

    /** Quick moves a player slot into a storage. Returns the amount stored. */
    private int transfer(int index, ItemStack stack, Depot depot) {
        int[] stored = {0};
        act(() -> open(depot), depot, () -> {
            if (!ItemStack.areEqual(mc.player.getInventory().getStack(index), stack)) throw new Stop("o item de origem mudou");
            if (Planner.room(depot.slots, stack) == 0) return false;
            click(playerSlotId(menu, index), 0, SlotActionType.QUICK_MOVE);
            stored[0] = stack.getCount() - mc.player.getInventory().getStack(index).getCount();
            return true;
        });
        if (stored[0] > 0) depot.used = true;
        return stored[0];
    }

    private int pending() {
        return sources().size();
    }

    // Signs and frames

    /** A stack picked to be used, as it was when picked: borrowing it requires it unchanged. */
    private record Reserved(int slot, ItemStack stack) {}

    private Reserved material(Predicate<ItemStack> wanted) {
        for (int i = SlotUtils.MAIN_START; i <= SlotUtils.MAIN_END; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!protectedSlots.contains(i) && wanted.test(stack)) return new Reserved(i, stack.copy());
        }
        return null;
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
                if (!mc.world.getBlockState(at).isAir() || !mc.world.getOtherEntities(mc.player, new Box(at)).isEmpty()) continue;
                boolean taken = Arrays.stream(Direction.values()).anyMatch(direction -> {
                    BlockState near = mc.world.getBlockState(at.offset(direction));
                    // Redstone parts, and the space a neighboring shulker box opens into.
                    return near.getBlock() instanceof ObserverBlock || near.getBlock() instanceof RedstoneWireBlock || near.getBlock() instanceof AbstractRedstoneGateBlock
                        || near.getBlock() instanceof ShulkerBoxBlock && near.get(ShulkerBoxBlock.FACING) == direction.getOpposite();
                });
                if (!taken) faces.add(face);
            }
        }
        return faces;
    }

    /** Walks to the first usable face and uses the material slot on it, sneaking, as a player would. */
    private Face attach(Depot depot, Reserved material, Predicate<Face> usable, Consumer<Face> beforeClick) {
        for (Face face : get(() -> faces(depot).stream().filter(usable).toList())) {
            try {
                walk(face.support, eye -> hit(eye, face.support, face.side) != null);
            } catch (Skip e) {
                continue;
            }

            requireEmptyCarry();
            borrow(depot, material.slot, material.stack);
            run(() -> {
                sneaking = true;
                mc.options.sneakKey.setPressed(true);
            });
            waitTicks(3);
            // A conflict from here on ends the round with no further click: cleanup lets go of the key.
            run(() -> {
                verify(depot);
                BlockHitResult hit = hit(mc.player.getEyePos(), face.support, face.side);
                if (hit == null) throw new Stop("o depósito saiu do alcance");
                // The walk and the borrow took time: the face must still pass what chose it.
                if (!faces(depot).contains(face) || !usable.test(face) || !ItemStack.areEqual(mc.player.getInventory().getStack(carry), material.stack)) {
                    throw new Stop("a face ou o material mudou");
                }
                look(hit.getPos());
                beforeClick.accept(face);
                withHand(carry, () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit));
            });
            waitTicks(3);
            run(() -> {
                mc.options.sneakKey.setPressed(false);
                sneaking = false;
            });
            putBack(depot, material);
            return face;
        }
        throw new Skip("sem face livre e alcançável");
    }

    /** Returns what is left of a borrowed stack to its slot, and nothing else. */
    private void putBack(Depot depot, Reserved borrowed) {
        ItemStack left = get(() -> mc.player.getInventory().getStack(carry).copy());
        if (left.isEmpty()) return;
        if (!ItemStack.canCombine(left, borrowed.stack)) throw new Stop("a vaga de transporte foi ocupada");
        swapWithCarry(depot, borrowed.slot, ItemStack.EMPTY, left);
    }

    /** Reads the inventory back from the server after placing something on the storage. */
    private void confirmPlaced(Depot depot) {
        confirm(() -> open(depot), get(this::inventory));
    }

    private void label(Depot depot) {
        if (carry < 0) throw new Skip("sem vaga de transporte na barra rápida");
        String[] lines = get(() -> labels.lines(depot.key, depot.ordinal, mc.textRenderer::getWidth));
        if (lines == null) throw new Skip("o nome não cabe na placa");
        Reserved sign = get(() -> material(this::isSignMaterial));
        if (sign == null) throw new Skip("falta uma placa no inventário principal");

        Face face;
        try {
            face = attach(depot, sign,
                candidate -> Blocks.OAK_WALL_SIGN.getDefaultState().with(WallSignBlock.FACING, candidate.side).canPlaceAt(mc.world, candidate.pos()),
                placing -> {
                    expectedSign = placing.pos();
                    ownSign = placing.pos();
                    editedSign = null;
                });

            if (!until(() -> editedSign != null, 40)) throw new Skip("o editor da placa não abriu em " + face.pos().toShortString());
        } finally {
            run(() -> expectedSign = null);
        }

        Face placed = face;
        run(() -> {
            if (!(mc.world.getBlockState(placed.pos()).getBlock() instanceof WallSignBlock) || mc.world.getBlockState(placed.pos()).get(WallSignBlock.FACING) != placed.side) {
                throw new Stop("a placa nova não está onde foi colocada");
            }
            requireTarget(depot);
            if (mc.world.getBlockEntity(placed.pos()) != editedSign) throw new Stop("a placa nova foi trocada");
            if (hit(mc.player.getEyePos(), placed.pos(), null) == null) throw new Stop("a placa nova saiu do alcance");
            mc.player.networkHandler.sendPacket(new UpdateSignC2SPacket(placed.pos(), true, lines[0], lines[1], lines[2], lines[3]));
        });
        boolean written = until(() -> mc.world.getBlockEntity(placed.pos()) instanceof SignBlockEntity entity
            && lines(entity, true).equals(List.of(lines)), 60);
        if (!written) throw new Skip("placa colocada sem texto confirmado em " + placed.pos().toShortString());
        run(() -> {
            depot.marked = true;
            ownSign = null;
        });
        signs++;
        confirmPlaced(depot);

        if (frames && depot.key.startsWith("item:")) {
            try {
                frame(depot);
            } catch (Skip e) {
                skip("sem moldura: " + e.getMessage());
            } finally {
                run(() -> {
                    framePlace = null;
                    emptyFrame = null;
                });
            }
        }
    }

    /** Shows one common item of the label in a frame on a second face. The sign is enough without it. */
    private void frame(Depot depot) {
        Identifier id = new Identifier(depot.key.substring(5));
        Predicate<ItemStack> exemplar = stack -> Registries.ITEM.getId(stack.getItem()).equals(id) && !stack.hasNbt()
            && stack.getRarity() == Rarity.COMMON && !stack.isDamageable() && stack.getMaxCount() > 1 && stack.getCount() > 1;
        Reserved material = get(() -> material(stack -> !stack.hasNbt() && stack.isOf(Items.ITEM_FRAME)));
        if (material == null) return;
        Reserved item = get(() -> personal().entrySet().stream()
            .filter(entry -> SlotUtils.isMain(entry.getKey()) && exemplar.test(entry.getValue()))
            .map(entry -> new Reserved(entry.getKey(), entry.getValue()))
            .findFirst().orElse(null));
        if (item == null) throw new Skip("falta um item comum sobrando no inventário principal");

        Face face = attach(depot, material, candidate -> true, placing -> framePlace = placing);
        if (!until(() -> emptyFrame != null, 40)) throw new Skip("a moldura não apareceu");

        ItemFrameEntity frame = get(() -> emptyFrame);
        requireEmptyCarry();
        borrow(depot, item.slot, item.stack);
        run(() -> {
            requireTarget(depot);
            // Just read back from the server: a frame that cost none of ours is someone else's.
            if (mc.player.getInventory().getStack(material.slot).getCount() != material.stack.getCount() - 1) {
                throw new Stop("a moldura nova não é sua");
            }
            if (frame.isRemoved() || !frame.getHeldItemStack().isEmpty() || !ItemStack.areEqual(mc.player.getInventory().getStack(carry), item.stack)) {
                throw new Stop("a moldura mudou");
            }
            if (!mc.player.canSee(frame) || mc.player.distanceTo(frame) > mc.interactionManager.getReachDistance()) throw new Stop("a moldura saiu do alcance");
            look(frame.getBoundingBox().getCenter());
            withHand(carry, () -> mc.interactionManager.interactEntity(mc.player, frame, Hand.MAIN_HAND));
        });
        boolean shown = until(() -> !frame.isRemoved() && frame.getHeldItemStack().isOf(item.stack.getItem()), 40);
        // An empty frame marks nothing the round can rely on.
        if (!shown) throw new Stop("o item não entrou na moldura");
        putBack(depot, item);
        confirmPlaced(depot);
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
