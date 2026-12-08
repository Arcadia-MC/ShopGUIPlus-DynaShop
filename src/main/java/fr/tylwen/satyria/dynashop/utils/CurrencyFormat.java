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
package fr.tylwen.satyria.dynashop.utils;

import org.bukkit.ChatColor;

import net.brcdev.shopgui.ShopGuiPlusApi;
import net.brcdev.shopgui.provider.economy.EconomyProvider;
import net.brcdev.shopgui.shop.Shop;

/**
 * Currency prefix/suffix of a shop, taken from the economy ShopGUI+ uses for that shop
 * ({@code currencies.prefixes.<TYPE>} / {@code currencies.suffixes.<TYPE>} in ShopGUI+'s config).
 * Lets price placeholders show "100 🪨" for a CoinsEngine shop instead of a hardcoded "$100".
 */
public final class CurrencyFormat {

    /** Used only when ShopGUI+ cannot give us any economy provider (previous DynaShop behaviour). */
    private static final String LEGACY_PREFIX = "";
    private static final String LEGACY_SUFFIX = " $";

    private CurrencyFormat() {
    }

    /**
     * @return {prefix, suffix} for the given shop, colour codes translated, never null
     */
    public static String[] forShop(String shopId) {
        EconomyProvider provider = null;
        try {
            Shop shop = shopId != null ? ShopGuiPlusApi.getShop(shopId) : null;
            if (shop != null) {
                provider = shop.getEconomyProvider();
                if (provider == null && shop.getEconomyType() != null) {
                    provider = ShopGuiPlusApi.getPlugin().getEconomyManager().getEconomyProvider(shop.getEconomyType());
                }
            }
            if (provider == null) {
                provider = ShopGuiPlusApi.getPlugin().getEconomyManager().getDefaultEconomyProvider();
            }
        } catch (Exception | LinkageError e) {
            provider = null;
        }

        if (provider == null) {
            return new String[] { LEGACY_PREFIX, LEGACY_SUFFIX };
        }
        return new String[] { colorize(provider.getCurrencyPrefix()), colorize(provider.getCurrencySuffix()) };
    }

    public static String prefix(String shopId) {
        return forShop(shopId)[0];
    }

    public static String suffix(String shopId) {
        return forShop(shopId)[1];
    }

    /**
     * Wraps an already formatted price with the shop's currency; "N/A"-style values are returned unchanged.
     */
    public static String wrap(String formattedPrice, String[] currency) {
        if (formattedPrice == null || formattedPrice.isEmpty() || formattedPrice.equals("N/A")) {
            return formattedPrice == null ? "N/A" : formattedPrice;
        }
        return currency[0] + formattedPrice + currency[1];
    }

    private static String colorize(String text) {
        return text == null ? "" : ChatColor.translateAlternateColorCodes('&', text);
    }
}
