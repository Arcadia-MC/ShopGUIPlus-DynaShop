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
package fr.tylwen.satyria.dynashop.hook;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import fr.tylwen.satyria.dynashop.DynaShopPlugin;
import fr.tylwen.satyria.dynashop.api.ItemSnapshot;
import fr.tylwen.satyria.dynashop.data.cache.LimitCacheEntry;
import fr.tylwen.satyria.dynashop.listener.ShopItemPlaceholderListener;
import fr.tylwen.satyria.dynashop.price.DynamicPrice;
import fr.tylwen.satyria.dynashop.system.DynamicPricingControl;
import fr.tylwen.satyria.dynashop.system.TransactionLimiter.LimitPeriod;
import fr.tylwen.satyria.dynashop.utils.CurrencyFormat;
import me.clip.placeholderapi.PlaceholderAPI;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import net.brcdev.shopgui.ShopGuiPlusApi;
import net.brcdev.shopgui.shop.Shop;
import net.brcdev.shopgui.shop.item.ShopItem;

/**
 * PlaceholderAPI expansion {@code %dynashop_...%}. Full reference: {@code docs/PLACEHOLDERS.md}.
 * <p>
 * Three forms:
 * <ul>
 *   <li>{@code %dynashop_<field>_<shop>:<item>%} - any item, anywhere (scoreboards, holograms, chat...)</li>
 *   <li>{@code %dynashop_current_<field>%} - the item open in the player's ShopGUI+ amount-selection menu</li>
 *   <li>{@code %dynashop_<global>%} - plugin-wide values ({@code pricing_enabled}, {@code api_enabled}, ...)</li>
 * </ul>
 * Item-scoped price fields return plain numbers (usable in math/conditions); the {@code _formatted} variants and
 * every {@code current_*} price use ShopGUI+'s number format. Values are computed from the live price pipeline,
 * so they always match what a transaction would charge.
 */
public class DynaShopExpansion extends PlaceholderExpansion {

    private final DynaShopPlugin plugin;

    /** Item-scoped field names, longest first so that e.g. "buy_price_formatted" wins over "buy_price". */
    private static final List<String> ITEM_FIELDS = sortLongestFirst(List.of(
        "buy_price", "sell_price", "buy_min_price", "buy_max_price", "sell_min_price", "sell_max_price",
        "buy_price_formatted", "sell_price_formatted", "buy_min_price_formatted", "buy_max_price_formatted",
        "sell_min_price_formatted", "sell_max_price_formatted",
        "stock", "min_stock", "max_stock", "stock_unlimited",
        "dynamic_enabled", "dynamic_status", "dynamic_source", "mode",
        "limit_buy_remaining", "limit_sell_remaining", "buy_limit", "sell_limit",
        "next_buy_reset", "next_sell_reset",
        "currency_prefix", "currency_suffix"));

    /** Legacy camelCase {@code current_*} names mapped to their field. */
    private static final Map<String, String> CURRENT_ALIASES = Map.ofEntries(
        Map.entry("buyPrice", "buy_price_formatted"),
        Map.entry("sellPrice", "sell_price_formatted"),
        Map.entry("buyMinPrice", "buy_min_price_formatted"),
        Map.entry("buyMaxPrice", "buy_max_price_formatted"),
        Map.entry("sellMinPrice", "sell_min_price_formatted"),
        Map.entry("sellMaxPrice", "sell_max_price_formatted"),
        Map.entry("maxstock", "max_stock"),
        Map.entry("type", "mode"));

    public DynaShopExpansion(DynaShopPlugin plugin) {
        this.plugin = plugin;
    }

