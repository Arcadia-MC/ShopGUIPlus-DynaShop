# Changelog

## 2.0.2

### Fixes
- Clean shutdown: Paper no longer warns "This plugin is not properly shutting down its async tasks". On disable, DynaShop now cancels its scheduled tasks first, lets any task that is already running finish (up to 10 s; long loops stop early), and only then saves and closes storage. If a task is still running after 10 s, the console shows where it is stuck.

## 2.0.1

### English by default
- Console messages and `/dynashop` command replies (including `/dynashop reload`) are now in English. Many were still in French.
- The default `lang.yml` is fully English; the Discord messages were French. A French version ships as `lang_fr.yml`.
- Existing `lang.yml` files are updated at startup: Discord messages that still have the old French default text switch to English, missing messages are added, and your own edits are kept. The previous file is saved as `lang.yml.bak`. To keep French, use `lang_fr.yml` (see [docs/CONFIGURATION.md](docs/CONFIGURATION.md)).

## 2.0.0

Upgrading from 1.x: read [docs/MIGRATION.md](docs/MIGRATION.md). Your `config.yml` needs the new `api:` and `dynamic-pricing:` sections.

### Web dashboard
- Rebuilt from scratch and served by the API server on the same port (`api.dashboard.enabled`); the old `web-dashboard` section and its separate server are gone.
- Flat design without gradients, light and dark themes, English and French, Lucide icons.
- New dependency-free SVG charts: price (line or candlesticks), volume, forecast with error band, RSI; crosshair tooltips, keyboard navigation and a table view for every chart.
- Market page with search, filters and sorting; item pages with stock gauge and market analysis; per-item dynamic-pricing switch for admins.
- No external resources (no CDN, web fonts or trackers), strict Content-Security-Policy; files served from the jar, never extracted.
- New `api.auth.public-read` for a public, read-only market page.
- Tokens are stored per API address in the browser: a link that points the dashboard at another server never receives your token.

### API
- New versioned REST API under `/api/v1`, the only external interface: `health`, `status`, `shops`, `shops/{shop}`, `shops/{shop}/items`, bulk `items` (filters `shop`, `dynamic`, `managed`, `mode`, `lang`), `items/{shop}/{item}`, `.../history`, `.../stats`, `.../trend`, `pricing`.
- Token authentication (`Authorization: Bearer` or `X-API-Key`), token auto-generated into `api-token.txt`; separate admin token for write endpoints.
- `PUT` / `DELETE /api/v1/pricing/{shop}/{item}` toggles dynamic pricing at runtime.
- CORS allow-list, per-IP rate limiting, response cache, ETag / `304`, gzip, consistent JSON errors.
- Configurable bind address, port and thread count. Restarted by `/dynashop reload`.
- Hardening: constant-time token checks, `api.rate-limit.trusted-proxies` for reverse proxies (`X-Forwarded-For` is ignored otherwise), IPv6 rate limiting per /64, bounded response and rate-limit caches, at most 50 shops per request, validated `lang` and URL encoding, timeouts for slow clients, `api-token.txt` readable by the owner only (Linux).

### Dynamic pricing controls
- Disable dynamic pricing per item (`dynaShop.enabled: false` or `typeDynaShop: DISABLED`), per list (`dynamic-pricing.disabled-items`, `shop:*`), per shop (`disabled-shops`) or globally (`dynamic-pricing.enabled`).
- Disabled items behave exactly like plain ShopGUI+ items: ShopGUI+ prices, unlimited buying and selling, no DynaShop stock, limits, tax, inflation, enchantment multipliers, history or price movement.
- `/dynashop pricing <status|enable|disable|reset|list>` with runtime overrides saved in `pricing-overrides.yml`.

### Performance and storage
- Price history stored in one gzip file (`data/history.json.gz`) instead of one file per item (about 1,800 files on large servers). Legacy files are imported, verified and removed automatically.
- Player limits stored in one file (`data/limits.json`) instead of one file per player, migrated automatically.
- Files are written only when data changed, and atomically (unique temp file, flushed to disk, then renamed). Two saves of the same file never overlap.
- An unreadable data file is never overwritten: it is kept as `<name>.corrupt-<date>` and logged; `prices.json` / `stocks.json` fall back to their `.bak`.
- The 1.x folders are deleted only after every legacy file was imported and the new file was read back and checked item by item. If any legacy file is unreadable, the folder is kept.
- Shutdown waits for a save in progress instead of interrupting it, and the final save is synchronous (prices, stock and metadata could previously be lost at shutdown).
- History snapshots only cover items DynaShop actively prices, at `history.save-interval`.
- Thread-safe price history and transaction-limit access (limits could fail to save while players traded).

### Placeholders
- New PlaceholderAPI fields: `dynamic_enabled`, `dynamic_status`, `dynamic_source`, `mode`, `stock_unlimited`, `min_stock`, `max_stock`, `*_formatted`, `limit_buy_remaining`, `limit_sell_remaining`, `currency_prefix` / `currency_suffix` per item; globals `pricing_enabled`, `api_enabled`, `inflation_enabled`, `inflation_factor`.
- New lore placeholders: `%dynashop_current_dynamic_status%`, `%dynashop_current_dynamic_enabled%`, `%dynashop_current_mode%`.
- `%dynashop_current_<field>%` through PlaceholderAPI resolves the item open in the amount-selection menu.
- Fixed: `buy_min_price_`, `buy_max_price_`, `sell_min_price_` always returned `N/A`; limit and reset placeholders broke on IDs containing `_`; `buy_price_` could lag behind the live price.
- Price placeholders return plain numbers; `_formatted` variants for display.
- Disabled items show no stock, limit or trend lines, and no min-max range.
- `%dynashop_current_...%` through PlaceholderAPI works in shops whose title uses `%page%`; `current_buy` / `current_sell` include the currency; every price field accepts `_currency`.

### Fixes
- `gui.refresh.*` and `cache.critical-items` are now read (the code read different keys than the default config).
- Nested item settings in shop files could resolve against the wrong section.
- `/dynashop purgehistory` now checks a permission (`dynashop.admin.history`) and rejects invalid numbers.
- `history.auto-purge` is honoured; `history.enabled` can be switched with `/dynashop reload`.
- A LINK or RECIPE item is no longer limited by the stock of a linked item or ingredient whose dynamic pricing is disabled.
- Toggling an item, or `/dynashop reload`, refreshes the cached prices of RECIPE and LINK items that depend on it.
- Per-item settings (`dynaShop.enabled`) read while ShopGUI+ was still loading are re-read once shops are loaded.
- RSI in the market analysis now uses Wilder's smoothing (values were wrong after the first point). Forecast and signal dates carry the server's UTC offset.
- Material translations no longer disappear after 24 hours of uptime, and a missing translation file is logged once instead of on every lookup.
- `/dynashop reload` no longer drops queued transaction-limit records.
- **Behaviour change**: nested item keys in shop files are now read whatever their letter case (`BuyDynamic.min`, `Limit.buy`, `Stock.max`...). They were silently ignored before, so items written that way may start moving or enforcing limits after the update.

### Documentation
- Rewritten: README, README-FR and `docs/` (API, dynamic pricing, placeholders, configuration, migration). Discord and recipe guides moved under `docs/`.
