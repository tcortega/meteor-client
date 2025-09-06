/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.settings;

import meteordevelopment.meteorclient.systems.modules.world.BookOffer;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

public class BookOfferListSetting extends Setting<List<BookOffer>> {

    public BookOfferListSetting(String name, String description, List<BookOffer> defaultValue, Consumer<List<BookOffer>> onChanged, Consumer<Setting<List<BookOffer>>> onModuleActivated, IVisible visible) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    @Override
    public void resetImpl() {
        value = new ArrayList<>(defaultValue);
    }

    @Override
    protected List<BookOffer> parseImpl(String str) {
        // Parse format: "minecraft:protection:4:30,minecraft:sharpness:5:35"
        String[] values = str.split(",");
        List<BookOffer> offers = new ArrayList<>();

        try {
            for (String value : values) {
                String[] parts = value.trim().split(":");
                if (parts.length < 3) continue;

                String id = parts.length >= 2 ? parts[0] + ":" + parts[1] : parts[0];
                int level = Integer.parseInt(parts[parts.length - 2]);
                int price = Integer.parseInt(parts[parts.length - 1]);

                BookOffer offer = new BookOffer(id, level, price);
                if (offer.isMostlyValid()) {
                    offers.add(offer);
                }
            }
        } catch (Exception ignored) {}

        return offers;
    }

    @Override
    protected boolean isValueValid(List<BookOffer> value) {
        return true;
    }

    @Override
    public Iterable<Identifier> getIdentifierSuggestions() {
        // Could implement enchantment ID suggestions here
        return List.of();
    }

    @Override
    protected NbtCompound save(NbtCompound tag) {
        NbtList valueTag = new NbtList();
        for (BookOffer offer : get()) {
            NbtCompound offerTag = new NbtCompound();
            offerTag.putString("id", offer.id());
            offerTag.putInt("level", offer.level());
            offerTag.putInt("price", offer.price());
            valueTag.add(offerTag);
        }
        tag.put("value", valueTag);
        return tag;
    }

    @Override
    protected List<BookOffer> load(NbtCompound tag) {
        get().clear();

        NbtList valueTag = tag.getListOrEmpty("value");
        for (NbtElement element : valueTag) {
            if (element instanceof NbtCompound offerTag) {
                String id = offerTag.getString("id", "");
                int level = offerTag.getInt("level", 1);
                int price = offerTag.getInt("price", 64);
                
                BookOffer offer = new BookOffer(id, level, price);
                if (offer.isMostlyValid()) {
                    get().add(offer);
                }
            }
        }

        return get();
    }

    public static class Builder extends SettingBuilder<Builder, List<BookOffer>, BookOfferListSetting> {
        public Builder() {
            super(new ArrayList<>(0));
        }

        public Builder defaultValue(BookOffer... defaults) {
            return defaultValue(defaults != null ? Arrays.asList(defaults) : new ArrayList<>());
        }

        @Override
        public BookOfferListSetting build() {
            return new BookOfferListSetting(name, description, defaultValue, onChanged, onModuleActivated, visible);
        }
    }
}