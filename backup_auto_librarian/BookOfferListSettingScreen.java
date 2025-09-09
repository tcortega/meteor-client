/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.gui.screens.settings;

import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.screens.settings.base.CollectionListSettingScreen;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WHorizontalList;
import meteordevelopment.meteorclient.gui.widgets.input.WIntEdit;
import meteordevelopment.meteorclient.settings.BookOfferListSetting;
import meteordevelopment.meteorclient.systems.modules.world.BookOffer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.Items;
import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;

import java.util.ArrayList;
import java.util.List;

public class BookOfferListSettingScreen extends CollectionListSettingScreen<BookOffer> {

    public BookOfferListSettingScreen(GuiTheme theme, BookOfferListSetting setting) {
        super(theme, "Select Enchanted Books", setting, new ArrayList<>(setting.get()), getAllBookOffers());
    }

    private static List<BookOffer> getAllBookOffers() {
        List<BookOffer> allOffers = new ArrayList<>();
        MinecraftClient client = MinecraftClient.getInstance();

        if (client.world != null) {
            DynamicRegistryManager drm = client.world.getRegistryManager();
            Registry<Enchantment> registry = drm.getOrThrow(RegistryKeys.ENCHANTMENT);

            registry.stream()
                .flatMap(enchantment -> {
                    List<BookOffer> offers = new ArrayList<>();
                    int maxLevel = enchantment.getMaxLevel();
                    for (int level = 1; level <= maxLevel; level++) {
                        BookOffer offer = new BookOffer(
                            registry.getId(enchantment).toString(),
                            level,
                            64
                        );
                        if (offer.isFullyValid()) {
                            offers.add(offer);
                        }
                    }
                    return offers.stream();
                })
                .sorted((a, b) -> a.compareTo(b))
                .forEach(allOffers::add);
        }

        return allOffers;
    }

    @Override
    protected boolean includeValue(BookOffer offer) {
        return offer.isFullyValid();
    }

    @Override
    protected WWidget getValueWidget(BookOffer offer) {
        WHorizontalList list = theme.horizontalList();

        // Enchanted book item
        list.add(theme.item(Items.ENCHANTED_BOOK.getDefaultStack()));

        // Enchantment name with level
        list.add(theme.label(offer.getEnchantmentNameWithLevel())).expandX();

        // Price editor for selected items
        if (collection.contains(offer)) {
            WIntEdit priceEdit = list.add(theme.intEdit(offer.price(), 1, 64, true)).widget();
            priceEdit.action = () -> {
                // Update the price of this offer
                BookOffer newOffer = new BookOffer(offer.id(), offer.level(), priceEdit.get());
                collection.remove(offer);
                collection.add(newOffer);

                // Update the setting
                BookOfferListSetting setting = (BookOfferListSetting) this.setting;
                setting.set(new ArrayList<>(collection));
            };

            list.add(theme.label(" emeralds"));
        } else {
            list.add(theme.label("(max " + offer.getFormattedPrice() + ")"));
        }

        return list;
    }

    @Override
    protected String[] getValueNames(BookOffer offer) {
        return new String[]{
            offer.getEnchantmentNameWithLevel(),
            offer.getEnchantmentName(),
            offer.id()
        };
    }

    @Override
    protected BookOffer getAdditionalValue(BookOffer offer) {
        return null; // No additional values needed
    }

    @Override
    protected void addValue(BookOffer offer) {
        collection.add(offer);

        // Update the setting
        BookOfferListSetting setting = (BookOfferListSetting) this.setting;
        setting.set(new ArrayList<>(collection));
    }

    @Override
    protected void removeValue(BookOffer offer) {
        collection.remove(offer);

        // Update the setting
        BookOfferListSetting setting = (BookOfferListSetting) this.setting;
        setting.set(new ArrayList<>(collection));
    }
}
