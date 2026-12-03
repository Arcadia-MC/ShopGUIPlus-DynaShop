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
// import fr.tylwen.satyria.dynashop.system.TransactionLimiter;
// import fr.tylwen.satyria.dynashop.system.TransactionLimiter.TransactionLimit;
import fr.tylwen.satyria.dynashop.data.cache.LimitCacheEntry;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

// import java.util.concurrent.CompletableFuture;
import java.util.UUID;

public class LimitSubCommand implements SubCommand {
    private final DynaShopPlugin plugin;
    
    public LimitSubCommand(DynaShopPlugin plugin) {
        this.plugin = plugin;
    }
    
    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (args.length < 1) {
            showUsage(sender);
            return true;
        }
        
        String subCommand = args[0].toLowerCase();
        
        switch (subCommand) {
            case "reset":
                return handleResetCommand(sender, args);
            case "info":
                return handleInfoCommand(sender, args);
            case "resetall":
                return handleResetAllCommand(sender, args);
            default:
                showUsage(sender);
                return true;
        }
    }
    
    private boolean handleResetCommand(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /dynashop limit reset <player> [shopID] [itemID]");
            return true;
        }
        
        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }
        
        if (args.length >= 4) {
            // Réinitialiser un item spécifique
            String shopID = args[2];
            String itemID = args[3];
            
            plugin.getTransactionLimiter().resetLimits(target, shopID, itemID)
                .thenAccept(success -> {
                    if (Boolean.TRUE.equals(success)) {
                        sender.sendMessage(ChatColor.GREEN + "Limits reset for " + target.getName() + " in " + shopID + ":" + itemID);
                    } else {
                        sender.sendMessage(ChatColor.RED + "Error while resetting limits.");
                    }
                });
        } else {
            // Réinitialiser toutes les limites du joueur
            plugin.getTransactionLimiter().resetAllLimits(target.getUniqueId())
                .thenAccept(count -> {
                    sender.sendMessage(ChatColor.GREEN + "All limits for " + target.getName() + 
                                    " have been reset (" + count + " entries affected).");
                });
        }
        
        return true;
    }
    
    private boolean handleInfoCommand(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /dynashop limit info <player> [shopID] [itemID]");
            return true;
        }
        
        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }
        
        if (args.length >= 4) {
            // Afficher les informations pour un item spécifique
            String shopID = args[2];
            String itemID = args[3];
            
            // Vérifier les limites pour l'achat
            LimitCacheEntry buyLimit = plugin.getTransactionLimiter().getTransactionLimit(target, shopID, itemID, true);
            if (buyLimit != null && buyLimit.getLimit() > 0) {
                sender.sendMessage(ChatColor.YELLOW + "Buy limits for " + target.getName() + " in " + shopID + ":" + itemID + ":");
                sender.sendMessage(ChatColor.YELLOW + "  Total limit: " + ChatColor.WHITE + buyLimit.baseLimit);
                sender.sendMessage(ChatColor.YELLOW + "  Remaining: " + ChatColor.WHITE + buyLimit.remaining);
                
                if (buyLimit.nextAvailable > 0) {
                    String formattedTime = formatTime(buyLimit.nextAvailable / 1000);
                    sender.sendMessage(ChatColor.YELLOW + "  Next reset in: " + ChatColor.WHITE + formattedTime);
                } else {
                    sender.sendMessage(ChatColor.YELLOW + "  Next reset: " + ChatColor.WHITE + "Available");
                }
            } else {
                sender.sendMessage(ChatColor.YELLOW + "No buy limit set for " + shopID + ":" + itemID);
            }
            
            // Vérifier les limites pour la vente
            LimitCacheEntry sellLimit = plugin.getTransactionLimiter().getTransactionLimit(target, shopID, itemID, false);
            if (sellLimit != null && sellLimit.getLimit() > 0) {
                sender.sendMessage(ChatColor.YELLOW + "Sell limits for " + target.getName() + " in " + shopID + ":" + itemID + ":");
                sender.sendMessage(ChatColor.YELLOW + "  Total limit: " + ChatColor.WHITE + sellLimit.baseLimit);
                sender.sendMessage(ChatColor.YELLOW + "  Remaining: " + ChatColor.WHITE + sellLimit.remaining);
                if (sellLimit.nextAvailable > 0) {
                    String formattedTime = formatTime(sellLimit.nextAvailable / 1000);
                    sender.sendMessage(ChatColor.YELLOW + "  Next reset in: " + ChatColor.WHITE + formattedTime);
                } else {
                    sender.sendMessage(ChatColor.YELLOW + "  Next reset: " + ChatColor.WHITE + "Available");
                }
            } else {
                sender.sendMessage(ChatColor.YELLOW + "No sell limit set for " + shopID + ":" + itemID);
            }
        } else {
            // Afficher les statistiques générales pour le joueur
            plugin.getTransactionLimiter().getStatistics().thenAccept(stats -> {
                sender.sendMessage(ChatColor.YELLOW + "Global statistics for " + target.getName() + ":");
                
                if (stats.containsKey("total_records")) {
                    sender.sendMessage(ChatColor.YELLOW + "  Total transactions: " + ChatColor.WHITE + stats.get("total_records"));
                }
                
                if (stats.containsKey("count_buy")) {
                    sender.sendMessage(ChatColor.YELLOW + "  Buys: " + ChatColor.WHITE + stats.get("count_buy"));
                }
                
                if (stats.containsKey("count_sell")) {
                    sender.sendMessage(ChatColor.YELLOW + "  Sells: " + ChatColor.WHITE + stats.get("count_sell"));
                }
                
                if (stats.containsKey("oldest_record")) {
                    sender.sendMessage(ChatColor.YELLOW + "  Oldest transaction: " + ChatColor.WHITE + stats.get("oldest_record"));
                }
            });
        }
        
        return true;
    }
    
    private boolean handleResetAllCommand(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /dynashop limit resetall <all|player>");
            return true;
        }
        
        String target = args[1].toLowerCase();
        
        if ("all".equals(target)) {
            sender.sendMessage(ChatColor.YELLOW + "Resetting all limits for all players...");
            // plugin.getTransactionLimiter().cleanupExpiredTransactions();
            plugin.getTransactionLimiter().resetAllLimits();
            sender.sendMessage(ChatColor.GREEN + "All limits have been reset.");
        } else {
            Player targetPlayer = Bukkit.getPlayer(target);
            if (targetPlayer == null) {
                // Essayer de chercher par UUID
                UUID targetUUID = null;
                try {
                    targetUUID = UUID.fromString(target);
                } catch (IllegalArgumentException e) {
                    // Ce n'est pas un UUID valide
                    sender.sendMessage(ChatColor.RED + "Player not found.");
                    return true;
                }
                
                final UUID finalUUID = targetUUID;
                plugin.getTransactionLimiter().resetAllLimits(finalUUID)
                    .thenAccept(count -> {
                        sender.sendMessage(ChatColor.GREEN + "All limits for player UUID:" + finalUUID + 
                                          " have been reset (" + count + " entries affected).");
                    });
            } else {
                plugin.getTransactionLimiter().resetAllLimits(targetPlayer.getUniqueId())
                    .thenAccept(count -> {
                        sender.sendMessage(ChatColor.GREEN + "All limits for " + targetPlayer.getName() + 
                                          " have been reset (" + count + " entries affected).");
                    });
            }
        }
        
        return true;
    }
    
    private void showUsage(CommandSender sender) {
        sender.sendMessage(ChatColor.YELLOW + "=== Limit management commands ===");
        sender.sendMessage(ChatColor.YELLOW + "/dynashop limit reset <player> [shopID] [itemID]" + ChatColor.GRAY + " - Reset limits");
        sender.sendMessage(ChatColor.YELLOW + "/dynashop limit info <player> [shopID] [itemID]" + ChatColor.GRAY + " - Show limit information");
        sender.sendMessage(ChatColor.YELLOW + "/dynashop limit resetall <all|player>" + ChatColor.GRAY + " - Reset all limits");
    }
    
    private String formatTime(long seconds) {
        if (seconds < 60) {
            return seconds + " seconds";
        } else if (seconds < 3600) {
            return (seconds / 60) + " minutes " + (seconds % 60) + " seconds";
        } else if (seconds < 86400) {
            return (seconds / 3600) + " hours " + ((seconds % 3600) / 60) + " minutes";
        } else {
            return (seconds / 86400) + " days " + ((seconds % 86400) / 3600) + " hours";
        }
    }

    @Override
    public String getName() {
        return "limit";
    }

    @Override
    public String getPermission() {
        return "dynashop.admin.limit";
    }

    @Override
    public String getDescription() {
        return "Manage player transaction limits";
    }

    @Override
    public String getUsage() {
        return "/dynashop limit [reset|info|resetall] <player> [shopID] [itemID]";
    }
}