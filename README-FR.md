# ShopGUI+ DynaShop

Addon d'économie dynamique pour [ShopGUI+](https://www.spigotmc.org/resources/shopgui-1-8-1-21.6515/) : prix qui réagissent à l'offre et à la demande, stocks limités, prix calculés par recette, limites de transaction, taxes, inflation, et une API REST pour les outils externes.

*[English version](README.md). La documentation détaillée (dossier `docs/`) est en anglais.*

## Fonctionnalités

- **Prix dynamiques** : les prix d'achat et de vente évoluent à chaque transaction, entre les bornes que vous fixez.
- **Stock** : un item peut avoir un stock limité qui fait varier son prix.
- **Prix par recette** : le prix d'un item crafté est calculé à partir de ses ingrédients, avec validation des recettes vanilla.
- **Items liés** : un item copie le prix d'un autre, ou lie son min/max à celui-ci (`minLink` / `maxLink`).
- **Contrôle par item** : désactivez le prix dynamique pour un item, un shop ou tout le serveur. Un item désactivé se comporte exactement comme un item ShopGUI+ classique : prix fixes de ShopGUI+, achat et vente illimités. Basculez-le à chaud avec `/dynashop pricing` ou l'API.
- **Limites de transaction** : limites d'achat/vente par joueur, avec cooldown journalier, hebdomadaire ou personnalisé.
- **Taxes et inflation** : puits monétaire optionnel et dérive des prix sur le long terme.
- **Placeholders** : prix, stock, tendances, limites et état du prix dynamique dans les lores des shops et via PlaceholderAPI.
- **Tableau de bord web** : page marché et graphiques par item (courbe, bougies, volume, prévision, RSI) avec vue tableau, thèmes clair et sombre, servi par le plugin. Sans CDN, fonctionne hors ligne.
- **API REST** : API JSON versionnée, authentification par jeton, endpoints groupés, historique des prix (OHLC), statistiques et tendances, pour sites web, tableaux de bord et bots.
- **Discord** : annonces et commandes via DiscordSRV.
- **Léger sur le disque** : tout l'historique des prix tient dans un seul fichier compressé, et les fichiers ne sont réécrits que si les données ont changé.

## Prérequis

- Paper (ou un fork) **1.21+**, y compris **26.x** (testé sur Paper 26.3)
- Java 21+
- [ShopGUI+](https://www.spigotmc.org/resources/shopgui-1-8-1-21.6515/) et Vault
- [NBT-API](https://modrinth.com/plugin/nbtapi) (**2.16.1+** pour Minecraft 26.x)
- Optionnel : PlaceholderAPI (placeholders hors des menus de shop), DiscordSRV

## Démarrage rapide

1. Placez le jar dans `plugins/` et démarrez le serveur.
2. Dans un fichier de shop ShopGUI+, donnez un mode DynaShop à un item :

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
       - "&7Achat : &a%dynashop_current_buy%"
       - "&7Vente : &c%dynashop_current_sell%"
   ```

3. `/dynashop reload`.

Les items sans `typeDynaShop` restent des items ShopGUI+ classiques.

**Messages en français.** Les messages sont en anglais par défaut. Pour les avoir en français, supprimez `plugins/ShopGUIPlus-DynaShop/lang.yml`, renommez `lang_fr.yml` en `lang.yml` puis faites `/dynashop reload`. Les messages de la console restent en anglais.

### Désactiver le prix dynamique

```yaml
# Dans le fichier de shop ShopGUI+, sur un item :
dynaShop:
  enabled: false

# Ou dans config.yml de DynaShop, pour plusieurs items :
dynamic-pricing:
  enabled: true
  disabled-shops: ["spawners"]
  disabled-items: ["ores:coal", "farm:*"]
```

Ou en jeu : `/dynashop pricing disable ores coal`. Détails : [docs/DYNAMIC_PRICING.md](docs/DYNAMIC_PRICING.md#disabling-dynamic-pricing).

### API

Activez l'API dans `config.yml` (`api.enabled: true`) et redémarrez. Le tableau de bord est sur `http://votre-serveur:7070/` ; il demande le jeton de `plugins/ShopGUIPlus-DynaShop/api-token.txt` (ou mettez `api.auth.public-read: true` pour une page marché publique). Depuis du code :

```bash
curl -H "Authorization: Bearer <jeton>" http://votre-serveur:7070/api/v1/items?shop=ores
```

Le tableau de bord des versions 1.x a été remplacé par un nouveau, servi par l'API : l'API est la seule interface externe et le tableau de bord passe lui aussi par elle. Voir [docs/API.md](docs/API.md#8-web-dashboard) et [docs/MIGRATION.md](docs/MIGRATION.md).

## Documentation

| Page | Contenu |
|---|---|
| [Prix dynamiques](docs/DYNAMIC_PRICING.md) | Modes, configuration des items, limites, **désactivation du prix dynamique** |
| [Placeholders](docs/PLACEHOLDERS.md) | Placeholders des lores et de PlaceholderAPI |
| [API REST et tableau de bord](docs/API.md) | Mise en place, authentification, endpoints, exemples, tableau de bord web |
| [Configuration](docs/CONFIGURATION.md) | Toutes les options de `config.yml` et les fichiers de données |
| [Recettes](docs/RECIPES.md) | Prix par recette et validation vanilla |
| [Discord](docs/discord/SETUP.md) | Intégration DiscordSRV (en français) |
| [Mise à jour depuis 1.x](docs/MIGRATION.md) | Changements de la 2.0 et procédure |
| [Changelog](CHANGELOG.md) | Notes de version |

## Commandes et permissions

Alias : `/ds`, `/dshop`. Toutes les permissions sont réservées aux op par défaut.

| Commande | Permission | Description |
|---|---|---|
| `/dynashop reload` | `dynashop.reload` | Recharge la config, les langues, les shops, les interrupteurs de prix et l'API |
| `/dynashop pricing <status\|enable\|disable\|reset\|list> [shop] [item]` | `dynashop.admin.pricing` | Active/désactive le prix dynamique par item |
| `/dynashop limit <info\|reset\|resetall> <joueur> [shop] [item]` | `dynashop.admin.limit` | Consulter ou réinitialiser les limites d'un joueur |
| `/dynashop inflation <info\|enable\|disable\|reset\|update>` | `dynashop.admin` | Gérer l'inflation |
| `/dynashop purgehistory [jours]` | `dynashop.admin.history` | Supprime l'historique plus ancien que N jours (30 par défaut) |

`/dynashop` nécessite `dynashop.command`.

## Licence

[GNU Affero General Public License v3.0](LICENSE).
