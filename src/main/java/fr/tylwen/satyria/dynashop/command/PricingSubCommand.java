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
package fr.tylwen.satyria.dynashop.command;

import fr.tylwen.satyria.dynashop.DynaShopPlugin;
import fr.tylwen.satyria.dynashop.api.ItemSnapshot;
import fr.tylwen.satyria.dynashop.system.DynamicPricingControl;
import net.brcdev.shopgui.ShopGuiPlusApi;
import net.brcdev.shopgui.shop.Shop;

import org.bukkit.command.CommandSender;

import java.util.Map;

/**
 * {@code /dynashop pricing <status|enable|disable|reset|list> [shop] [item]}
 * <p>
 * Turns dynamic pricing on or off for a single item at runtime. Changes are stored in
 * {@code pricing-overrides.yml} and take priority over config.yml and the shop files.
 */
public class PricingSubCommand implements SubCommand {

    private final DynaShopPlugin plugin;

    public PricingSubCommand(DynaShopPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (args.length == 0) {
            usage(sender);
            return true;
        }
        DynamicPricingControl control = plugin.getPricingControl();
        String action = args[0].toLowerCase();

        if (action.equals("list")) {
            sender.sendMessage("§e--- Dynamic pricing ---");
            sender.sendMessage("§7Global: " + (control.isGlobalEnabled() ? "§aenabled" : "§cdisabled"));
            sender.sendMessage("§7Disabled shops (config): §f" + (control.getDisabledShops().isEmpty() ? "-" : String.join(", ", control.getDisabledShops())));
            sender.sendMessage("§7Disabled items (config): §f" + (control.getDisabledItems().isEmpty() ? "-" : String.join(", ", control.getDisabledItems())));
            Map<String, Boolean> overrides = control.getOverrides();
            sender.sendMessage("§7Runtime overrides: §f" + (overrides.isEmpty() ? "-" : ""));
            overrides.forEach((k, v) -> sender.sendMessage("  §f" + k + " §7→ " + (v ? "§aenabled" : "§cdisabled")));
            return true;
        }

        if (args.length < 3) {
            usage(sender);
            return true;
        }
        String shopId = args[1];
        String itemId = args[2];
        if (!itemExists(shopId, itemId)) {
            sender.sendMessage("§cUnknown item §f" + shopId + ":" + itemId + "§c.");
            return true;
        }

        switch (action) {
            case "enable" -> {
                control.setOverride(shopId, itemId, true);
                sender.sendMessage("§aDynamic pricing §lenabled§a for §f" + shopId + ":" + itemId + "§a.");
            }
            case "disable" -> {
                control.setOverride(shopId, itemId, false);
                sender.sendMessage("§eDynamic pricing §ldisabled§e for §f" + shopId + ":" + itemId
                    + "§e: it now uses its ShopGUI+ prices with unlimited buying and selling.");
            }
            case "reset" -> {
                boolean had = control.clearOverride(shopId, itemId);
                sender.sendMessage(had
                    ? "§aOverride removed for §f" + shopId + ":" + itemId + "§a; configured behaviour restored."
                    : "§7No runtime override for §f" + shopId + ":" + itemId + "§7.");
            }
            case "status" -> { /* printed below */ }
            default -> {
                usage(sender);
                return true;
            }
        }
        if (plugin.getApiServer() != null) {
            plugin.getApiServer().invalidateCache();
        }
        printStatus(sender, shopId, itemId);
        return true;
    }

    private void printStatus(CommandSender sender, String shopId, String itemId) {
        DynamicPricingControl.State state = plugin.getPricingControl().getState(shopId, itemId);
        boolean configured = plugin.getShopConfigManager().isDynaShopConfigured(shopId, itemId);
        sender.sendMessage("§7" + shopId + ":" + itemId + " §8| §7dynamic pricing: "
            + (state.enabled() ? "§aenabled" : "§cdisabled") + " §8(§7source: " + state.source().id() + "§8)"
            + " §8| §7mode: §f" + ItemSnapshot.modeOf(plugin, shopId, itemId, state.enabled(), configured));
    }

    private static boolean itemExists(String shopId, String itemId) {
        try {
            Shop shop = ShopGuiPlusApi.getShop(shopId);
            return shop != null && shop.getShopItem(itemId) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private void usage(CommandSender sender) {
        sender.sendMessage("§eUsage: " + getUsage());
        sender.sendMessage("§7 status  §f- show whether DynaShop prices the item, and why");
        sender.sendMessage("§7 enable  §f- force dynamic pricing on");
        sender.sendMessage("§7 disable §f- plain ShopGUI+ item: config prices, unlimited buy/sell");
        sender.sendMessage("§7 reset   §f- remove the override, back to config.yml / shop file");
        sender.sendMessage("§7 list    §f- show all switches");
    }

    @Override
    public String getName() {
        return "pricing";
    }

    @Override
    public String getPermission() {
        return "dynashop.admin.pricing";
    }

    @Override
    public String getDescription() {
        return "Enable or disable dynamic pricing for an item";
    }

    @Override
    public String getUsage() {
        return "/dynashop pricing <status|enable|disable|reset|list> [shop] [item]";
    }
}
