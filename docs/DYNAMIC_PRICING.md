# Dynamic pricing

How DynaShop prices items, how to configure each item, and how to switch dynamic pricing off for specific items.

DynaShop reads its settings from your **ShopGUI+ shop files** (`plugins/ShopGUIPlus/shops/*.yml`). You add DynaShop keys next to the usual ShopGUI+ keys of an item.

---

## Modes

Each item picks a mode with `typeDynaShop`. An item without `typeDynaShop` is a plain ShopGUI+ item that DynaShop never touches.

| Mode | Price | Stock | Use it for |
|---|---|---|---|
| `DYNAMIC` | Rises when players buy, falls when they sell, between min and max | Unlimited | Most tradeable goods |
| `STOCK` | Depends on how full the stock is | Limited; buying empties it, selling fills it | Scarce goods with a real supply |
| `STATIC_STOCK` | Fixed (ShopGUI+ price) | Limited | Fixed price but finite quantity |
| `RECIPE` | Computed from the ingredients' prices × recipe multiplier | From the ingredients | Crafted items (blocks, tools...) |
| `LINK` | Copies another item's price and behaviour (`link: shop:item`) | The linked item's | Variants (e.g. deepslate ores) |

Buy and sell can use different modes:

```yaml
dynaShop:
  buyType: STOCK
  sellType: DYNAMIC
```

---

## Item configuration

### DYNAMIC

```yaml
diamond:
  type: item
  item: { material: DIAMOND, quantity: 1 }
  slot: 0
  typeDynaShop: DYNAMIC
  buyPrice: 1000
  sellPrice: 800
  buyDynamic:
    min: 800          # floor
    max: 1200         # ceiling
    growth: 1.0005    # × per item bought
    decay: 0.9998     # × per item sold
  sellDynamic:
    min: 600
    max: 1000
    growth: 1.0002
    decay: 0.9995
```

Omitted values fall back to `default.*` in config.yml. Instead of `min`/`max`, `default: true` derives them from the price with `default.price-min-multiply` / `price-max-multiply`. `minLink` / `maxLink: shop:item` tie the bounds to another item's current price.

### STOCK and STATIC_STOCK

```yaml
iron_ingot:
  typeDynaShop: STOCK
  buyPrice: 100
  sellPrice: 80
  stock:
    base: 1000         # starting stock
    min: 0
    max: 10000
    buyModifier: 1.0   # price sensitivity when the stock is low
    sellModifier: 1.0  # price sensitivity when the stock is high
```

Buying is refused when the stock is empty; selling is capped when it is full.

### RECIPE

```yaml
diamond_block:
  typeDynaShop: RECIPE
  recipe:
    type: SHAPED          # SHAPED, SHAPELESS, FURNACE, BLAST_FURNACE, SMOKER, BREWING, STONECUTTER, SMITHING
    pattern: ["XXX", "XXX", "XXX"]
    ingredients:
      X: ores:diamond     # shop:item, or a material name like DIAMOND
```

The price is the sum of the ingredients' prices times the multiplier in `recipe.<type>` (config.yml). Trades on a RECIPE item move its **ingredients'** prices. See [RECIPES.md](RECIPES.md) for vanilla recipe validation.

### LINK

```yaml
deepslate_diamond_ore:
  typeDynaShop: LINK
  link: ores:diamond_ore
```

### Transaction limits (any mode)

```yaml
limit:
  buy: 64          # max bought per player per period
  sell: 256
  cooldown: DAILY  # seconds, or DAILY / WEEKLY / MONTHLY / YEARLY / FOREVER
```

### Inflation category

`category: minerals` on an item (or on the shop) selects the rate in `inflation.categories`.

---

## Disabling dynamic pricing

A **disabled** item is handed back to ShopGUI+ and behaves exactly like a regular ShopGUI+ item:

| | Enabled (normal) | Disabled |
|---|---|---|
| Price | DynaShop's live price | The `buyPrice` / `sellPrice` from the ShopGUI+ shop file, unchanged |
| Price movement after trades | Yes | Never |
| DynaShop stock | Enforced (STOCK modes) | None: unlimited buying and selling |
| DynaShop transaction limits (`limit:`) | Enforced | Ignored |
| DynaShop tax | Applied (if enabled) | Not applied |
| Inflation, enchantment multipliers | Applied | Not applied |
| Price history | Recorded | Not recorded |
| Used as a recipe ingredient or link target | Moves with trades | Keeps its ShopGUI+ price, never moved, and never limits the recipe or linked item by stock |
| ShopGUI+ features (permissions, price modifiers, discounts) | Apply | Apply, as ShopGUI+ does them |