    private static List<String> sortLongestFirst(List<String> in) {
        return in.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    @Override
    public String getIdentifier() {
        return "dynashop";
    }

    @Override
    public String getAuthor() {
        return "Tylwen";
    }

    @Override
    public String getVersion() {
        return this.plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public boolean canRegister() {
        return true;
    }

    @Override
    public boolean register() {
        boolean registered = super.register();
        if (registered) {
            plugin.getLogger().info("DynaShop placeholders registered with PlaceholderAPI");
        }
        return registered;
    }

    // ------------------------------------------------------------------ entry point

    @Override
    public String onRequest(OfflinePlayer player, String identifier) {
        // 1. plugin-wide values
        switch (identifier) {
            case "pricing_enabled":
                return String.valueOf(plugin.getPricingControl().isGlobalEnabled());
            case "api_enabled":
                return String.valueOf(plugin.getApiServer() != null && plugin.getApiServer().isRunning());
            case "inflation_enabled":
                return String.valueOf(plugin.getInflationManager() != null && plugin.getInflationManager().isEnabled());
            case "inflation_factor":
                return plain(plugin.getInflationManager() != null ? plugin.getInflationManager().getInflationFactor() : 1.0);
            default:
                break;
        }

        // 2. %dynashop_current_...%
        if (identifier.startsWith("current_")) {
            return onCurrentRequest(player, identifier.substring("current_".length()));
        }

        // 3. legacy currency-for-shop forms (no item)
        if (identifier.startsWith("currency_prefix_") && !identifier.contains(":")) {
            return CurrencyFormat.prefix(identifier.substring("currency_prefix_".length()));
        }
        if (identifier.startsWith("currency_suffix_") && !identifier.contains(":")) {
            return CurrencyFormat.suffix(identifier.substring("currency_suffix_".length()));
        }
        // %dynashop_buy_price_currency_<shop>:<item>% / sell_price_currency_
        if (identifier.startsWith("buy_price_currency_") || identifier.startsWith("sell_price_currency_")) {
            boolean buy = identifier.startsWith("buy_");
            String[] ref = resolveRef(identifier.substring((buy ? "buy_price_currency_" : "sell_price_currency_").length()));
            if (ref == null) return "N/A";
            String value = field(player, ref[0], ref[1], buy ? "buy_price_formatted" : "sell_price_formatted");
            return "N/A".equals(value) ? value : CurrencyFormat.wrap(value, CurrencyFormat.forShop(ref[0]));
        }

        // 4. %dynashop_<field>_<shop>:<item>%
        for (String field : ITEM_FIELDS) {
            if (identifier.length() > field.length() + 1 && identifier.startsWith(field) && identifier.charAt(field.length()) == '_') {
                String[] ref = resolveRef(identifier.substring(field.length() + 1));
                if (ref == null) return "N/A";
                return field(player, ref[0], ref[1], field);
            }
        }
        return null; // unknown placeholder
    }

    /** {@code %dynashop_current_<name>%}: the item of the player's open amount-selection menu. */
    private String onCurrentRequest(OfflinePlayer player, String name) {
        ShopItemPlaceholderListener listener = plugin.getShopItemPlaceholderListener();
        String shopId = (listener != null && player instanceof Player p) ? listener.getCurrentShopId(p) : null;
        if (shopId != null && shopId.indexOf('#') >= 0) {
            shopId = shopId.substring(0, shopId.indexOf('#')); // 'shop#page' when the shop title uses %page%
        }
        String itemId = (shopId != null && player instanceof Player p) ? listener.getCurrentItemId(p) : null;

        switch (name) {
            case "currency_prefix":
                return shopId == null ? "" : CurrencyFormat.forShop(shopId)[0];
            case "currency_suffix":
                return shopId == null ? "" : CurrencyFormat.forShop(shopId)[1];
            default:
                break;
        }
        if (shopId == null || itemId == null) {
            return "N/A";
        }

        switch (name) {
            case "buy":
            case "sell": {
                String side = name;
                String price = field(player, shopId, itemId, side + "_price_formatted");
                String min = field(player, shopId, itemId, side + "_min_price_formatted");
                String max = field(player, shopId, itemId, side + "_max_price_formatted");
                if ("N/A".equals(price)) return "N/A";
                String shown = CurrencyFormat.wrap(price, CurrencyFormat.forShop(shopId));
                if ("N/A".equals(min) || "N/A".equals(max) || (min.equals(price) && max.equals(price))) return shown;
                return String.format("%s (%s - %s)", shown, min, max);
            }
            case "buyPrice_currency":
            case "sellPrice_currency":
            case "buyMinPrice_currency":
            case "buyMaxPrice_currency":
            case "sellMinPrice_currency":
            case "sellMaxPrice_currency": {
                String base = CURRENT_ALIASES.get(name.substring(0, name.length() - "_currency".length()));
                String value = field(player, shopId, itemId, base);
                return "N/A".equals(value) ? value : CurrencyFormat.wrap(value, CurrencyFormat.forShop(shopId));
            }
            default:
                break;
        }
        if (name.endsWith("_currency")) {
            // %dynashop_current_<price field>_currency%: the price with the shop's currency symbol
            String baseName = name.substring(0, name.length() - "_currency".length());
            String base = CURRENT_ALIASES.getOrDefault(baseName, baseName);
            if (ITEM_FIELDS.contains(base) && base.contains("price")) {
                String value = field(player, shopId, itemId, base);
                return "N/A".equals(value) || value == null ? "N/A" : CurrencyFormat.wrap(value, CurrencyFormat.forShop(shopId));
            }
            return null;
        }
        String field = CURRENT_ALIASES.getOrDefault(name, name);
        if (!ITEM_FIELDS.contains(field)) {
            return null;
        }
        return field(player, shopId, itemId, field);
    }

    // ------------------------------------------------------------------ field resolution

    private String field(OfflinePlayer player, String shopId, String itemId, String field) {
        DynamicPricingControl control = plugin.getPricingControl();
        DynamicPricingControl.State state = control.getState(shopId, itemId);

        switch (field) {
            case "dynamic_enabled":
                return String.valueOf(state.enabled());
            case "dynamic_source":
                return state.source().id();
            case "dynamic_status":
                return color(state.enabled() && plugin.getShopConfigManager().isDynaShopConfigured(shopId, itemId)
                    ? plugin.getLangConfig().getPlaceholderDynamicPrice()
                    : plugin.getLangConfig().getPlaceholderFixedPrice());
            case "mode":
                return ItemSnapshot.modeOf(plugin, shopId, itemId, state.enabled(),
                    plugin.getShopConfigManager().isDynaShopConfigured(shopId, itemId));
            case "currency_prefix":
                return CurrencyFormat.forShop(shopId)[0];
            case "currency_suffix":
                return CurrencyFormat.forShop(shopId)[1];
            case "limit_buy_remaining":
            case "buy_limit":
                return remainingLimit(player, shopId, itemId, true, state.enabled());
            case "limit_sell_remaining":
            case "sell_limit":
                return remainingLimit(player, shopId, itemId, false, state.enabled());
            case "next_buy_reset":
                return nextReset(player, shopId, itemId, true, state.enabled());
            case "next_sell_reset":
                return nextReset(player, shopId, itemId, false, state.enabled());
            default:
                break;
        }

        DynamicPrice price = loadPrice(shopId, itemId);
        if (price == null) {
            return "N/A";
        }

        boolean formatted = field.endsWith("_formatted");
        String base = formatted ? field.substring(0, field.length() - "_formatted".length()) : field;
        switch (base) {
            case "buy_price":
                return price(price.getBuyPrice(), formatted);
            case "sell_price":
                return price(price.getSellPrice(), formatted);
            case "buy_min_price":
                return price.getBuyPrice() < 0 ? "N/A" : price(price.getMinBuyPrice(), formatted);
            case "buy_max_price":
                return price.getBuyPrice() < 0 ? "N/A" : price(price.getMaxBuyPrice(), formatted);
            case "sell_min_price":
                return price.getSellPrice() < 0 ? "N/A" : price(price.getMinSellPrice(), formatted);
            case "sell_max_price":
                return price.getSellPrice() < 0 ? "N/A" : price(price.getMaxSellPrice(), formatted);
            default:
                break;
        }

        ItemSnapshot.Stock stock = ItemSnapshot.stockOf(plugin, shopId, itemId, price);
        String unlimited = color(plugin.getLangConfig().getPlaceholderUnlimitedStock());
        switch (field) {
            case "stock_unlimited":
                return String.valueOf(stock.unlimited());
            case "stock":
                return stock.unlimited() ? unlimited : plugin.getPriceFormatter().formatStock(stock.current());
            case "min_stock":
                return stock.unlimited() ? unlimited : plugin.getPriceFormatter().formatStock(stock.min());
            case "max_stock":
                return stock.unlimited() ? unlimited : plugin.getPriceFormatter().formatStock(stock.max());
            default:
                return null;
        }
    }

    private DynamicPrice loadPrice(String shopId, String itemId) {
        ShopItem item = findItem(shopId, itemId);
        if (item == null) return null;
        try {
            return plugin.getDynaShopListener().getOrLoadPrice(null, shopId, itemId, item.getItem(), new HashSet<>(), new HashMap<>());
        } catch (Exception e) {
            return null;
        }
    }

    private String price(double value, boolean formatted) {
        if (value < 0 || Double.isNaN(value) || Double.isInfinite(value)) return "N/A";
        return formatted ? plugin.getPriceFormatter().formatPrice(value) : plain(value);
    }

    /** Plain number for math: no grouping, '.' decimal separator, at most 4 decimals, no trailing zeros. */
    private static String plain(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return "N/A";
        BigDecimal bd = BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros();
        return bd.scale() < 0 ? bd.setScale(0).toPlainString() : bd.toPlainString();
    }

    private String remainingLimit(OfflinePlayer player, String shopId, String itemId, boolean buy, boolean enabled) {
        String none = plugin.getLangConfig().getPlaceholderNoLimit();
        if (!enabled || !(player instanceof Player p)) return enabled ? "N/A" : none;
        LimitCacheEntry limit = plugin.getTransactionLimiter().getTransactionLimit(p, shopId, itemId, buy);
        return limit != null && limit.baseLimit > 0 ? String.valueOf(limit.remaining) : none;
    }

    private String nextReset(OfflinePlayer player, String shopId, String itemId, boolean buy, boolean enabled) {
        String none = plugin.getLangConfig().getPlaceholderNoLimit();
        if (!enabled || !(player instanceof Player p)) return enabled ? "N/A" : none;
        LimitCacheEntry limit = plugin.getTransactionLimiter().getTransactionLimit(p, shopId, itemId, buy);
        if (limit == null || limit.baseLimit <= 0) return none;
        return formatTimeRemaining(limit.nextAvailable, limit);
    }

    // ------------------------------------------------------------------ references

    /**
     * Parses {@code shop:item}. For compatibility with the old {@code buy_limit_shop_item} form, a reference
     * without ':' is split at the first '_' that yields an existing shop item. IDs written with '-' or spaces
     * replaced by '_' are also tried.
     */
    private String[] resolveRef(String ref) {
        int colon = ref.indexOf(':');
        if (colon > 0 && colon < ref.length() - 1) {
            String shopId = ref.substring(0, colon);
            String itemId = ref.substring(colon + 1);
            if (findItem(shopId, itemId) != null) return new String[] {shopId, itemId};
            String s2 = shopId.replace('-', '_').replace(' ', '_');
            String i2 = itemId.replace('-', '_').replace(' ', '_');
            if (findItem(s2, i2) != null) return new String[] {s2, i2};
            return null;
        }
        for (int i = ref.indexOf('_'); i > 0 && i < ref.length() - 1; i = ref.indexOf('_', i + 1)) {
            String shopId = ref.substring(0, i);
            String itemId = ref.substring(i + 1);
            if (findItem(shopId, itemId) != null) return new String[] {shopId, itemId};
        }
        return null;
    }

    private static ShopItem findItem(String shopId, String itemId) {
        try {
            Shop shop = ShopGuiPlusApi.getShop(shopId);
            return shop == null ? null : shop.getShopItem(itemId);
        } catch (Exception e) {
            return null;
        }
    }

    private static String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s);
    }

