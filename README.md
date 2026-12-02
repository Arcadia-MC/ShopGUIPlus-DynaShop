# ShopGUI+ DynaShop (Addon)

---

# 📖 ShopGUIPlus-DynaShop Wiki

## Table of Contents

- Main Features
- DynaShop Modes
- General Configuration
- Item Configuration by Mode
- Cache & Performance Management
- ShopGUIPlus GUI & DynaShop Placeholders Setup
- Limits & Cooldowns
- Taxation System
- Inflation System
- Reload & Best Practices
- Example ShopGUIPlus Config
- FAQ

---

## Main Features

- **Dynamic pricing**: Buy/sell prices evolve based on supply and demand.
- **Dynamic stock**: Items can have limited stock, affecting price.
- **Recipe-based pricing**: Automatic price calculation based on crafting recipe.
- **Taxation system**: Collect taxes on transactions with configurable rates.
- **Inflation system**: Simulate a realistic economy with prices changing over time.
- **Configurable cache system**: Choose between performance (`full` cache) and real-time data (`realtime`).
- **Dynamic placeholders**: Display prices, stock, min/max, etc. in item lores.
- **Transaction limits**: Per-player buy/sell limits per period.
- **Full ShopGUI+ compatibility**: Supports all shop types, pages, selection menus, etc.
- **minLink / maxLink**: Allows an item's min/max price to be linked to another item (even from another shop), for advanced price synchronization.
- **Web interface**: Visualize prices, volumes, trends, and more in a user-friendly web interface.
- **Multilingual support**: Available in multiple languages.

## Requirements

- Minecraft / Paper **1.21+**, including **26.x** (tested on Paper 26.3)
- Java 21+
- [ShopGUI+](https://www.spigotmc.org/resources/shopgui-1-8-1-21.6515/), Vault
- [NBT-API](https://modrinth.com/plugin/nbtapi) plugin (**2.16.1+** for Minecraft 26.x)
- PlaceholderAPI (optional, for `%dynashop_...%` placeholders outside the shop GUIs)

## Currency placeholders

Price placeholders such as `%dynashop_current_buyPrice%` return the number only. To show the currency of the
shop's own economy (Vault, EXP, CoinsEngine, ...) instead of hardcoding `$`, use:

| Placeholder | Example (Vault shop) | Example (CoinsEngine shop) |
|---|---|---|
| `%dynashop_current_buyPrice_currency%` / `%dynashop_current_sellPrice_currency%` | `$100` | `100 🪨` |
| `%dynashop_current_buyMinPrice_currency%`, `buyMaxPrice`, `sellMinPrice`, `sellMaxPrice` (same pattern) | `$10` | `10 🪨` |
| `%dynashop_current_currency_prefix%` / `%dynashop_current_currency_suffix%` | `$` / *(empty)* | *(empty)* / ` 🪨` |
| `%dynashop_buy_price_currency_<shop>:<item>%` / `%dynashop_sell_price_currency_<shop>:<item>%` | `$100` | `100 🪨` |
| `%dynashop_currency_prefix_<shop>%` / `%dynashop_currency_suffix_<shop>%` | `$` / *(empty)* | *(empty)* / ` 🪨` |

The prefix and suffix come from ShopGUI+'s `config.yml`:

```yaml
currencies:
  prefixes:
    VAULT: "$"
  suffixes:
    COINS_ENGINE: " 🪨"
```

## Licence

Ce projet est sous licence [GNU Affero General Public License v3.0](LICENSE) - voir le fichier LICENSE pour plus de détails.