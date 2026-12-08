# ShopGUI+ DynaShop

A dynamic economy addon for [ShopGUI+](https://www.spigotmc.org/resources/shopgui-1-8-1-21.6515/): prices that react to supply and demand, limited stock, recipe-based prices, transaction limits, taxes, inflation, and a REST API for external tools.

*[Version française](README-FR.md)*

## Features

- **Dynamic pricing**: buy and sell prices move with every trade, within the bounds you set.
- **Stock**: items can have a finite stock that drives their price.
- **Recipe pricing**: crafted items are priced from their ingredients, with vanilla recipe validation.
- **Linked items**: one item copies another's price, or ties its min/max to it (`minLink` / `maxLink`).
- **Per-item control**: switch dynamic pricing off for any item, shop or the whole server. Disabled items behave exactly like plain ShopGUI+ items: fixed ShopGUI+ prices and unlimited buying and selling. Toggle it live with `/dynashop pricing` or the API.
- **Transaction limits**: per-player buy/sell limits with daily, weekly or custom cooldowns.
- **Taxes and inflation**: an optional money sink and long-term price drift.
- **Placeholders**: live prices, stock, trends, limits and pricing state in shop item lores and through PlaceholderAPI.
- **Web dashboard**: a market page and per-item charts (line, candlesticks, volume, forecast, RSI) with table views, light and dark themes, served by the plugin. No CDN, works offline.
- **REST API**: versioned JSON API with token authentication, bulk endpoints, price history (OHLC), statistics and trends, for websites, dashboards and bots. The dashboard uses it too.
- **Discord**: announcements and commands through DiscordSRV.
- **Light on disk**: the whole price history is one compressed file, and files are written only when data changed.

## Requirements

- Paper (or a fork) **1.21+**, including **26.x** (tested on Paper 26.3)
- Java 21+
- [ShopGUI+](https://www.spigotmc.org/resources/shopgui-1-8-1-21.6515/) and Vault
- [NBT-API](https://modrinth.com/plugin/nbtapi) (**2.16.1+** for Minecraft 26.x)
- Optional: PlaceholderAPI (placeholders outside shop menus), DiscordSRV

## Quick start

1. Put the jar in `plugins/` and start the server.
2. In a ShopGUI+ shop file, give an item a DynaShop mode:

   ```yaml
   diamond:
     type: item
     item: { material: DIAMOND, quantity: 1 }
     slot: 0
     buyPrice: 1000
     sellPrice: 800
     typeDynaShop: DYNAMIC
     buyDynamic: { min: 800, max: 1200 }
     sellDynamic: { min: 600, max: 1000 }
     lore:
       - "%dynashop_current_dynamic_status%"
       - "&7Buy: &a%dynashop_current_buy%"
       - "&7Sell: &c%dynashop_current_sell%"
   ```

3. `/dynashop reload`.

Items without `typeDynaShop` stay plain ShopGUI+ items.

To open the web dashboard or feed a website or bot, enable the API in `config.yml` (`api.enabled: true`) and restart. The dashboard is at `http://your-server:7070/`; it asks for the token in `plugins/ShopGUIPlus-DynaShop/api-token.txt` (or set `api.auth.public-read: true` for a public market page). From code:

```bash
curl -H "Authorization: Bearer <token>" http://your-server:7070/api/v1/items?shop=ores
```

## Documentation

| Page | Content |
|---|---|
| [Dynamic pricing](docs/DYNAMIC_PRICING.md) | Modes, item configuration, limits, **disabling dynamic pricing** |
| [Placeholders](docs/PLACEHOLDERS.md) | Shop lore and PlaceholderAPI placeholders |
| [REST API & dashboard](docs/API.md) | Setup, authentication, endpoints, examples, web dashboard |
| [Configuration](docs/CONFIGURATION.md) | Every `config.yml` option and the data files |
| [Recipes](docs/RECIPES.md) | Recipe pricing and vanilla validation |
| [Discord](docs/discord/SETUP.md) | DiscordSRV integration |
| [Upgrading from 1.x](docs/MIGRATION.md) | What changed in 2.0 and how to update |
| [Changelog](CHANGELOG.md) | Release notes |

## Commands and permissions

Aliases: `/ds`, `/dshop`. Every permission defaults to op.

| Command | Permission | Description |
|---|---|---|
| `/dynashop reload` | `dynashop.reload` | Reload config, lang, shops, pricing switches and the API |
| `/dynashop pricing <status\|enable\|disable\|reset\|list> [shop] [item]` | `dynashop.admin.pricing` | Per-item dynamic-pricing switches |
| `/dynashop limit <info\|reset\|resetall> <player> [shop] [item]` | `dynashop.admin.limit` | Inspect or reset player limits |
| `/dynashop inflation <info\|enable\|disable\|reset\|update>` | `dynashop.admin` | Manage inflation |
| `/dynashop purgehistory [days]` | `dynashop.admin.history` | Delete price history older than N days (default 30) |

`/dynashop` itself requires `dynashop.command`.

## License

[GNU Affero General Public License v3.0](LICENSE).
