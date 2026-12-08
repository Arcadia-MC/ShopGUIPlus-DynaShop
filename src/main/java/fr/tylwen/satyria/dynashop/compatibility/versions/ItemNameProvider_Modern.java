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
package fr.tylwen.satyria.dynashop.compatibility.versions;

import java.lang.reflect.Method;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import fr.tylwen.satyria.dynashop.compatibility.ItemNameProvider;

/**
 * Item names on Mojang-mapped servers (Paper 1.20.5+ and Minecraft 26.x).
 * <p>
 * These servers no longer put the version in the CraftBukkit package name
 * ({@code org.bukkit.craftbukkit.inventory.CraftItemStack}), so CraftItemStack is
 * located through the running server's own package instead.
 */
public class ItemNameProvider_Modern implements ItemNameProvider {

    private Method asNMSCopyMethod;
    private Method getHoverNameMethod;
    private Method getStringMethod;

    public ItemNameProvider_Modern() {
        try {
            String craftPackage = Bukkit.getServer().getClass().getPackage().getName();
            Class<?> craftItemStackClass = Class.forName(craftPackage + ".inventory.CraftItemStack");
            asNMSCopyMethod = craftItemStackClass.getMethod("asNMSCopy", ItemStack.class);

            Class<?> nmsItemStackClass = asNMSCopyMethod.getReturnType();
            getHoverNameMethod = nmsItemStackClass.getMethod("getHoverName");
            getStringMethod = getHoverNameMethod.getReturnType().getMethod("getString");
        } catch (Exception | LinkageError e) {
            asNMSCopyMethod = null;
        }
    }

    @Override
    public String getLocalizedName(ItemStack item, Player player) {
        if (!isCompatible() || item == null) return null;

        try {
            Object nmsItemStack = asNMSCopyMethod.invoke(null, item);
            Object nameComponent = getHoverNameMethod.invoke(nmsItemStack);
            return (String) getStringMethod.invoke(nameComponent);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public boolean isCompatible() {
        return asNMSCopyMethod != null && getHoverNameMethod != null && getStringMethod != null;
    }
}
