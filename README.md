# OCWO : Overly Complicated Water Overhaul

Mod Minecraft Java (26.3, Fabric ; NeoForge prévu) qui vise un cycle de l'eau complet : eau finie, pression, humidité des blocs, vapeur, nuages et pluie, pour que les rivières et les cascades se forment d'elles-mêmes.

OCWO est un **fork modifié de [PhysEx-Reborn](https://github.com/Sasai-Kudasai-BM/PhysEx-Reborn)** de Sasai_Kudasai_BM, sous licence **GPLv3** (voir `LICENSE` et `mod/ocwo/NOTICE.md`).

## État

- Fait : portage de PhysEx vers la 26.3 en projet multi-loader, pression de l'eau (charge hydraulique), seau à deux modes de ramassage, eau déplacée remontée à la surface, rendu de l'eau pleine sous un plafond, tests automatiques.
- En cours : humidité des blocs (classement des 1 286 blocs par matériau).
- Prévu : vapeur, nuages, vent, pluie locale, température, neige, génération du monde pré-humidifiée.

## Structure du dépôt

| Dossier | Contenu |
|---|---|
| `*.md` (racine) | Documents de conception, en français (sommaire ci-dessous) |
| `mod/ocwo/` | Le code du mod : modules `common`, `fabric`, `neoforge` (modèle MultiLoader) |
| `tools/` | Outils : liste des blocs extraite du jeu, pré-classement par matériau, page de classement |

## Compiler et tester

Depuis `mod/ocwo` (Java 25) :

```
gradlew.bat :fabric:build              # jar dans fabric/build/libs
gradlew.bat :fabric:runGameTest        # tests courants (~40 s)
gradlew.bat :fabric:runGameTestPerf    # tests de performance (~7 min)
gradlew.bat :fabric:runBlockDump       # extrait la liste des blocs dans tools/
```

## Débogage en jeu

Les informations d'OCWO sont dans l'écran de débogage du jeu (**F3**), sous forme de lignes comme celles de Minecraft. Trois entrées OCWO apparaissent dans la liste **F3+F6**, où l'on choisit pour chacune « toujours », « avec F3 » ou « jamais » :
- **`ocwo_water_at_head`** (affichée avec F3 par défaut) : l'eau à hauteur des yeux (niveau sur 8, chute, couche fluide), la **pression** (profondeur sous la surface libre la plus haute de la masse d'eau, en blocs et en niveaux) et l'état de la masse (équilibrée, transferts en attente avec la hauteur du point bas, ou analyse incomplète).
- **`ocwo_looking_at`** (affichée avec F3 par défaut) : identifiant et orientation du bloc visé, eau dans la case, matériau, humidité (unités, niveaux, capacité, pourcentage, stade), perméabilité de chaque face, « retient l'eau », eau fixe, changement d'état prévu, simulé en ce moment ou au repos. Si le regard traverse de l'eau, son niveau est affiché aussi.
- **`ocwo_simulation`** (à activer dans F3+F6) : coût du code de l'eau par tick (écoulement, pression, humidité), blocs humides actifs, file de pression, MSPT du serveur, quotas actuels avec l'échelle de simulation, accélération maximale et budget en temps. Réservée aux opérateurs en multijoueur (et au propriétaire d'un monde solo).

Fonctionnement :
- Les données sont calculées par le serveur (la pression et l'humidité n'existent que là). Le client ne les demande que tant que F3 affiche au moins une entrée OCWO, et le serveur ne les envoie, toutes les 10 ticks, qu'à ces joueurs. Quand personne ne les regarde, rien n'est calculé ni mesuré.
- Rien n'est envoyé si la règle de jeu `reducedDebugInfo` est activée.
- Les textes sont traduits (français et anglais) ; les noms des entrées dans F3+F6 restent ceux de Minecraft, qui ne les traduit pas.
- `/ocwo debug` rappelle seulement où trouver ces informations.
- Affichage dans le monde, par couches (opérateurs, ou propriétaire d'un monde solo) : `/ocwo debug <couche>` allume ou éteint une couche, `/ocwo debug all` et `/ocwo debug off` les allument ou les éteignent toutes, `/ocwo debug radius <8 à 128>` règle la distance (32 blocs par défaut). Les couches :
  - `reservoirs` : une ligne de particules le long des limites de chaque réservoir, à la surface. Bleu foncé pour une mer à sa hauteur d'origine, bleu clair pour un lac fermé, violet pour un réservoir ouvert, rose pour une partie trop petite pour être gérée d'un seul tenant, turquoise pour une autre eau qui paie avec sa surface. Des points orange marquent le sol saturé. Une étiquette au-dessus de chaque réservoir donne son numéro, son type, s'il est ouvert ou fermé, sa surface, son volume total (eau de ses colonnes plus le stock, en blocs et en niveaux), son stock ou sa dette, son niveau et son nombre de chunks.
  - `sources` : une colonne verte à chaque source de zone.
  - `sealed` : des points marron sur les blocs colmatés (sur 24 blocs).
  - `zones` : une ligne jaune le long des limites des zones de 4 × 4 chunks, des poteaux à leurs coins, et une étiquette avec la réserve (nappe), les nuages et les sources de la zone.
  - `sponges` : des points rouges sur les éponges (sur 32 blocs).
  - Le serveur n'envoie rien tant qu'aucune couche n'est allumée ; ensuite, une fois par seconde, il envoie ce qui est proche, au seul joueur qui l'a demandé. La ligne « OCWO affichage » de F3 (groupe réservoirs) donne le temps de calcul et la taille envoyée.
  - Une nouvelle couche s'ajoute dans `DebugLayers` (un nom, un texte, ce qu'elle marque).
- La touche **M** (réglable dans les contrôles, catégorie OCWO) ouvre la carte OCWO vue de dessus (opérateurs). Chaque case de 4 × 4 blocs prend la couleur du plus grand réservoir qui s'y trouve. On y voit aussi, en gris, les chunks pas encore générés, les limites des zones avec leur réserve et leurs nuages, les sources et le joueur. Chaque couche s'allume ou s'éteint par un bouton. On glisse pour déplacer la carte, la molette zoome jusqu'à 32 chunks autour du centre. Le survol donne le détail, et un clic sur un réservoir l'écrit dans le chat. Le jeu continue derrière la carte, qui se met à jour toutes les 2 secondes. Le serveur ne la calcule que sur demande, en 2 à 5 ms, et elle pèse jusqu'à 80 Ko.
- `/ocwo reservoirs list [page]` liste tous les réservoirs connus de la dimension, chargés ou non, les plus grands d'abord. Un clic sur une ligne lance `/ocwo reservoirs info <n°>`, qui donne le détail. Le lien `[Y aller]` lance `/ocwo reservoirs goto <n°>`, réservé aux opérateurs et au mode créatif ou spectateur.
- `/ocwo moisture [x y z]` donne le détail de l'humidité d'un bloc dans le chat ; `/ocwo moisture set <x y z> <unités>` la règle pour un essai.

## Documents de conception

| Fichier | Contenu |
|---|---|
| [01-vision-et-decisions.md](01-vision-et-decisions.md) | Objectif, cycle de l'eau, décisions prises, base technique |
| [02-ralentissement-eau.md](02-ralentissement-eau.md) | Ralentissement des entités proportionnel au niveau d'eau |
| [03-humidite-et-etats-des-blocs.md](03-humidite-et-etats-des-blocs.md) | Humidité, changements d'état (terre vers boue), eau qui sort des blocs pleins, classement des blocs |
| [04-vapeur-et-nuages.md](04-vapeur-et-nuages.md) | Forme de la vapeur et des nuages : options et recommandation |
| [05-problemes-connus.md](05-problemes-connus.md) | Problèmes relevés à corriger ou à surveiller |
| [06-pression.md](06-pression.md) | Pression de l'eau : charge hydraulique, vases communicants, tests et performance |
| [07-cycle-de-l-eau.md](07-cycle-de-l-eau.md) | Cycle de l'eau : niveau de la mer, grands réservoirs (mers), lacs colmatés, sources, géothermie |

## Conventions

- Principe clé : **rien ne se perd, rien ne se crée, tout se transforme**. Seule la génération des chunks crée de l'eau.
- Unité d'eau commune à tout le système : **1 niveau = 1/8 de bloc**. L'humidité, la vapeur et la neige utilisent la même unité, pour que la quantité totale d'eau soit conservée.
- Chaque document se termine par ses **questions ouvertes**. Une décision validée passe dans `01-vision-et-decisions.md`.
- Les noms de classes Minecraft cités sont ceux de la 26.3 (code non obscurci).
