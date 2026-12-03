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
package fr.tylwen.satyria.dynashop.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.logging.Level;

/**
 * Loads {@code lang.yml} and keeps it up to date with the defaults shipped in the jar.
 * <ul>
 *   <li>The file's {@code language} key picks the defaults: {@code fr} = {@code lang_fr.yml}, anything else =
 *       English {@code lang.yml}.</li>
 *   <li>Keys missing from the server's file are added from those defaults.</li>
 *   <li>English files only: a message that still has the old French default text (earlier versions shipped French
 *       Discord messages in {@code lang.yml}) is switched to the English default. Messages the owner edited are
 *       never touched.</li>
 *   <li>Before the file is rewritten, the previous one is copied to {@code lang.yml.bak}.</li>
 * </ul>
 */
public final class LangFileUpdater {

    private LangFileUpdater() {
    }

    public static YamlConfiguration load(JavaPlugin plugin, File file) {
        if (plugin.getResource("lang_fr.yml") != null && !new File(plugin.getDataFolder(), "lang_fr.yml").exists()) {
            plugin.saveResource("lang_fr.yml", false);
        }
        YamlConfiguration user = YamlConfiguration.loadConfiguration(file);
        boolean french = "fr".equalsIgnoreCase(user.getString("language", "").trim());
        YamlConfiguration defaults = resource(plugin, french ? "lang_fr.yml" : "lang.yml");
        if (defaults == null) {
            return user;
        }
        YamlConfiguration oldFrench = french ? null : resource(plugin, "lang_fr.yml");

        int added = 0;
        int switched = 0;
        for (String key : defaults.getKeys(true)) {
            if (defaults.isConfigurationSection(key)) {
                continue;
            }
            Object def = defaults.get(key);
            if (!user.contains(key, true)) {
                user.set(key, def);
                added++;
            } else if (oldFrench != null) {
                Object current = user.get(key);
                Object fr = oldFrench.get(key);
                if (fr != null && Objects.equals(current, fr) && !Objects.equals(fr, def)) {
                    user.set(key, def);
                    switched++;
                }
            }
        }
        if (added == 0 && switched == 0) {
            return user;
        }

        try {
            if (file.exists()) {
                Files.copy(file.toPath(), new File(file.getParentFile(), file.getName() + ".bak").toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
            }
            user.save(file);
            StringBuilder msg = new StringBuilder("Updated lang.yml:");
            if (switched > 0) msg.append(' ').append(switched).append(" French default message(s) switched to English;");
            if (added > 0) msg.append(' ').append(added).append(" new message(s) added;");
            msg.append(" previous file kept as lang.yml.bak.");
            if (switched > 0) msg.append(" For French messages use lang_fr.yml instead.");
            plugin.getLogger().info(msg.toString());
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not update lang.yml; using it in memory only", e);
        }
        return user;
    }

    private static YamlConfiguration resource(JavaPlugin plugin, String name) {
        try (InputStream in = plugin.getResource(name)) {
            if (in == null) {
                return null;
            }
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        }
    }
}
