# Configuration reference

Files in `plugins/ShopGUIPlus-DynaShop/`:

| File | Purpose |
|---|---|
| `config.yml` | Plugin settings (this page) |
| `lang.yml` | Messages and placeholder texts (English) |
| `lang_fr.yml` | The same messages in French. To use them, delete `lang.yml` and rename this file to `lang.yml` |
| `translations/translations_<lang>.yml` | Item names per language (used by the API's `lang` parameter) |
| `pricing-overrides.yml` | Runtime dynamic-pricing switches written by `/dynashop pricing` and the API. Edit with the command, not by hand |
| `api-token.txt` | Auto-generated API token (only when `api.auth.token` is empty) |
| `data/` | FLATFILE storage (see [Storage](#storage)) |

Item behaviour (modes, prices, stock, limits) is configured in the **ShopGUI+ shop files**: see [DYNAMIC_PRICING.md](DYNAMIC_PRICING.md).

After editing, run `/dynashop reload`. It reloads config.yml, lang.yml, the shop files, the pricing switches and restarts the API.

**lang.yml updates itself.** At startup, messages added in a new version are appended to your `lang.yml`, and the file's `language` key (`en` or `fr`) says which defaults to use. Your own wording is never replaced. The previous file is kept as `lang.yml.bak` whenever DynaShop rewrites it.

---

## `database`

```yaml
database:
  type: FLATFILE        # FLATFILE or MYSQL
  mysql:
    host: "localhost"
    port: 3306
    name: "dynashop"
    table-prefix: "dynashop"
    username: "root"
    password: ""
```

### Storage

**FLATFILE** keeps a handful of files in `data/`, whatever the number of items:

| File | Content |
|---|---|
| `prices.json` (+ `.bak`) | Current dynamic prices |
| `stocks.json` (+ `.bak`) | Current stock levels |
| `history.json.gz` | Price history of every item, gzip-compressed |
| `limits.json` | Per-player transaction-limit counters |
| `metadata.json` | Inflation factor and housekeeping |

Writes are atomic (temp file, flushed to disk, then renamed), so a crash never leaves a half-written file, and unchanged data is not rewritten. If a file cannot be read at startup, DynaShop logs an error and keeps it as `<name>.corrupt-<date>` instead of overwriting it; `prices.json` and `stocks.json` then fall back to their `.bak`. Send the `.corrupt-` file to support or restore it from a backup. Versions before 2.0 wrote one file per item (`data/history/<shop>/<item>.json`) and one per player (`data/limit/player/<uuid>.json`); they are merged automatically on first start (see [MIGRATION.md](MIGRATION.md)).

**MYSQL** stores everything in tables prefixed with `table-prefix`. Use it for networks or very large histories.

---

## `api`

The REST API and the web dashboard it serves. Full reference and examples: [API.md](API.md).

```yaml
api:
  enabled: false
  bind-address: "0.0.0.0"
  port: 7070
  threads: 4
  cache-seconds: 5
  auth:
    enabled: true
    token: ""
    admin-token: ""
    public-read: false     # true = reads need no token (public market page)
  dashboard:
    enabled: true          # web dashboard at http://<server-ip>:7070/
  cors:
    allowed-origins: []
  rate-limit:
    requests-per-minute: 120
    trusted-proxies: []    # your reverse proxy IPs, e.g. ["127.0.0.1"]
```

---

## `dynamic-pricing`

Turns DynaShop's pricing off for chosen items, which then behave exactly like plain ShopGUI+ items. Details: [DYNAMIC_PRICING.md](DYNAMIC_PRICING.md#disabling-dynamic-pricing).

```yaml
dynamic-pricing:
  enabled: true          # global switch
  disabled-shops: []     # ["spawners"]
  disabled-items: []     # ["ores:coal", "farm:*"]
```

---

## `history`

```yaml
history:
  enabled: true          # record price history (feeds the API's history/stats/trend)
  retention-days: 90     # points older than this are purged
  auto-purge: true       # purge daily (first run 3 h after start)
  save-interval: 15      # minutes per history point
```

Only items DynaShop actively prices are recorded: plain ShopGUI+ items and items with dynamic pricing disabled have a constant price and are skipped. Every `save-interval` minutes a snapshot point is added for each priced item that had no trade in that interval; trades inside an interval are merged into one OHLC point.

Manual purge: `/dynashop purgehistory [days]` (default 30 days; permission `dynashop.admin.history`).

---

## `pricing`, `time-period` and `default`

```yaml
time-period: 15              # minutes between automatic DYNAMIC price drifts

pricing:
  calculation-mode: "simple" # "simple" = unit price × quantity; "progressive" = average over the price movement

default:                     # used when an item does not set its own value
  price-min-multiply: 0.5    # min = price × this (with buyDynamic.default: true)
  price-max-multiply: 2.0
  price-min: 0.01
  price-max: 1000000.0
  price-margin: 0.1
  buy-growth-rate: 1.00005   # buy price × this per item bought
  buy-decay-rate: 0.99998
  sell-growth-rate: 1.00002
  sell-decay-rate: 0.99995   # sell price × this per item sold
  price-increase: 1.0001     # periodic drift of sell prices
  price-decrease: 0.9999     # periodic drift of buy prices
  stock-min: 0
  stock-max: 1000000
  stock-modifier: 0.5
```

---

## `recipe`

Multipliers applied to the ingredient cost of RECIPE items, and vanilla-recipe validation. See [RECIPES.md](RECIPES.md).

```yaml
recipe:
  shaped: 1.25
  shapeless: 1.25
  furnace: 1.1
  stonecutter: 1.5
  smithing: 1.5
  use-minecraft-validation: true
  enforce-minecraft-compliance: false
  prefer-vanilla: true
  allow-custom: true
  vanilla-bonus: 1.0
  min-profit-margin: 0.1
  optimization-criteria: "balanced"   # minimum_cost, maximum_availability, balanced, profit_maximization
```

---

## `cache` and `gui`

```yaml
cache:
  mode: "full"              # "full" = performance, "realtime" = shortest cache durations
  critical-items:           # always refreshed live in menus
    - "ores:diamond"
  durations:                # seconds
    price: 30
    display: 10
    recipe: 300
    stock: 20
    calculated: 60

gui:
  refresh:
    default-items: 1000     # ms between lore refreshes in open menus
    critical-items: 300     # ms for cache.critical-items
```

Every trade invalidates the cache of the traded item immediately, so caching never shows a stale price after a purchase or sale. The durations only bound how long a price can lag behind changes from other sources (periodic drift, inflation, linked items).

---

## `limit`

```yaml
limit:
  sound: "ENTITY_VILLAGER_NO"   # played when a limit blocks a trade
  time-reference: "first"       # "first": the period starts at the first trade; "last": at the most recent
```

Limits themselves are set per item (`limit.buy`, `limit.sell`, `limit.cooldown`): see [DYNAMIC_PRICING.md](DYNAMIC_PRICING.md#transaction-limits-any-mode).

---

## `tax`

```yaml
tax:
  enabled: false
  mode: "system"        # player = pay a real player; system = pay an account; remove = destroy the money
  receiver: "DynaShopBank"
  buy-rate: 5.0         # % of purchases
  sell-rate: 0.0        # % of sales
  log-transactions: false
```

Not applied to items with dynamic pricing disabled.

---

## `inflation`

```yaml
inflation:
  enabled: false
  base-rate: 0.5               # % per day
  transaction-multiplier: 0.001
  money-threshold: 1000000
  money-rate: 0.1
  deflation-rate: 0.05
  update-interval: 24          # hours
  max-factor: 5.0
  categories:                  # per item/shop "category:"
    minerals: 0.8
  items:                       # per shop:item
    ores:diamond: 1.5
```

Commands: `/dynashop inflation <info|enable|disable|reset|update>` (permission `dynashop.admin`). Not applied to items with dynamic pricing disabled.

---

## `enchant_multipliers`

Value multiplier per enchantment level, cumulative across enchantments:

```yaml
enchant_multipliers:
  SHARPNESS:
    1: 1.2
    5: 3.0
```

---

## `discord`

Announcements and commands through DiscordSRV. See [discord/SETUP.md](discord/SETUP.md).
