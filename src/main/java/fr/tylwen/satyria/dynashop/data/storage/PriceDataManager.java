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
package fr.tylwen.satyria.dynashop.data.storage;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.google.gson.reflect.TypeToken;

import fr.tylwen.satyria.dynashop.price.DynamicPrice;

/** Stored dynamic prices ({@code data/prices.json}). */
public class PriceDataManager {
    private static final Logger LOGGER = Logger.getLogger("DynaShop");
    private final File file;
    private final Map<String, DynamicPrice> prices = new ConcurrentHashMap<>();

    public PriceDataManager(File file) {
        this.file = file;
    }

    /**
     * Loads the prices. If the file is unreadable, a copy is kept ({@code .corrupt-<timestamp>}) and the last
     * backup ({@code prices.json.bak}) is used instead, if there is one.
     */
    public void load() {
        Type type = new TypeToken<Map<String, DynamicPrice>>(){}.getType();
        Map<String, DynamicPrice> loaded;
        try {
            loaded = JsonStorage.loadFromFile(file, type, new HashMap<>());
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "[DynaShop] " + e.getMessage());
            loaded = loadBackup(type);
        }
        prices.clear();
        loaded.forEach((k, v) -> {
            if (k != null && v != null) prices.put(k, v);
        });
    }

    private Map<String, DynamicPrice> loadBackup(Type type) {
        File backup = new File(file.getPath() + ".bak");
        try {
            Map<String, DynamicPrice> data = JsonStorage.loadFromFile(backup, type, new HashMap<>());
            if (!data.isEmpty()) LOGGER.warning("[DynaShop] Loaded prices from " + backup.getName());
            return data;
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "[DynaShop] " + e.getMessage());
            return new HashMap<>();
        }
    }

    /** Saves in the background. */
    public void save() {
        CompletableFuture.runAsync(this::saveNow);
    }

    /** Saves on the calling thread (used by the periodic save and at shutdown). */
    public void saveNow() {
        try {
            JsonStorage.saveToFile(file, new HashMap<>(prices));
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.SEVERE, "[DynaShop] Could not save " + file.getName(), e);
        }
    }

    public DynamicPrice get(String key) {
        return prices.get(key);
    }

    public void set(String key, DynamicPrice price) {
        if (price == null) {
            prices.remove(key);
        } else {
            prices.put(key, price);
        }
    }

    public Map<String, DynamicPrice> getAll() {
        return prices;
    }

    public void remove(String key) {
        prices.remove(key);
        save();
    }
}
