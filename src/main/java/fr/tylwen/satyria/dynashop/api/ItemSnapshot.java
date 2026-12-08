/*
 * ShopGUI+ DynaShop - Dynamic Economy Addon for Minecraft
 * Copyright (C) 2025 Tylwen
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package fr.tylwen.satyria.dynashop.api;

import fr.tylwen.satyria.dynashop.DynaShopPlugin;
import fr.tylwen.satyria.dynashop.data.ShopConfigManager;
import fr.tylwen.satyria.dynashop.data.param.DynaShopType;
import fr.tylwen.satyria.dynashop.price.DynamicPrice;
import fr.tylwen.satyria.dynashop.system.DynamicPricingControl;
import fr.tylwen.satyria.dynashop.utils.CurrencyFormat;
import net.brcdev.shopgui.shop.item.ShopItem;

import org.bukkit.ChatColor;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The current, authoritative state of one shop item, as served by the API.
 * Prices come from the same pipeline as real transactions, so what the API reports is what a player pays
 * (before the player's own ShopGUI+ price modifiers).
 */
public final class ItemSnapshot {

    private ItemSnapshot() {}

    /** Effective stock information for an item. {@code unlimited} is true when DynaShop does not limit it. */
    public record Stock(boolean unlimited, int current, int min, int max) {}

