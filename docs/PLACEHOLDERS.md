# Placeholders

DynaShop has two kinds of placeholders:

1. **Shop GUI placeholders**: `%dynashop_current_...%` written in the **lore of ShopGUI+ items**. DynaShop fills them in for each item shown in the shop and amount-selection menus, and refreshes them while the menu is open. They work **without** PlaceholderAPI.
2. **PlaceholderAPI placeholders**: `%dynashop_...%` usable anywhere PlaceholderAPI works (scoreboards, holograms, chat, menus from other plugins). Requires PlaceholderAPI.

All values come from the live price pipeline, the same one used when a player actually buys or sells, so what is displayed is what is charged.

---

## 1. Shop GUI placeholders (item lore)

Write them in the `lore` of an item in `plugins/ShopGUIPlus/shops/<shop>.yml`:

```yaml
diamond:
  type: item
  item:
    material: DIAMOND
    lore:
      - "%dynashop_current_dynamic_status%"
      - "&7Buy: &a%dynashop_current_buy%"
      - "&7Sell: &c%dynashop_current_sell%"
      - "&7Trend: %dynashop_current_buy_trend% %dynashop_current_buy_variation%"
      - "&7Stock: &f%dynashop_current_colored_stock_ratio%"
      - "%dynashop_current_buy_limit_status%"
  typeDynaShop: DYNAMIC
  buyPrice: 1000
  sellPrice: 800
```

In the amount-selection menu, prices are multiplied by the selected quantity.

### Prices

| Placeholder | Example | Notes |
|---|---|---|
| `%dynashop_current_buyPrice%` | `1,012.5` | Formatted with ShopGUI+'s `numberFormat` |
| `%dynashop_current_sellPrice%` | `897.1` | |
| `%dynashop_current_buyMinPrice%` / `buyMaxPrice` | `800` / `1,200` | |
| `%dynashop_current_sellMinPrice%` / `sellMaxPrice` | `700` / `1,100` | |
| `%dynashop_current_buy%` | `$1,012.5 (800 - 1,200)` | Currency + price + range. The range is omitted when the price cannot move (fixed price or dynamic pricing disabled) |
| `%dynashop_current_sell%` | `$897.1 (700 - 1,100)` | |
| `%dynashop_current_buyPrice_currency%` (and `sellPrice`, `buyMinPrice`, `buyMaxPrice`, `sellMinPrice`, `sellMaxPrice`) | `$1,012.5` / `1,012.5 🪨` | With the shop's currency from ShopGUI+ (`currencies.prefixes/suffixes`) |
| `%dynashop_current_currency_prefix%` / `%dynashop_current_currency_suffix%` | `$` / `` | |
| `%dynashop_current_buy_modifier%` / `sell_modifier` | `90%` | The player's ShopGUI+ price modifier |

### Dynamic pricing state (new in 2.0)

| Placeholder | Values |
|---|---|
| `%dynashop_current_dynamic_status%` | `prices.placeholder.dynamic` ("Dynamic price") when DynaShop prices the item, otherwise `prices.placeholder.fixed` ("Fixed price"), both from lang.yml |
| `%dynashop_current_dynamic_enabled%` | `true` / `false` |
| `%dynashop_current_mode%` | `DYNAMIC`, `STOCK`, `STATIC_STOCK`, `RECIPE`, `LINK`, `NONE` (no DynaShop config) or `DISABLED` |

### Stock

| Placeholder | Example |
|---|---|
| `%dynashop_current_stock%` | `1,250` |
| `%dynashop_current_maxstock%` | `10,000` |
| `%dynashop_current_stock_ratio%` | `1,250/10,000` |
| `%dynashop_current_colored_stock_ratio%` | Ratio coloured by fill level; "Out of stock" / "Full stock" from lang.yml |

### Trends

| Placeholder | Example |
|---|---|
| `%dynashop_current_buy_trend%` / `sell_trend` | `↑` `↓` `→` (lang.yml `prices.placeholder.trend`) |
| `%dynashop_current_buy_variation%` / `sell_variation` | `+1.3%` |

### Per-player limits

| Placeholder | Example |
|---|---|
| `%dynashop_current_buy_limit%` / `sell_limit` | `48` remaining |
| `%dynashop_current_buy_reset_time%` / `sell_reset_time` | `04/12/2026 00:00:00` or `01h 30m 45s` |
| `%dynashop_current_buy_countdown%` / `sell_countdown` | Remaining amount, or time left once the limit is reached |
| `%dynashop_current_buy_limit_status%` / `sell_limit_status` | "Remaining: 48" or "Limit reached! Next buy in 01h 30m" (lang.yml) |

### Automatic line hiding

So that one lore works for every item, a line is **removed** when its placeholder has nothing to show:

| Line contains | Hidden when |
|---|---|
| `buyPrice`, `buy` | The item cannot be bought (`buyPrice: -1`) and ShopGUI+ `hideBuyPriceForUnbuyable` is true |
| `sellPrice`, `sell` | The item cannot be sold and `hideSellPriceForUnsellable` is true |
| `stock`, `maxstock`, `stock_ratio`, `colored_stock_ratio` | The item has no DynaShop stock (not a stock mode, or dynamic pricing **disabled**) |
| `buy_limit`, `sell_limit`, `*_reset_time`, `*_limit_status`, `*_countdown` | No limit applies (no `limit:` section, or dynamic pricing **disabled**) |
| `buy_trend`, `sell_trend`, `*_variation` | No history yet, or dynamic pricing **disabled** |
| `buy_modifier`, `sell_modifier` | The modifier is 100% |

