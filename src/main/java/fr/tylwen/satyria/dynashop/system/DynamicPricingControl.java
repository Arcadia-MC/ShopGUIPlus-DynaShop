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
package fr.tylwen.satyria.dynashop.system;

import fr.tylwen.satyria.dynashop.DynaShopPlugin;
import fr.tylwen.satyria.dynashop.data.param.DynaShopType;
import fr.tylwen.satyria.dynashop.price.DynamicPrice;
import net.brcdev.shopgui.ShopGuiPlusApi;
import net.brcdev.shopgui.shop.Shop;
import net.brcdev.shopgui.shop.item.ShopItem;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Decides, per item, whether DynaShop's dynamic pricing applies.
 * <p>
 * An item whose dynamic pricing is <b>disabled</b> is handed back to ShopGUI+ untouched: it uses the
 * {@code buyPrice}/{@code sellPrice} of its ShopGUI+ config, has no DynaShop stock (unlimited buying and
 * selling), no DynaShop transaction limits, no tax, no inflation, no history and no price movement.
 * <p>
 * Resolution order (first match wins):
 * <ol>
 *   <li>Runtime override set with {@code /dynashop pricing} or the API ({@code pricing-overrides.yml})</li>
 *   <li>Per-item {@code dynaShop.enabled} in the ShopGUI+ shop file</li>
 *   <li>{@code dynamic-pricing.disabled-items} ({@code shop:item}, {@code shop:*})</li>
 *   <li>{@code dynamic-pricing.disabled-shops}</li>
 *   <li>{@code dynamic-pricing.enabled} (global switch, default {@code true})</li>
 * </ol>
 */
public class DynamicPricingControl {

    /** Where an item's enabled/disabled state comes from. Exposed through placeholders and the API. */
    public enum Source {
        OVERRIDE, ITEM_CONFIG, DISABLED_ITEMS, DISABLED_SHOPS, GLOBAL, DEFAULT;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Resolved state of one item. */
    public record State(boolean enabled, Source source) {}

    private static final String OVERRIDES_FILE = "pricing-overrides.yml";

    private final DynaShopPlugin plugin;
    private final File overridesFile;

    private volatile boolean globalEnabled = true;
    private volatile Set<String> disabledShops = Collections.emptySet();
    private volatile Set<String> disabledItems = Collections.emptySet();

    /** shop:item (lower case) -> enabled. Insertion-ordered for stable listing. */
    private final Map<String, Boolean> overrides = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, State> stateCache = new ConcurrentHashMap<>();

    public DynamicPricingControl(DynaShopPlugin plugin) {
        this.plugin = plugin;
        this.overridesFile = new File(plugin.getDataFolder(), OVERRIDES_FILE);
        reload();
    }

    /** Re-reads config.yml values and the overrides file, and clears the resolution cache. */
    public final void reload() {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("dynamic-pricing");
        if (section != null) {
            globalEnabled = section.getBoolean("enabled", true);
            disabledShops = lowerSet(section.getStringList("disabled-shops"));
            disabledItems = lowerSet(section.getStringList("disabled-items"));
        } else {
            globalEnabled = true;
            disabledShops = Collections.emptySet();
            disabledItems = Collections.emptySet();
        }
        loadOverrides();
        stateCache.clear();
        clearDependentCaches();
    }

    /**
     * Clears every cached price. A toggle changes not only the item itself but also RECIPE items that use it as an
     * ingredient and LINK items that point to it, so all cached prices are dropped (toggles are rare).
     * Null-safe: also called from the constructor, before the plugin's caches exist.
     */
    private void clearDependentCaches() {
        try {
            if (plugin.getPriceCache() != null) plugin.getPriceCache().clear();
            if (plugin.getRecipeCache() != null) plugin.getRecipeCache().clear();
            if (plugin.getCalculatedPriceCache() != null) plugin.getCalculatedPriceCache().clear();
            if (plugin.getDisplayPriceCache() != null) plugin.getDisplayPriceCache().clear();
            if (plugin.getApiServer() != null) plugin.getApiServer().invalidateCache();
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.FINE, "Could not clear price caches", e);
        }
    }