    // ------------------------------------------------------------------ limits formatting

    /**
     * Formats the time until a limit resets: a date for daily/weekly/monthly limits, otherwise "01h 30m 45s".
     */
    private String formatTimeRemaining(long millisRemaining, LimitCacheEntry limit) {
        if (millisRemaining <= 0) {
            return plugin.getLangConfig().getPlaceholderNoLimit();
        }

        LimitPeriod period = getPeriodForCooldown(limit.cooldown);
        if (period != LimitPeriod.NONE) {
            LocalDateTime resetTime = LocalDateTime.now().plus(millisRemaining, ChronoUnit.MILLIS);
            String pattern = plugin.getConfigLang().getString("limit.placeholders.dateTimeFormatter", "dd/MM/yyyy HH:mm:ss");
            try {
                return resetTime.format(DateTimeFormatter.ofPattern(pattern));
            } catch (IllegalArgumentException e) {
                return resetTime.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss"));
            }
        }

        long secondsRemaining = millisRemaining / 1000;
        long hours = secondsRemaining / 3600;
        long minutes = (secondsRemaining % 3600) / 60;
        long seconds = secondsRemaining % 60;

        if (hours > 0) {
            return String.format("%02dh %02dm %02ds", hours, minutes, seconds);
        } else if (minutes > 0) {
            return String.format("%02dm %02ds", minutes, seconds);
        } else {
            return String.format("%02ds", seconds);
        }
    }

    private LimitPeriod getPeriodForCooldown(int cooldown) {
        if (cooldown >= 31536000) return LimitPeriod.FOREVER;
        if (cooldown >= 2592000) return LimitPeriod.MONTHLY;
        if (cooldown >= 604800) return LimitPeriod.WEEKLY;
        if (cooldown >= 86400) return LimitPeriod.DAILY;
        return LimitPeriod.NONE;
    }

    public String setPlaceholders(Player player, String identifier) {
        return PlaceholderAPI.setPlaceholders(player, identifier);
    }
}