This is why a disabled item shows just its ShopGUI+ price, with no stock, limit or trend lines.

### Refresh rate

Open menus refresh every `gui.refresh.default-items` ms (default 1000). Items listed in `cache.critical-items` refresh every `gui.refresh.critical-items` ms and always bypass the display cache.

---

## 2. PlaceholderAPI placeholders

### Item placeholders: `%dynashop_<field>_<shop>:<item>%`

`<shop>` and `<item>` are the ShopGUI+ IDs. Example: `%dynashop_buy_price_ores:diamond%`.

| Field | Example | Notes |
|---|---|---|
| `buy_price`, `sell_price` | `1012.5` | **Plain number** (no grouping, `.` decimals, up to 4 decimals): safe in math and conditions. `N/A` if not buyable/sellable |
| `buy_min_price`, `buy_max_price`, `sell_min_price`, `sell_max_price` | `800` | Plain number |
| `buy_price_formatted`, `sell_price_formatted`, `buy_min_price_formatted`, ... | `1,012.5` | ShopGUI+ number format |
| `buy_price_currency`, `sell_price_currency` | `$1,012.5` | Formatted, with the shop's currency |
| `currency_prefix`, `currency_suffix` | `$` | Also as `%dynashop_currency_prefix_<shop>%` |
| `stock`, `min_stock`, `max_stock` | `1,250` | `∞` (lang.yml `stock.placeholder.unlimited`) when DynaShop does not limit the stock |
| `stock_unlimited` | `true` / `false` | |
| `dynamic_enabled` | `true` / `false` | Whether DynaShop prices the item |
| `dynamic_status` | `Dynamic price` / `Fixed price` | lang.yml texts |
| `dynamic_source` | `default`, `override`, `item_config`, `disabled_items`, `disabled_shops`, `global` | Which rule decided ([details](DYNAMIC_PRICING.md#which-setting-wins)) |
| `mode` | `DYNAMIC`, `STOCK`, ..., `NONE`, `DISABLED` | |
| `limit_buy_remaining`, `limit_sell_remaining` | `48` | For the viewing player; `∞` when there is no limit |
| `buy_limit`, `sell_limit` | `48` | Same as above (older names) |
| `next_buy_reset`, `next_sell_reset` | `01h 30m 45s` | For the viewing player |

Examples:

```
%dynashop_buy_price_formatted_ores:diamond%      -> 1,012.5
%dynashop_buy_price_currency_ores:diamond%       -> $1,012.5
%dynashop_stock_ores:iron_ingot%                 -> 1,250
%dynashop_dynamic_status_ores:coal%              -> Fixed price
%dynashop_limit_buy_remaining_ores:diamond%      -> 48
```

### Current-item placeholders: `%dynashop_current_<field>%`

Through PlaceholderAPI, `current` means the item open in the player's ShopGUI+ **amount-selection** menu (outside it they return `N/A`). They accept every field of the table above, e.g. `%dynashop_current_dynamic_status%`, `%dynashop_current_stock%`, `%dynashop_current_mode%`, plus the GUI names `buyPrice`, `sellPrice`, `buyMinPrice`, `buyMaxPrice`, `sellMinPrice`, `sellMaxPrice` (formatted), `buy`, `sell`, `maxstock` and the `_currency` variants.

Inside ShopGUI+ item lores, the GUI placeholders of section 1 are used instead: they know which item each lore belongs to.

### Plugin-wide placeholders

| Placeholder | Value |
|---|---|
| `%dynashop_pricing_enabled%` | Global dynamic-pricing switch (`dynamic-pricing.enabled`) |
| `%dynashop_api_enabled%` | `true` while the REST API is running |
| `%dynashop_inflation_enabled%` | `true` / `false` |
| `%dynashop_inflation_factor%` | `1.0342` |

### Compatibility with 1.x names

Every 1.x placeholder still works. Fixed in 2.0:

- `buy_min_price_`, `buy_max_price_` and `sell_min_price_` cut the first character of the shop ID and read config keys that do not exist, so they always returned `N/A`. They now return the real bounds.
- `buy_price_` / `sell_price_` read the stored price only, which could lag behind cached trades. They now use the live price.
- `buy_limit_`, `sell_limit_`, `next_buy_reset_`, `next_sell_reset_` split `shop_item` on `_` and failed for IDs containing `_`. Use `shop:item`; the old form still works when it is unambiguous.
- `%dynashop_current_buy%` / `current_sell` no longer show a `(min - max)` range for items whose price cannot move.

### Customising texts

In `lang.yml`:

```yaml
prices:
  placeholder:
    dynamic: "&aDynamic price"
    fixed: "&7Fixed price"
stock:
  placeholder:
    unlimited: "∞"
limit:
  placeholders:
    no_limit: "∞"
```