Its `typeDynaShop`, `buyDynamic`, `stock`... settings stay in the file and come back into effect when you enable it again. Its stored dynamic price and stock are kept as they were.

> **RECIPE and LINK items need their own prices before you disable them.** A disabled item uses only the `buyPrice` / `sellPrice` written in the shop file. RECIPE and LINK items often have none, because DynaShop computes their price. Without one, ShopGUI+ treats the item as it would any item without a price. Add `buyPrice` / `sellPrice` to such items before disabling them.

### Four ways to disable

**1. Per item, in the shop file** (permanent, versioned with your shops):

```yaml
coal:
  type: item
  item: { material: COAL, quantity: 1 }
  buyPrice: 5
  sellPrice: 1
  typeDynaShop: DYNAMIC
  dynaShop:
    enabled: false      # plain ShopGUI+ item
```

`typeDynaShop: DISABLED` is accepted as a shorthand.

**2. Lists in config.yml** (many items at once, without touching shop files):

```yaml
dynamic-pricing:
  enabled: true
  disabled-shops: ["spawners"]                # whole shops
  disabled-items: ["ores:coal", "farm:*"]     # shop:item, or shop:* for every item of a shop
```

**3. Runtime command** (instant, no reload; saved in `pricing-overrides.yml`):

```
/dynashop pricing disable ores coal
/dynashop pricing enable ores coal     # force on, even if config.yml disables it
/dynashop pricing reset ores coal      # remove the override
/dynashop pricing status ores coal     # shows enabled/disabled and why
/dynashop pricing list                 # every switch
```

Permission: `dynashop.admin.pricing` (op by default).

**4. REST API** (from a web panel or bot), with the admin token:

```
PUT    /api/v1/pricing/ores/coal   {"enabled": false}
DELETE /api/v1/pricing/ores/coal
```

See [API.md](API.md#5-write-endpoints-admin-token).

### Which setting wins

The first rule that matches decides:

1. Runtime override (`/dynashop pricing`, API, `pricing-overrides.yml`)
2. `dynaShop.enabled` on the item (or `typeDynaShop: DISABLED`)
3. `dynamic-pricing.disabled-items`
4. `dynamic-pricing.disabled-shops`
5. `dynamic-pricing.enabled` (global switch)

So `/dynashop pricing enable` can re-enable one item inside a disabled shop. The `source` shown by `/dynashop pricing status`, the API (`dynamicPricing.source`) and `%dynashop_dynamic_source_<shop>:<item>%` tells you which rule applied: `override`, `item_config`, `disabled_items`, `disabled_shops`, `global` or `default`.

`dynamic-pricing.enabled: false` is a global kill switch: every item behaves like a plain ShopGUI+ item until you turn it back on, except items explicitly enabled by rules 1 or 2.

### Showing the state to players

In item lores (ShopGUI+ shop files) or anywhere through PlaceholderAPI:

```yaml
lore:
  - "%dynashop_current_dynamic_status%"     # "Dynamic price" / "Fixed price" (lang.yml)
  - "&7Buy: &f%dynashop_current_buy%"
  - "&7Stock: &f%dynashop_current_stock%"   # line hidden when the item has no DynaShop stock
```

See [PLACEHOLDERS.md](PLACEHOLDERS.md).

---

## Price computation order

For an item with dynamic pricing enabled:

1. Base price from storage (last traded price), else the ShopGUI+ `buyPrice`/`sellPrice`.
2. Mode logic (DYNAMIC growth/decay, STOCK ratio, RECIPE sum, LINK copy).
3. Enchantment multipliers (`enchant_multipliers` in config.yml).
4. Inflation factor (if `inflation.enabled`).
5. The player's ShopGUI+ price modifiers, at purchase time.
6. Tax on the paid amount (if `tax.enabled`), after the transaction.

`pricing.calculation-mode: progressive` makes large purchases pay the average of the price as it moves during the purchase, instead of `unit price × quantity`.

Prices between trades: every `time-period` minutes, DYNAMIC items that have a `buyDynamic` / `sellDynamic` section drift: the buy price is multiplied by `default.price-decrease` and the sell price by `default.price-increase`, within their min/max. Disabled items never drift.
