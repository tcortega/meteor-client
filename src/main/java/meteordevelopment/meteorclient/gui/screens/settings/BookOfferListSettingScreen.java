/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.gui.screens.settings;

import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.WindowScreen;
import meteordevelopment.meteorclient.gui.utils.Cell;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WHorizontalList;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.input.WIntEdit;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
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

public class BookOfferListSettingScreen extends WindowScreen {
    private final BookOfferListSetting setting;
    private final List<BookOffer> selected;
    private final List<BookOffer> available;
    
    private WTable table;
    private String filterText = "";

    public BookOfferListSettingScreen(GuiTheme theme, BookOfferListSetting setting) {
        super(theme, "Select Enchanted Books");
        
        this.setting = setting;
        this.selected = new ArrayList<>(setting.get());
        this.available = getAllBookOffers();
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
    public void initWidgets() {
        // Filter
        WTextBox filter = add(theme.textBox("")).minWidth(400).expandX().widget();
        filter.setFocused(true);
        filter.action = () -> {
            filterText = filter.get().trim();
            
            table.clear();
            initTable();
        };

        table = add(theme.table()).expandX().widget();
        
        initTable();
    }

    private void initTable() {
        // Left panel (available)
        WTable leftTable = table.add(theme.table()).top().widget();
        available.stream()
            .filter(offer -> !selected.contains(offer))
            .filter(offer -> matchesFilter(offer))
            .forEach(offer -> {
                leftTable.add(getValueWidget(offer));
                
                var addButton = leftTable.add(theme.plus()).expandCellX().right().widget();
                addButton.action = () -> {
                    selected.add(offer);
                    setting.set(new ArrayList<>(selected));
                    
                    table.clear();
                    initTable();
                };
                
                leftTable.row();
            });
        
        if (!leftTable.cells.isEmpty()) {
            var leftCell = table.cells.get(table.cells.size() - 1);
            leftCell.expandX();
        }

        // Separator
        if (!leftTable.cells.isEmpty() && !selected.isEmpty()) {
            table.add(theme.verticalSeparator()).expandWidgetY();
        }

        // Right panel (selected) 
        WTable rightTable = table.add(theme.table()).top().widget();
        selected.stream()
            .filter(this::matchesFilter)
            .forEach(offer -> {
                rightTable.add(getSelectedValueWidget(offer));
                
                var removeButton = rightTable.add(theme.minus()).expandCellX().right().widget();
                removeButton.action = () -> {
                    selected.remove(offer);
                    setting.set(new ArrayList<>(selected));
                    
                    table.clear();
                    initTable();
                };
                
                rightTable.row();
            });

        if (!rightTable.cells.isEmpty()) {
            var rightCell = table.cells.get(table.cells.size() - 1);
            rightCell.expandX();
        }
    }

    private boolean matchesFilter(BookOffer offer) {
        if (filterText.isEmpty()) return true;
        
        String[] names = {
            offer.getEnchantmentNameWithLevel().toLowerCase(),
            offer.getEnchantmentName().toLowerCase(),
            offer.id().toLowerCase()
        };
        
        String filter = filterText.toLowerCase();
        for (String name : names) {
            if (name.contains(filter)) return true;
        }
        
        return false;
    }
    
    private WWidget getValueWidget(BookOffer offer) {
        WHorizontalList list = theme.horizontalList();
        
        // Enchanted book item
        list.add(theme.item(Items.ENCHANTED_BOOK.getDefaultStack()));
        
        // Enchantment name with level
        list.add(theme.label(offer.getEnchantmentNameWithLevel())).expandX();
        
        // Max price display
        list.add(theme.label("(max " + offer.getFormattedPrice() + ")"));
        
        return list;
    }
    
    private WWidget getSelectedValueWidget(BookOffer offer) {
        WHorizontalList list = theme.horizontalList();
        
        // Enchanted book item
        list.add(theme.item(Items.ENCHANTED_BOOK.getDefaultStack()));
        
        // Enchantment name with level
        list.add(theme.label(offer.getEnchantmentNameWithLevel())).expandX();
        
        // Price editor
        WIntEdit priceEdit = list.add(theme.intEdit(offer.price(), 1, 64, 1, 64, true)).widget();
        priceEdit.action = () -> {
            // Update the price of this offer
            BookOffer newOffer = new BookOffer(offer.id(), offer.level(), priceEdit.get());
            int index = selected.indexOf(offer);
            if (index >= 0) {
                selected.set(index, newOffer);
                setting.set(new ArrayList<>(selected));
            }
        };
        
        list.add(theme.label(" emeralds"));
        
        return list;
    }
    
    @Override
    public boolean toClipboard() {
        return false;
    }
}