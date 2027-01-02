/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world.organizer;

import net.minecraft.item.*;
import net.minecraft.registry.Registries;

import java.util.*;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Destination keys ("cat:ORES", "item:minecraft:stone") and the pt-BR text that names them on signs.
 */
class Labels {
    enum Category {
        GEMS("Gemas do Zenith"),
        ORES("Minérios"),
        FOOD("Comida"),
        TOOLS("Ferramentas"),
        WOOD("Madeira"),
        BLOCKS("Blocos");

        final String title;

        Category(String title) {
            this.title = title;
        }

        String key() {
            return "cat:" + name();
        }
    }

    static final String IGNORE = "ignore";
    static final String UNKNOWN = "unknown";

    private static final int LINE_WIDTH = 90;
    private static final Pattern MARKER = Pattern.compile("\\[Meteor] ([TI])([1-9]\\d{0,3})");
    private static final String GEM = "zenith:gem";

    /** A sign's destination: {@link #IGNORE}, {@link #UNKNOWN} or a key. The ordinal is 0 on a manual sign. */
    record Sign(String key, int ordinal) {}

    /** Item id to its pt-BR name, holding only names that point back to exactly one item. */
    private final Map<String, String> names = new HashMap<>();
    private final Map<String, String> ids = new HashMap<>();

    Labels(Map<String, String> itemNames) {
        Map<String, List<String>> byName = new HashMap<>();
        itemNames.forEach((id, name) -> byName.computeIfAbsent(fold(name), n -> new ArrayList<>()).add(id));
        for (Category category : Category.values()) byName.remove(fold(category.title));

        byName.forEach((name, matches) -> {
            if (matches.size() != 1 || matches.get(0).equals(GEM)) return;
            ids.put(name, matches.get(0));
            names.put(matches.get(0), itemNames.get(matches.get(0)));
        });
    }

    private static String fold(String text) {
        return text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    static Category category(ItemStack stack) {
        Item item = stack.getItem();
        if (id(item).equals(GEM)) return Category.GEMS;

        List<String> tags = stack.streamTags().map(tag -> tag.id().toString()).toList();

        if (item == Items.RAW_IRON || item == Items.RAW_COPPER || item == Items.RAW_GOLD
            || tags.stream().anyMatch(tag -> tag.endsWith(":ores") || tag.endsWith("_ores") || tag.contains(":ores/"))) return Category.ORES;
        if (item.isFood()) return Category.FOOD;
        if (item instanceof ToolItem || item instanceof ShearsItem || tags.contains("minecraft:tools") || tags.contains("c:tools")) return Category.TOOLS;
        if (tags.contains("minecraft:logs") || tags.contains("minecraft:planks")) return Category.WOOD;
        if (item instanceof BlockItem) return Category.BLOCKS;
        return null;
    }

    static String id(Item item) {
        return Registries.ITEM.getId(item).toString();
    }

    static String itemKey(Item item) {
        return "item:" + id(item);
    }

    /** The destinations that accept a stack, best first. */
    static List<String> keys(ItemStack stack, Function<ItemStack, Category> categories) {
        Category category = categories.apply(stack);
        if (category == Category.GEMS) return List.of(category.key());
        if (category == null) return List.of(itemKey(stack.getItem()));
        return List.of(itemKey(stack.getItem()), category.key());
    }

    /** The text naming a key, or null when no unambiguous pt-BR name exists. */
    String title(String key) {
        if (key.startsWith("cat:")) return Category.valueOf(key.substring(4)).title;
        return names.get(key.substring(5));
    }

    /** The four lines of a generated sign, or null when the name does not fit. */
    String[] lines(String key, int ordinal, ToIntFunction<String> width) {
        String title = title(key);
        if (title == null) return null;

        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : title.trim().split("\\s+")) {
            if (width.applyAsInt(word) > LINE_WIDTH) return null;
            String joined = line.isEmpty() ? word : line + " " + word;
            if (width.applyAsInt(joined) > LINE_WIDTH) {
                lines.add(line);
                line = word;
            }
            else line = joined;
        }
        lines.add(line);
        if (lines.size() > 3) return null;

        while (lines.size() < 3) lines.add("");
        lines.add("[Meteor] " + (key.startsWith("cat:") ? "T" : "I") + ordinal);
        return lines.toArray(String[]::new);
    }

    /** Reads one side of a sign. Returns null for a side with no text. */
    Sign read(List<String> side) {
        List<String> text = side.stream().map(String::trim).filter(line -> !line.isEmpty()).toList();
        if (text.isEmpty()) return null;
        if (text.stream().anyMatch(line -> line.equalsIgnoreCase("[ignorar]"))) return new Sign(IGNORE, 0);

        String type = null;
        int ordinal = 0;
        Matcher marker = MARKER.matcher(text.get(text.size() - 1));
        if (marker.matches()) {
            type = marker.group(1);
            ordinal = Integer.parseInt(marker.group(2));
            text = text.subList(0, text.size() - 1);
        }

        String name = fold(String.join(" ", text));
        String key = null;
        for (Category category : Category.values()) {
            if (fold(category.title).equals(name)) key = category.key();
        }
        if (key == null && ids.containsKey(name)) key = "item:" + ids.get(name);

        if (key == null || (type != null && type.equals("T") != key.startsWith("cat:"))) return new Sign(UNKNOWN, 0);
        return new Sign(key, ordinal);
    }

    /**
     * Combines every sign side and framed item on one storage block.
     * Returns null when nothing marks it.
     */
    Sign combine(List<Sign> signs, List<ItemStack> framed, Function<ItemStack, Category> categories) {
        if (signs.stream().anyMatch(sign -> sign != null && sign.key().equals(IGNORE))) return new Sign(IGNORE, 0);

        Sign result = null;
        for (Sign sign : signs) {
            if (sign == null) continue;
            if (result != null && !result.key().equals(sign.key())) return new Sign(UNKNOWN, 0);
            if (result == null || sign.ordinal() > result.ordinal()) result = sign;
        }

        for (ItemStack stack : framed) {
            // A framed gem would stand for every gem, and an empty or custom frame names nothing.
            if (stack.isEmpty() || stack.hasNbt() || id(stack.getItem()).equals(GEM)) return new Sign(UNKNOWN, 0);
            if (result == null) result = new Sign(itemKey(stack.getItem()), 0);
            else if (!keys(stack, categories).contains(result.key())) return new Sign(UNKNOWN, 0);
        }

        return result;
    }
}
