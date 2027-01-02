/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import meteordevelopment.meteorclient.events.packets.ContainerSlotUpdateEvent;
import meteordevelopment.meteorclient.events.packets.InventoryEvent;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.GuiThemes;
import meteordevelopment.meteorclient.gui.themes.meteor.MeteorGuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WHorizontalList;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.renderer.Renderer2D;
import meteordevelopment.meteorclient.renderer.text.TextRenderer;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.misc.InventoryTweaks;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Identifier;
import net.minecraft.world.GameMode;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class TrinketSwap extends Module {
    private static final int TIMEOUT = 60, NOTICE_TIME = 60, WARNING_TIME = 120;
    private static final String[] NAMES = {"Mining", "XP farm", "Survival"};
    private static final String[] HUD_NAMES = {"Mineração", "Farm de XP", "Sobrevivência"};
    /** Item data the game rewrites on its own, so it does not tell two copies apart. */
    private static final String[] VOLATILE_DATA = {"CanApplyBonus", "isActivated", "HasFarted"};

    /** The three outfits of the Engrenagem quest book. */
    private static final List<List<Piece>> BOOK = List.of(
        List.of(
            new Piece("hand/glove/0", "artifacts:digging_claws", null),
            new Piece("offhand/glove/0", "artifacts:pickaxe_heater", null),
            new Piece("chest/necklace/0", "artifacts:lucky_scarf", null)
        ),
        List.of(
            new Piece("hand/glove/0", "artifacts:golden_hook", null),
            new Piece("head/hat/0", "artifacts:superstitious_hat", null)
        ),
        List.of(
            new Piece("chest/necklace/0", "artifacts:cross_necklace", null),
            new Piece("legs/belt/0", "artifacts:crystal_heart", null)
        )
    );

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    @SuppressWarnings("unused")
    private final Setting<Keybind> nextSet = sgGeneral.add(new KeybindSetting.Builder()
        .name("next-set")
        .description("Wears the next set with the inventory closed.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_R))
        .action(this::swap)
        .build()
    );

    private final List<List<Piece>> sets = new ArrayList<>(BOOK);
    private final boolean trinkets = FabricLoader.getInstance().isModLoaded("trinkets");

    // The running swap
    private List<TrinketSwapPlan.Step<ItemStack>> steps;
    private int target, step, waited, equipped;
    private boolean sent, slotConfirmed, hotbarConfirmed;

    // Which set comes next
    private int last = -1, forced = -1;

    // Summary above the hotbar
    private int noticeTicks, highlight = -1, missingSet = -1, missingPiece = -1;
    private boolean partial;
    private String notice;

    public TrinketSwap() {
        super(Categories.Player, "trinket-swap", "Cycles three Trinkets sets with a key. Needs Trinkets.");
    }

    @Override
    public void onDeactivate() {
        if (steps != null && (step > 0 || sent)) warning("Troca interrompida. %s.", progress());

        steps = null;
        noticeTicks = 0;
        last = forced = -1;
    }

    // Starting

    private void swap() {
        if (!trinkets || !Utils.canUpdate() || mc.currentScreen != null || steps != null) return;

        String blocked = blocked();
        if (blocked != null) {
            show(-1, "Nada mudou · " + blocked, false);
            return;
        }

        int next = forced != -1 ? forced : following();
        List<Piece> set = sets.get(next);
        ScreenHandler handler = mc.player.playerScreenHandler;

        List<TrinketSwapPlan.Want<ItemStack>> wants = new ArrayList<>(set.size());
        for (Piece piece : set) wants.add(new TrinketSwapPlan.Want<>(find(handler, piece.position), piece::matches));

        var result = TrinketSwapPlan.plan(new PlayerSlots(handler), wants);

        if (result.problem() != null) {
            forced = (next + 1) % sets.size();
            show(-1, "Nada mudou · " + describe(result.problem(), set.get(result.want())), false);
            if (result.problem() == TrinketSwapPlan.Problem.Missing) {
                missingSet = next;
                missingPiece = result.want();
            }
            return;
        }

        target = next;
        steps = result.steps();
        step = waited = equipped = 0;
        sent = false;

        if (steps.isEmpty()) finish();
        else send();
    }

    /** The set after the one being worn, or the first when none is. */
    private int following() {
        if (last != -1 && wearing(last)) return (last + 1) % sets.size();

        for (int i = 0; i < sets.size(); i++) {
            if (wearing(i)) return (i + 1) % sets.size();
        }

        return 0;
    }

    private boolean wearing(int set) {
        ScreenHandler handler = mc.player.playerScreenHandler;

        return sets.get(set).stream().allMatch(piece -> {
            int slot = find(handler, piece.position);
            return slot != -1 && piece.matches(handler.getSlot(slot).getStack());
        });
    }

    private String blocked() {
        if (!mc.player.isAlive()) return "você morreu";
        if (mc.interactionManager.getCurrentGameMode() != GameMode.SURVIVAL) return "só no modo sobrevivência";
        if (!mc.isWindowFocused()) return "o jogo perdeu o foco";
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) return "outro inventário está aberto";
        if (!mc.player.currentScreenHandler.getCursorStack().isEmpty()) return "há um item no cursor";
        return null;
    }

    // Running

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (noticeTicks > 0 && mc.currentScreen == null) noticeTicks--;
        if (steps == null) return;

        String blocked = mc.currentScreen != null ? "uma tela foi aberta" : blocked();

        if (blocked != null) stop(blocked);
        else if (!sent) send();
        else if (slotConfirmed && hotbarConfirmed) advance();
        else if (++waited >= TIMEOUT) stop("o servidor não confirmou");
    }

    private void send() {
        var next = steps.get(step);
        ScreenHandler handler = mc.player.playerScreenHandler;
        Slot slot = handler.getSlot(next.slot());
        Slot hotbar = handler.getSlot(TrinketSwapPlan.HOTBAR + next.hotbar());
        PlayerSlots inventory = new PlayerSlots(handler);

        // Before the swap each slot holds what the other one will hold after it.
        if (!same(slot.getStack(), next.hotbarAfter()) || !same(hotbar.getStack(), next.slotAfter())
            || (next.borrowed() && next.hotbar() == mc.player.getInventory().selectedSlot)
            || inventory.locked(slot.id) || inventory.locked(hotbar.id)) {
            stop("o inventário mudou");
            return;
        }

        sent = true;
        slotConfirmed = hotbarConfirmed = false;
        waited = 0;

        // Sent without local prediction: the slots only change when the server says they did.
        mc.player.networkHandler.sendPacket(new ClickSlotC2SPacket(handler.syncId, handler.getRevision(), next.slot(), next.hotbar(), SlotActionType.SWAP, ItemStack.EMPTY, new Int2ObjectOpenHashMap<>()));
    }

    @EventHandler
    private void onSlotUpdate(ContainerSlotUpdateEvent event) {
        if (event.packet.getSyncId() == 0) received(event.packet.getSlot(), event.packet.getItemStack());
    }

    @EventHandler
    private void onInventory(InventoryEvent event) {
        if (event.packet.getSyncId() != 0) return;

        List<ItemStack> contents = event.packet.getContents();
        for (int i = 0; i < contents.size() && steps != null; i++) received(i, contents.get(i));
    }

    private void received(int slot, ItemStack stack) {
        if (steps == null || !sent) return;
        var current = steps.get(step);

        boolean isSlot = slot == current.slot();
        if (!isSlot && slot != TrinketSwapPlan.HOTBAR + current.hotbar()) return;

        boolean expected = same(stack, isSlot ? current.slotAfter() : current.hotbarAfter());
        if (isSlot) slotConfirmed = expected;
        else hotbarConfirmed = expected;
    }

    private void advance() {
        if (steps.get(step).equips()) equipped++;
        step++;
        sent = false;

        if (step == steps.size()) finish();
    }

    private void finish() {
        // Only claim the set once every piece is really on.
        if (!wearing(target)) {
            stop("o inventário mudou");
            return;
        }

        steps = null;
        last = target;
        forced = -1;
        show(target, null, false);
    }

    private void stop(String reason) {
        boolean nothing = step == 0 && !sent;
        String detail = nothing ? "Nada mudou · " + reason : progress() + " · " + reason;
        String stray = stray();

        steps = null;
        forced = target;
        show(-1, stray == null ? detail : detail + " · " + stray, !nothing);
        if (!nothing) highlight = target;
    }

    private String progress() {
        if (equipped == 0) return "Troca parcial · nenhuma peça confirmada";
        return "Troca parcial · " + equipped + (equipped == 1 ? " peça confirmada" : " peças confirmadas");
    }

    /** Names what an unfinished move left out of place. */
    private String stray() {
        if (step == 0 || step == steps.size() || steps.get(step).want() != steps.get(step - 1).want()) return null;

        int hotbar = steps.get(step).hotbar();
        ItemStack stack = mc.player.getInventory().getStack(hotbar);
        if (!stack.isEmpty()) return stack.getName().getString() + " na barra, espaço " + (hotbar + 1);

        ItemStack support = mc.player.playerScreenHandler.getSlot(steps.get(step).slot()).getStack();
        return support.isEmpty() ? null : support.getName().getString() + " ficou no inventário";
    }

    private String describe(TrinketSwapPlan.Problem problem, Piece piece) {
        ItemStack stack = piece.icon();
        String name = stack.isEmpty() ? piece.item : stack.getName().getString();

        return switch (problem) {
            case NoSlot -> "sem espaço de acessório para " + name;
            case Missing -> "falta " + name;
            case Ambiguous -> "há cópias diferentes de " + name;
            case Locked -> name + " está em um espaço travado";
            case Blocked -> "não é seguro mover para " + name;
            case NoRoom -> "sem espaço livre na barra para " + name;
        };
    }

    private void show(int highlight, String notice, boolean partial) {
        this.highlight = highlight;
        this.notice = notice;
        this.partial = partial;
        this.noticeTicks = notice == null ? NOTICE_TIME : WARNING_TIME;
        missingSet = missingPiece = -1;
    }

    // Slots

    private int find(ScreenHandler handler, String position) {
        for (Slot slot : handler.slots) {
            if (position.equals(TrinketSlots.position(slot))) return slot.id;
        }

        return -1;
    }

    private static NbtCompound stableData(ItemStack stack) {
        NbtCompound data = stack.hasNbt() ? stack.getNbt().copy() : new NbtCompound();
        for (String key : VOLATILE_DATA) data.remove(key);
        return data;
    }

    /** Null and the empty stack both stand for an empty slot. */
    private static boolean same(ItemStack a, ItemStack b) {
        boolean emptyA = a == null || a.isEmpty();
        boolean emptyB = b == null || b.isEmpty();
        if (emptyA || emptyB) return emptyA && emptyB;

        return a.isOf(b.getItem()) && a.getCount() == b.getCount() && stableData(a).equals(stableData(b));
    }

    private static boolean isPiece(ItemStack stack) {
        String namespace = Registries.ITEM.getId(stack.getItem()).getNamespace();
        return namespace.equals("artifacts") || namespace.equals("things");
    }

    private class PlayerSlots implements TrinketSwapPlan.Inventory<ItemStack> {
        private final ScreenHandler handler;
        private final List<Integer> worn = new ArrayList<>();

        private PlayerSlots(ScreenHandler handler) {
            this.handler = handler;

            for (Slot slot : handler.slots) {
                if (TrinketSlots.position(slot) != null) worn.add(slot.id);
            }
        }

        @Override
        public ItemStack get(int slot) {
            ItemStack stack = handler.getSlot(slot).getStack();
            return stack.isEmpty() ? null : stack.copy();
        }

        @Override
        public List<Integer> worn() {
            return worn;
        }

        @Override
        public int selected() {
            return mc.player.getInventory().selectedSlot;
        }

        @Override
        public boolean locked(int slot) {
            Slot handlerSlot = handler.getSlot(slot);
            return handlerSlot.inventory == mc.player.getInventory() && InventoryLocks.isLocked(handlerSlot.getIndex());
        }

        @Override
        public boolean movable(ItemStack item) {
            InventoryTweaks tweaks = Modules.get().get(InventoryTweaks.class);
            if (tweaks.autoDrops(item.getItem())) return false;

            return worn.isEmpty() || !TrinketSlots.changesSlots(item, handler.getSlot(worn.get(0)), mc.player);
        }

        @Override
        public boolean replaceable(ItemStack item) {
            return isPiece(item);
        }

        @Override
        public boolean canTake(int slot) {
            return handler.getSlot(slot).canTakeItems(mc.player);
        }

        @Override
        public boolean canPut(int slot, ItemStack item) {
            Slot handlerSlot = handler.getSlot(slot);
            // A stack over the limit would be split, and the rest can end up on the ground.
            return handlerSlot.canInsert(item) && item.getCount() <= handlerSlot.getMaxItemCount(item);
        }

        @Override
        public boolean same(ItemStack a, ItemStack b) {
            return TrinketSwap.same(a, b);
        }
    }

    // Sets

    private record Piece(String position, String item, NbtCompound data) {
        private boolean matches(ItemStack stack) {
            return !stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).toString().equals(item)
                && (data == null || Objects.equals(data, stableData(stack)));
        }

        private ItemStack icon() {
            ItemStack stack = Registries.ITEM.getOrEmpty(new Identifier(item)).map(ItemStack::new).orElse(ItemStack.EMPTY);
            if (!stack.isEmpty() && data != null && !data.isEmpty()) stack.setNbt(data.copy());
            return stack;
        }
    }

    private boolean saveWorn(int set) {
        List<Piece> pieces = new ArrayList<>();

        for (Slot slot : mc.player.playerScreenHandler.slots) {
            String position = TrinketSlots.position(slot);
            ItemStack stack = slot.getStack();
            if (position != null && !stack.isEmpty() && isPiece(stack)) {
                pieces.add(new Piece(position, Registries.ITEM.getId(stack.getItem()).toString(), stableData(stack)));
            }
        }

        if (pieces.isEmpty()) return false;

        sets.set(set, List.copyOf(pieces));
        last = set;
        forced = -1;
        Modules.get().save();
        return true;
    }

    @Override
    public WWidget getWidget(GuiTheme theme) {
        if (!trinkets) return theme.label("Trinkets is not installed.");

        WTable table = theme.table();
        fillTable(theme, table, null);
        return table;
    }

    private void fillTable(GuiTheme theme, WTable table, String status) {
        table.clear();

        for (int i = 0; i < sets.size(); i++) {
            table.add(theme.label(NAMES[i]));

            WHorizontalList icons = table.add(theme.horizontalList()).expandCellX().widget();
            for (Piece piece : sets.get(i)) icons.add(theme.item(piece.icon()));

            int set = i;
            WButton save = table.add(theme.button("Save worn")).widget();
            save.action = () -> {
                if (!Utils.canUpdate()) fillTable(theme, table, "Join a world to save a set.");
                else if (saveWorn(set)) fillTable(theme, table, "Saved " + NAMES[set] + ".");
                else fillTable(theme, table, "Wear Artifacts or Things pieces first.");
            };

            table.row();
        }

        if (status != null) table.add(theme.label(status));
    }

    @Override
    public NbtCompound toTag() {
        NbtCompound tag = super.toTag();
        NbtCompound saved = new NbtCompound();

        for (int i = 0; i < sets.size(); i++) {
            if (sets.get(i) == BOOK.get(i)) continue;

            NbtList list = new NbtList();
            for (Piece piece : sets.get(i)) {
                NbtCompound entry = new NbtCompound();
                entry.putString("position", piece.position);
                entry.putString("item", piece.item);
                if (piece.data != null) entry.put("data", piece.data.copy());
                list.add(entry);
            }
            saved.put(NAMES[i], list);
        }

        tag.put("sets", saved);
        return tag;
    }

    @Override
    public Module fromTag(NbtCompound tag) {
        NbtCompound saved = tag.getCompound("sets");

        for (int i = 0; i < sets.size(); i++) {
            NbtList list = saved.getList(NAMES[i], NbtElement.COMPOUND_TYPE);
            if (list.isEmpty()) {
                sets.set(i, BOOK.get(i));
                continue;
            }

            List<Piece> pieces = new ArrayList<>(list.size());
            for (NbtElement element : list) {
                NbtCompound entry = (NbtCompound) element;
                pieces.add(new Piece(entry.getString("position"), entry.getString("item"), entry.contains("data") ? entry.getCompound("data") : null));
            }
            sets.set(i, List.copyOf(pieces));
        }

        return super.fromTag(tag);
    }

    // Summary

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (noticeTicks <= 0 || !trinkets || mc.currentScreen != null || mc.options.hudHidden) return;

        double scale = mc.getWindow().getScaleFactor();
        double box = 78 * scale, gap = 3 * scale, height = 32 * scale;
        double left = (event.screenWidth * scale - box * 3 - gap * 2) / 2;
        double top = (event.screenHeight - statusHeight() - 14) * scale - height;

        MeteorGuiTheme theme = GuiThemes.get() instanceof MeteorGuiTheme meteor ? meteor : null;
        Color accent = theme != null ? theme.accentColor.get() : new Color(145, 61, 226);
        Color text = theme != null ? theme.textColor.get() : new Color(255, 255, 255);
        Color background = new Color(20, 20, 20, 200);
        Color amber = new Color(249, 199, 108);

        Renderer2D.COLOR.begin();
        for (int i = 0; i < sets.size(); i++) {
            double x = left + i * (box + gap);
            Renderer2D.COLOR.quad(x, top, box, height, background);

            if (i == highlight) {
                Color outline = partial ? amber : accent;
                Renderer2D.COLOR.quad(x, top, box, scale, outline);
                Renderer2D.COLOR.quad(x, top + height - 2 * scale, box, 2 * scale, outline);
                Renderer2D.COLOR.quad(x, top, scale, height, outline);
                Renderer2D.COLOR.quad(x + box - scale, top, scale, height, outline);
            }
        }
        Renderer2D.COLOR.render(null);

        for (int i = 0; i < sets.size(); i++) {
            List<Piece> set = sets.get(i);
            // Custom sets can hold more pieces than fit at full size.
            double icon = Math.min(16, 74.0 / set.size());
            double x = left + i * (box + gap) + (box - set.size() * icon * scale) / 2;

            for (int j = 0; j < set.size(); j++) {
                ItemStack stack = set.get(j).icon();
                RenderUtils.drawItem(event.drawContext, stack, (int) (x + j * icon * scale), (int) (top + 3 * scale), (float) (scale * icon / 16), false);
            }
        }
        event.drawContext.draw();

        if (missingSet != -1) {
            List<Piece> set = sets.get(missingSet);
            double icon = Math.min(16, 74.0 / set.size());
            double x = left + missingSet * (box + gap) + (box - set.size() * icon * scale) / 2;

            Renderer2D.COLOR.begin();
            Renderer2D.COLOR.quad(x + missingPiece * icon * scale, top + 3 * scale, icon * scale, icon * scale, new Color(20, 20, 20, 170));
            Renderer2D.COLOR.render(null);
        }

        TextRenderer renderer = TextRenderer.get();
        double textScale = scale / 2;
        renderer.begin(textScale, false, true);
        for (int i = 0; i < sets.size(); i++) {
            double width = renderer.getWidth(HUD_NAMES[i], true);
            renderer.render(HUD_NAMES[i], left + i * (box + gap) + (box - width) / 2, top + height - renderer.getHeight(true) - 2 * scale, text, true);
        }
        renderer.end();

        if (notice != null) drawNotice(renderer, textScale, scale, event.screenWidth * scale, top, background, amber);
    }

    private void drawNotice(TextRenderer renderer, double textScale, double scale, double screenWidth, double bottom, Color background, Color color) {
        renderer.begin(textScale, false, true);

        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : notice.split(" ")) {
            String joined = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && renderer.getWidth(joined, true) > 240 * scale) {
                lines.add(line);
                line = word;
            }
            else line = joined;
        }
        lines.add(line);

        double lineHeight = renderer.getHeight(true) + scale;
        double y = bottom - lines.size() * lineHeight - 5 * scale;

        Renderer2D.COLOR.begin();
        for (int i = 0; i < lines.size(); i++) {
            double width = renderer.getWidth(lines.get(i), true);
            Renderer2D.COLOR.quad((screenWidth - width) / 2 - 3 * scale, y + i * lineHeight, width + 6 * scale, lineHeight, background);
        }
        Renderer2D.COLOR.render(null);

        for (int i = 0; i < lines.size(); i++) {
            renderer.render(lines.get(i), (screenWidth - renderer.getWidth(lines.get(i), true)) / 2, y + i * lineHeight, color, true);
        }
        renderer.end();
    }

    /** Height the vanilla health, armor and mount bars take above the bottom of the screen. */
    private int statusHeight() {
        int rows = (int) Math.ceil((mc.player.getMaxHealth() + mc.player.getAbsorptionAmount()) / 20);
        int rowHeight = Math.max(10 - (rows - 2), 3);
        return 39 + Math.max(rows - 1, 0) * rowHeight + 10;
    }
}