    /**
     * Builds the JSON-ready map for one item.
     *
     * @param locale language used for the item's display name when it has no custom name (e.g. "en", "fr")
     */
    public static Map<String, Object> build(DynaShopPlugin plugin, ShopItem shopItem, String locale) {
        String shopId = shopItem.getShop().getId();
        String itemId = shopItem.getId();
        ShopConfigManager config = plugin.getShopConfigManager();
        DynamicPricingControl control = plugin.getPricingControl();
        DynamicPricingControl.State state = control.getState(shopId, itemId);
        boolean configured = config.isDynaShopConfigured(shopId, itemId);

        DynamicPrice price = null;
        try {
            price = plugin.getDynaShopListener().getOrLoadPrice(null, shopId, itemId, shopItem.getItem(), new HashSet<>(), new HashMap<>());
        } catch (Exception ignored) {
            // falls back to ShopGUI+ prices below
        }
        if (price == null) {
            price = control.createStaticPrice(shopId, itemId);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("shop", shopId);
        out.put("item", itemId);
        out.put("name", displayName(plugin, shopItem, locale));
        ItemStack stack = shopItem.getItem();
        out.put("material", stack != null ? stack.getType().name() : null);

        Map<String, Object> pricing = new LinkedHashMap<>();
        pricing.put("enabled", state.enabled());
        pricing.put("source", state.source().id());
        pricing.put("managed", state.enabled() && configured);
        out.put("dynamicPricing", pricing);

        out.put("mode", modeOf(plugin, shopId, itemId, state.enabled(), configured));
        out.put("buyMode", state.enabled() && configured ? effectiveType(config, shopId, itemId, "buy").name() : "NONE");
        out.put("sellMode", state.enabled() && configured ? effectiveType(config, shopId, itemId, "sell").name() : "NONE");

        Map<String, Object> buy = new LinkedHashMap<>();
        buy.put("price", priceOrNull(price.getBuyPrice()));
        buy.put("min", priceOrNull(price.getMinBuyPrice()));
        buy.put("max", priceOrNull(price.getMaxBuyPrice()));
        buy.put("available", price.getBuyPrice() >= 0);
        out.put("buy", buy);

        Map<String, Object> sell = new LinkedHashMap<>();
        sell.put("price", priceOrNull(price.getSellPrice()));
        sell.put("min", priceOrNull(price.getMinSellPrice()));
        sell.put("max", priceOrNull(price.getMaxSellPrice()));
        sell.put("available", price.getSellPrice() >= 0);
        out.put("sell", sell);

        Stock stock = stockOf(plugin, shopId, itemId, price);
        Map<String, Object> stockMap = new LinkedHashMap<>();
        stockMap.put("unlimited", stock.unlimited());
        stockMap.put("current", stock.unlimited() ? null : stock.current());
        stockMap.put("min", stock.unlimited() ? null : stock.min());
        stockMap.put("max", stock.unlimited() ? null : stock.max());
        out.put("stock", stockMap);

        String[] currency = CurrencyFormat.forShop(shopId);
        Map<String, Object> cur = new LinkedHashMap<>();
        cur.put("prefix", currency[0]);
        cur.put("suffix", currency[1]);
        out.put("currency", cur);
        return out;
    }

    /** Mode shown to clients: DISABLED, NONE (plain ShopGUI+ item) or the configured DynaShop type. */
    public static String modeOf(DynaShopPlugin plugin, String shopId, String itemId, boolean enabled, boolean configured) {
        if (!enabled) return "DISABLED";
        if (!configured) return "NONE";
        DynaShopType type = plugin.getShopConfigManager().getTypeDynaShop(shopId, itemId);
        if (type == DynaShopType.NONE || type == DynaShopType.UNKNOWN) {
            // only per-side types are set
            DynaShopType buy = plugin.getShopConfigManager().getTypeDynaShop(shopId, itemId, "buy");
            if (buy != DynaShopType.NONE && buy != DynaShopType.UNKNOWN) return buy.name();
            return plugin.getShopConfigManager().getTypeDynaShop(shopId, itemId, "sell").name();
        }
        return type.name();
    }

    private static DynaShopType effectiveType(ShopConfigManager config, String shopId, String itemId, String side) {
        DynaShopType t = config.getTypeDynaShop(shopId, itemId, side);
        if (t == DynaShopType.NONE || t == DynaShopType.UNKNOWN) {
            t = config.getTypeDynaShop(shopId, itemId);
        }
        return t;
    }

    /**
     * Resolves the stock DynaShop enforces for an item. Disabled items and items that are not in a stock mode
     * (STOCK, STATIC_STOCK, a LINK to one, or a RECIPE whose ingredients have stock) are unlimited.
     */
    public static Stock stockOf(DynaShopPlugin plugin, String shopId, String itemId, DynamicPrice price) {
        if (plugin.getPricingControl().isDisabled(shopId, itemId)
                || !plugin.getShopConfigManager().isDynaShopConfigured(shopId, itemId)) {
            return new Stock(true, -1, -1, -1);
        }
        ShopConfigManager config = plugin.getShopConfigManager();
        DynaShopType buyReal = config.getRealTypeDynaShop(shopId, itemId, "buy");
        DynaShopType sellReal = config.getRealTypeDynaShop(shopId, itemId, "sell");
        boolean stockMode = buyReal == DynaShopType.STOCK || buyReal == DynaShopType.STATIC_STOCK
            || sellReal == DynaShopType.STOCK || sellReal == DynaShopType.STATIC_STOCK;
        if (stockMode && price != null && price.getMaxStock() > 0) {
            return new Stock(false, Math.max(0, price.getStock()), Math.max(0, price.getMinStock()), price.getMaxStock());
        }
        boolean recipe = buyReal == DynaShopType.RECIPE || sellReal == DynaShopType.RECIPE;
        if (recipe) {
            try {
                int max = plugin.getPriceRecipe().calculateMaxStock(shopId, itemId, new ArrayList<>());
                if (max > 0) {
                    int current = plugin.getPriceRecipe().calculateStock(shopId, itemId, new ArrayList<>());
                    return new Stock(false, Math.max(0, current), 0, max);
                }
            } catch (Exception ignored) {
                // recipe without stock information
            }
        }
        return new Stock(true, -1, -1, -1);
    }

    private static Double priceOrNull(double value) {
        if (value < 0 || Double.isNaN(value) || Double.isInfinite(value)) return null;
        return Math.round(value * 10_000d) / 10_000d;
    }

    /** Custom display name, else the translated material name, else a prettified material name. */
    public static String displayName(DynaShopPlugin plugin, ShopItem shopItem, String locale) {
        ItemStack stack = shopItem.getItem();
        if (stack == null) return shopItem.getId();
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName()) {
                String name = ChatColor.stripColor(meta.getDisplayName()).trim();
                if (!name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
            // fall through
        }
        try {
            String translated = plugin.getShopConfigManager().getTranslatedMaterialName(stack.getType().name(), locale);
            if (translated != null && !translated.isBlank()) return translated;
        } catch (Exception ignored) {
            // fall through
        }
        StringBuilder sb = new StringBuilder();
        for (String word : stack.getType().name().toLowerCase(Locale.ROOT).split("_")) {
            if (word.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.length() > 0 ? sb.toString() : shopItem.getId();
    }
}