    private static Set<String> lowerSet(java.util.List<String> values) {
        Set<String> set = ConcurrentHashMap.newKeySet();
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                set.add(v.trim().toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    private static String key(String shopId, String itemId) {
        return (shopId + ":" + itemId).toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ queries

    /** {@code true} if DynaShop may change the price of this item. */
    public boolean isEnabled(String shopId, String itemId) {
        return getState(shopId, itemId).enabled();
    }

    /** {@code true} if this item must behave exactly like a plain ShopGUI+ item. */
    public boolean isDisabled(String shopId, String itemId) {
        return !isEnabled(shopId, itemId);
    }

    /**
     * {@code true} if the item has a DynaShop configuration ({@code typeDynaShop} / {@code dynaShop.*Type})
     * and its dynamic pricing is enabled. This is the set of items the plugin actively manages.
     */
    public boolean isManaged(String shopId, String itemId) {
        return isEnabled(shopId, itemId) && plugin.getShopConfigManager().isDynaShopConfigured(shopId, itemId);
    }

    public State getState(String shopId, String itemId) {
        if (shopId == null || itemId == null) {
            return new State(true, Source.DEFAULT);
        }
        return stateCache.computeIfAbsent(key(shopId, itemId), k -> resolve(shopId, itemId, k));
    }

    private State resolve(String shopId, String itemId, String k) {
        Boolean override = overrides.get(k);
        if (override != null) {
            return new State(override, Source.OVERRIDE);
        }

        java.util.Optional<Boolean> itemFlag = plugin.getShopConfigManager().getDynamicPricingFlag(shopId, itemId);
        if (itemFlag.isPresent()) {
            return new State(itemFlag.get(), Source.ITEM_CONFIG);
        }

        String shopLower = shopId.toLowerCase(Locale.ROOT);
        if (disabledItems.contains(k) || disabledItems.contains(shopLower + ":*")) {
            return new State(false, Source.DISABLED_ITEMS);
        }
        if (disabledShops.contains(shopLower)) {
            return new State(false, Source.DISABLED_SHOPS);
        }
        if (!globalEnabled) {
            return new State(false, Source.GLOBAL);
        }
        return new State(true, Source.DEFAULT);
    }

    public boolean isGlobalEnabled() {
        return globalEnabled;
    }

    public Set<String> getDisabledShops() {
        return Collections.unmodifiableSet(disabledShops);
    }

    public Set<String> getDisabledItems() {
        return Collections.unmodifiableSet(disabledItems);
    }

    /** Snapshot of runtime overrides (shop:item -> enabled), sorted. */
    public Map<String, Boolean> getOverrides() {
        synchronized (overrides) {
            return new TreeMap<>(overrides);
        }
    }

    // ------------------------------------------------------------------ runtime overrides

    /**
     * Forces dynamic pricing on or off for one item until {@link #clearOverride} is called.
     * Persisted in {@code pricing-overrides.yml}; survives restarts and reloads.
     */
    public void setOverride(String shopId, String itemId, boolean enabled) {
        overrides.put(key(shopId, itemId), enabled);
        afterOverrideChange(shopId, itemId);
    }

    /** Removes a runtime override; the item falls back to its configured state. Returns whether one existed. */
    public boolean clearOverride(String shopId, String itemId) {
        boolean existed = overrides.remove(key(shopId, itemId)) != null;
        if (existed) {
            afterOverrideChange(shopId, itemId);
        }
        return existed;
    }

    private void afterOverrideChange(String shopId, String itemId) {
        stateCache.clear();
        saveOverrides();
        plugin.invalidatePriceCache(shopId, itemId, null);
        clearDependentCaches();
    }

    private void loadOverrides() {
        synchronized (overrides) {
            overrides.clear();
            if (!overridesFile.exists()) {
                return;
            }
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(overridesFile);
            ConfigurationSection section = yaml.getConfigurationSection("overrides");
            if (section == null) {
                return;
            }
            for (String shopId : section.getKeys(false)) {
                ConfigurationSection shop = section.getConfigurationSection(shopId);
                if (shop == null) continue;
                for (String itemId : shop.getKeys(false)) {
                    overrides.put(key(shopId, itemId), shop.getBoolean(itemId));
                }
            }
        }
    }

    private synchronized void saveOverrides() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(java.util.List.of(
            "DynaShop runtime dynamic-pricing overrides.",
            "Managed by '/dynashop pricing' and the API (POST/DELETE /api/v1/pricing/<shop>/<item>).",
            "true = dynamic pricing forced ON, false = forced OFF (plain ShopGUI+ item)."));
        for (Map.Entry<String, Boolean> e : getOverrides().entrySet()) {
            int sep = e.getKey().indexOf(':');
            if (sep <= 0) continue;
            yaml.set("overrides." + e.getKey().substring(0, sep) + "." + e.getKey().substring(sep + 1), e.getValue());
        }
        try {
            // temp file + atomic move: a crash or a concurrent save never leaves a truncated file
            fr.tylwen.satyria.dynashop.data.storage.JsonStorage.writeAtomically(overridesFile,
                yaml.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Could not save " + OVERRIDES_FILE, ex);
        }
    }

    // ------------------------------------------------------------------ static ShopGUI+ price

    /**
     * Builds the price of a disabled item from its ShopGUI+ configuration only: no DynaShop stock, no min/max
     * band, no growth/decay, no inflation and no enchantment multiplier. Stock is {@code -1} (unlimited).
     */
    public DynamicPrice createStaticPrice(String shopId, String itemId) {
        double buy = -1;
        double sell = -1;
        ShopItem shopItem = findShopItem(shopId, itemId);
        if (shopItem != null) {
            buy = shopItem.getBuyPrice();
            sell = shopItem.getSellPrice();
        } else {
            buy = plugin.getShopConfigManager().getItemValue(shopId, itemId, "buyPrice", Double.class).orElse(-1.0);
            sell = plugin.getShopConfigManager().getItemValue(shopId, itemId, "sellPrice", Double.class).orElse(-1.0);
        }

        DynamicPrice price = new DynamicPrice(buy, sell, buy, buy, sell, sell, 1.0, 1.0, 1.0, 1.0, -1, -1, -1, 1.0);
        // The constructor enforces DynaShop's minimum buy/sell margin; a plain ShopGUI+ item must keep its exact
        // configured prices (even buy <= sell), so set them back. min == max == price, so no clamping happens.
        price.setBuyPrice(buy);
        price.setSellPrice(sell);
        price.setDynaShopType(DynaShopType.NONE);
        price.setBuyTypeDynaShop(DynaShopType.NONE);
        price.setSellTypeDynaShop(DynaShopType.NONE);
        return price;
    }

    private static ShopItem findShopItem(String shopId, String itemId) {
        try {
            Shop shop = ShopGuiPlusApi.getShop(shopId);
            return shop == null ? null : shop.getShopItem(itemId);
        } catch (Exception e) {
            return null;
        }
    }
}
