# Upgrading from 1.x to 2.0

2.0 replaces the built-in website with a new dashboard served by the REST API, makes the API the only external interface, merges thousands of data files into a few, and adds per-item dynamic-pricing switches. Your shops, prices, stock and limits carry over.

## Steps

1. **Back up** `plugins/ShopGUIPlus-DynaShop/`.
2. Replace the jar and start the server once.
3. **Update `config.yml`**. Bukkit never adds new sections to an existing config.yml, so copy them in from the new default (`config.yml` inside the jar, or [CONFIGURATION.md](CONFIGURATION.md)):
   - delete the `web-dashboard:` section;
   - add the `api:` section (see below);
   - add the `dynamic-pricing:` section;
   - add `enabled: true` under `history:`.
4. Delete the folder `plugins/ShopGUIPlus-DynaShop/web/`. The new dashboard is served from the jar, so this folder is no longer used (the console reminds you while it exists).
5. `/dynashop reload` or restart.

## New dashboard, served by the API

The 1.x `web-dashboard` section is gone. The dashboard is now part of the API server: enable the API and open `http://<server-ip>:7070/`. It was redesigned (flat theme, new charts, table views, light/dark, keyboard support) and reads everything through the API, so the same data is available as JSON to your own site, panel or bot. Its files are served from the jar and never extracted to the plugin folder.

The 1.x dashboard was public. The new one asks for the API token unless you set `api.auth.public-read: true`.

```yaml
# 1.x                              # 2.0
web-dashboard:                     api:
  enabled: true                      enabled: true
  port: 7070                         port: 7070
                                     auth:
                                       enabled: true
                                       token: ""        # generated into api-token.txt
                                       admin-token: ""
                                       public-read: true  # public page, like 1.x
                                     dashboard:
                                       enabled: true
                                     cors:
                                       allowed-origins: ["https://your-site.example"]
```

If `web-dashboard` is still in config.yml, the console warns at startup and the API (and dashboard) stay off until you add `api.enabled: true`.

Endpoint changes:

| 1.x | 2.0 |
|---|---|
| `GET /api/shops` | `GET /api/v1/shops` |
| `GET /api/items?shop=x` | `GET /api/v1/shops/x/items` or `GET /api/v1/items?shop=x` |
| `GET /api/prices?shop=x&item=y&period=1d` | `GET /api/v1/items/x/y/history?period=1d` |
| `GET /api/price-stats?shop=x&item=y` | `GET /api/v1/items/x/y/stats` |
| `GET /api/shop-type?shop=x&item=y` | `GET /api/v1/items/x/y` (`mode`, `buyMode`, `sellMode`) |
| `GET /api/market-trends?shop=x&item=y` | `GET /api/v1/items/x/y/trend` |
| No authentication | `Authorization: Bearer <token>` on every endpoint except `/api/v1/health`, or none with `api.auth.public-read: true` |

New: bulk `GET /api/v1/items`, `/status`, `/stats`, dynamic-pricing state on every item, and admin write endpoints. Full reference: [API.md](API.md).

## Data files merged (FLATFILE)

| 1.x | 2.0 |
|---|---|
| `data/history/<shop>/<item>.json`: one file per item (about 1,800 on a large server) | `data/history.json.gz`: one compressed file |
| `data/limit/player/<uuid>.json`: one file per player | `data/limits.json`: one file |

On first start DynaShop imports the old files, writes the new one, **reads it back and checks every item**, and only then deletes the old folder. If anything fails, or any old file cannot be read, the old folder is kept (the console lists the unreadable files) and the import is retried at the next start; fix or delete those files to finish it. Expect a few seconds for very large histories. MySQL users are not affected.

Files are now written atomically and only when something changed, so backups, rsync or panel file managers see a handful of files instead of thousands.

## Behaviour changes

- **History** is recorded only for items DynaShop actively prices. Items without `typeDynaShop` (and disabled items) are no longer snapshotted every interval, since their price never changes. The snapshot interval now follows `history.save-interval` (previously fixed).
- **Config keys now honoured**: `gui.refresh.default-items` / `gui.refresh.critical-items` and `cache.critical-items` were documented but the code read `gui-refresh.*` and a top-level `critical-items`. Both spellings now work.
- **PlaceholderAPI fixes**: `buy_min_price_`, `buy_max_price_`, `sell_min_price_` returned `N/A`, and `buy_limit_` / `next_buy_reset_` broke on IDs with `_`. All fixed; prefer `shop:item` references. See [PLACEHOLDERS.md](PLACEHOLDERS.md#compatibility-with-1x-names).
- **Nested keys in any letter case**: settings such as `BuyDynamic.min`, `Limit.buy` or `Stock.max` were ignored by 1.x (only the exact lower-camel spelling worked). 2.0 reads them, so check items written that way: they may start moving or enforcing limits.
- `buy_price_<shop>:<item>` now returns a plain number (`1012.5`) usable in math. Use `buy_price_formatted_` for the formatted display.

## Messages are now English by default

From 2.0.1, console messages, command replies and the default `lang.yml` are in English. At startup, Discord messages in your `lang.yml` that still have the old French default text are switched to English (your own edits are kept; the old file is saved as `lang.yml.bak`). **To keep French messages**, delete `lang.yml`, rename `lang_fr.yml` to `lang.yml` and run `/dynashop reload`.

## New permissions

| Permission | Default | For |
|---|---|---|
| `dynashop.admin.pricing` | op | `/dynashop pricing` |
| `dynashop.admin.history` | op | `/dynashop purgehistory` (previously unchecked) |
| `dynashop.admin` | op | `/dynashop inflation` (now declared in plugin.yml) |
