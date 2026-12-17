# 07. Cycle de l'eau : niveau de la mer, grands réservoirs, lacs colmatés

**Statut : règles validées par Valentin le 17/12/2026 (fil du projet, messages du 16/12 de 22:44 à 23:45). Branche `cycle-eau`, partie de `stabilisation-b`. À tester en jeu.**

Ces règles remplacent la question « boucle lac → humidité → source » (point B5 de `docs/stabilisation-reprise.md`).

## Le problème

- Un lac perd de l'eau par ses berges, la terre se sature, l'eau ressort en source… et retombe dans le lac : une boucle sans fin, qui coûte du calcul.
- Sous le niveau de la mer, tout le sol est saturé dès la génération. Simuler l'humidité bloc par bloc dans toute la profondeur ne sert à rien et coûte cher.
- Une mer ou un océan ne peut pas être simulé bloc par bloc : il dépasse toujours les chunks chargés.

## Les règles

### 1. Le niveau de la mer d'origine sert de frontière

Le niveau de la mer de la dimension, tel que la génération l'a fixé (`getSeaLevel()`, 63 dans l'Overworld), sépare deux mondes. **En dessous** (y < niveau de la mer) :
- le sol est **la nappe de la zone** : pas de transfert d'humidité d'un bloc à l'autre, et aucune source ne naît de cette saturation ;
- l'eau qui s'y infiltre (un bloc sous la mer qui boit de l'eau qui bouge, ou qui reçoit l'humidité d'un bloc au-dessus) va dans **la réserve de la zone** ;
- un tunnel creusé sous ce niveau **reste sec**. C'est provisoire : Valentin reposera la question (une vraie nappe suinterait).

### 2. Les grands réservoirs sont gérés en entier

Mers et lacs : **une seule règle** (correction du 18/12, 00:04). Les seules différences d'un lac sont dites à la règle 4.

- **Résumé de chunk** : quand un chunk finit sa génération, il enregistre ses **colonnes de surface** : les colonnes dont le bloc du haut est de l'eau d'origine (pleine, qui ne tombe pas, sans eau au-dessus), à la hauteur de la mer ou plus haut. Une colonne retient aussi le fond de son eau. Pour un monde d'avant cette version, le résumé est calculé au premier chargement du chunk.
- **Réservoir** : des colonnes de surface **de même hauteur**, reliées de proche en proche, y compris dans des chunks générés mais non chargés. Dans un chunk, l'eau d'une hauteur peut faire plusieurs morceaux (une digue au milieu) : chacun est un nœud à part.
- **Fermé ou ouvert** : un réservoir est fermé quand tous les bords qu'il traverse mènent à des chunks connus. Il est ouvert s'il touche un chunk pas encore généré (ou pas encore vu par cette version).
- Le détail bloc par bloc (pression, écoulement) ne sert que là où quelque chose bouge : l'eau au repos reste inerte.
- **Taille minimale** : un grand réservoir a au moins `ocwo:reservoir_min_surface` blocs de surface (1 024 par défaut, soit 4 chunks pleins). En dessous, c'est de l'eau ordinaire (réserve de zone et réservoirs abstraits de `06-pression.md`, comme avant). Voir « Mesures ».

### 3. Chaque réservoir a un seul stock

- L'eau qui entre dans le réservoir (l'écoulement ou la pression lui en versent) est **absorbée tout de suite** dans le stock : il garde son niveau. L'eau qu'on lui prend crée **une dette** : le stock passe sous zéro, il garde son niveau.
- Un réservoir **fermé** monte d'un niveau (1/8 de bloc) d'un coup quand son stock atteint son nombre de blocs de surface (en niveaux), et baisse d'un niveau quand il atteint moins ce nombre. Sa dette ne dépasse donc jamais un niveau : **un réservoir fermé n'est jamais une source sans fin** (correction du 18/12). Après 8 niveaux, c'est un bloc entier : la surface devient la couche du dessous. Une colonne qui descend jusqu'à son fond est à sec : elle sort du réservoir, qui est recompté.
- Un réservoir **ouvert** n'a pas de limite, mais on garde son compte, sans plafond. Quand il se ferme, son stock est réparti sur sa surface (en niveaux entiers), et le reste d'un surplus va aux nuages.

### 4. La mer au niveau d'origine

Deux règles en plus pour une mer à son niveau d'origine (surface juste sous le niveau de la mer, pas bougée) :
- **son surplus s'évapore** vers les nuages des zones qu'elle couvre, selon sa surface dans chaque zone et la météo de chacune : rien sous la pluie, plus vite s'il fait chaud ;
- **sa dette se rembourse** avec l'eau qui revient. La pluie n'existe pas encore : pour l'instant, seuls les rivières et l'écoulement la remboursent.

Un lac (au-dessus de la mer) ne s'évapore pas ainsi et ne tend pas vers un niveau d'origine : il monte ou baisse selon son stock, c'est tout.

### 5. Digues, séparations et fusions

- Une partie séparée trop petite redevient de l'eau ordinaire, avec seulement son eau réelle. La dette ou le surplus reste au grand réservoir.
- Deux grandes parties se partagent le stock selon leur surface.
- Deux réservoirs qui se rejoignent additionnent leurs stocks.

### 6. Lacs au-dessus de la mer : le drapeau « colmaté »

- Un drapeau **« colmaté »** dans la donnée d'humidité du bloc. L'aspect du bloc ne change pas, mais il laisse passer l'humidité **comme l'argile**.
- Il est posé à la génération sur le sol qui touche un lac au-dessus de la mer, puis, par ticks aléatoires, sur tout bloc resté saturé quelques jours de jeu contre de l'eau immobile.
- Il disparaît quand le bloc est miné ou déplacé ; l'objet ne le garde pas.
- Il arrête seulement le suintement, pas un trou ouvert : un joueur qui perce la berge ouvre un vrai passage.
- Affiché dans F3 (`ocwo_looking_at` et `ocwo_reservoirs`).

### 7. Sources au-dessus de la mer

L'eau sort toujours **au moins un bloc plus bas** que le bloc qui suinte, et **jamais dans une eau déjà présente**.

### 8. Géothermie

La réserve profonde de chaque zone remonte lentement aux nuages, avec un débit réglable (`ocwo:geothermal_rate`). Les geysers viendront plus tard.

## Comment c'est fait

### Niveau de la mer (règle 1)

- Une seule fonction donne le niveau de la mer d'origine d'une dimension. L'humidité de génération (saturé sous la mer) et toutes les règles ci-dessous l'utilisent.
- Un bloc sous la mer ne transmet rien à ses voisins et ne suinte jamais. S'il boit de l'eau qui bouge (même débit qu'avant), ou si un bloc au-dessus de la mer lui passe de l'humidité, cette eau va à la réserve de la zone ; le bloc garde son humidité. L'évaporation de chaque transfert s'applique comme ailleurs.
- La recherche du débouché d'une source ne traverse pas le sol sous la mer.
- Un bloc miné sous la mer rend toute son humidité de génération à la réserve (c'était déjà le cas) : le tunnel reste sec.

### Résumés et réservoirs (règle 2)

- Code : `cycle/SurfaceReservoirs.java`, une sauvegarde par dimension (`ocwo:surface_reservoirs`).
- Le résumé d'un chunk : une couche par hauteur de surface, avec un masque de 256 colonnes (4 nombres de 64 bits), le fond de chaque colonne, le décalage de niveau déjà appliqué à chaque colonne, un facteur de chaleur et un indicateur de pluie du biome. Gardé pour toute la dimension, pour connaître aussi les chunks non chargés. Un chunk connu sans eau de surface ne coûte qu'un bit (carte par région de 32 × 32 chunks).
- À la génération, le résumé lit les cartes de hauteur du chunk (`MOTION_BLOCKING` pour le haut, `OCEAN_FLOOR` pour le fond) et un bloc par colonne : 0,04 ms par chunk (voir « Mesures »).
- Les réservoirs sont réunis au fur et à mesure (le plus petit rejoint le plus grand). Chaque réservoir compte ses bords ouverts ; il se ferme quand ce compte tombe à 0.
- Une case d'eau appartient à une colonne de réservoir si elle est entre le fond de la colonne et son haut (un bloc au-dessus pour l'eau qui arrive), avec de l'eau jusqu'en haut. L'eau d'une grotte sous le fond reste de l'eau ordinaire.
- F3, groupe `ocwo_reservoirs` : une ligne « grand réservoir » pour l'eau regardée (surface, chunks, fermé ou ouvert, stock en niveaux, niveau, géré ou trop petit).

### Stock, montée et baisse (règle 3)

- Branché là où l'eau naturelle était déjà payée par la réserve de zone (`WaterRest.absorbByReserve`), avant elle : seulement pendant la simulation (écoulement, pression, humidité), jamais pour un joueur qui pose ou prend de l'eau.
- Le stock est en unités d'humidité (16 par niveau), comme le registre des zones. La conservation reste exacte : eau visible + humidité + réserves + nuages + stocks des réservoirs.
- Une case de colonne garde son niveau : ce qui dépasse va au stock, ce qu'on lui prend est une dette. Une case **sous** son niveau (un trou) se remplit pour de vrai. Quand une case garde son niveau en donnant de l'eau, ses voisines reçoivent un tick à la fin du tick, pour que l'eau donnée continue son chemin.
- Monter ou baisser d'un niveau change d'un niveau le bloc du haut de chaque colonne chargée (posé sans bruit). Une colonne qu'on ne peut pas monter (un bloc au-dessus) rend son niveau au stock ; une colonne vide là où il fallait prendre garde la dette au stock. Dans les chunks non chargés, le changement est fait à leur prochain chargement, avec la même règle. Au plus 8 niveaux par tick.
- Après une montée, l'eau posée qui touche une case libre sur le côté est réveillée : elle déborde pour de vrai, et ce qui part est une dette.
- Quand un réservoir disparaît (toutes ses colonnes à sec), son reste va aux nuages (surplus) ou à la réserve de la zone (dette de moins d'un niveau).

### Évaporation (règle 4)

Une fois par seconde, pour une mer à son niveau d'origine avec un surplus : chaque partie évapore `ocwo:sea_evaporation` unités (4 par défaut) pour 100 blocs de surface, multiplié par le facteur de chaleur de son biome (le même que l'évaporation de l'humidité : 0,5 au froid, 1 tempéré, 3,5 dans le désert), et rien s'il pleut et que son biome a de la pluie. Jamais plus que le surplus. Les fractions s'accumulent par réservoir : rien n'est perdu. L'eau va aux nuages de la zone du chunk.

### Séparations et fusions (règle 5)

- Un bloc qui arrête l'eau, posé sur le haut d'une colonne, la sort du réservoir (une digue). Retiré à côté de colonnes dont le haut est à cette hauteur, il fait entrer une nouvelle colonne : l'eau y coule pour de vrai, prise sur le stock.
- À chaque recalcul, le stock de tous les réservoirs concernés est mis en commun (avec les niveaux payés mais pas encore posés dans des chunks non chargés), puis :
  - les grandes parties se le partagent selon leur surface (le reste de la division va à la plus grande) ;
  - les petites parties ne reçoivent rien ;
  - si aucune partie n'est grande, le surplus va aux nuages, et une dette à la réserve de la zone (qui peut alors passer sous zéro).
- Une fusion de deux parties à des niveaux différents prend le niveau de la plus grande ; l'autre partie y est mise colonne par colonne, payée par le stock.

### Drapeau « colmaté » (règle 6)

- Gardé à côté de l'humidité, un bit par bloc, seulement dans les sections déjà simulées. Pour une section jamais dérangée, le drapeau de génération se déduit du terrain (comme l'humidité de génération) : un bloc de sol au-dessus de la mer qui touche de l'eau d'origine.
- La perméabilité d'un bloc colmaté est celle de l'argile (1 sur 10) sur toutes ses faces, s'il était plus perméable.
- Ticks aléatoires : un bloc saturé qui touche de l'eau au repos (immobile) se colmate avec une chance réglée pour prendre en moyenne `ocwo:sealing_days` jours de jeu (3 par défaut).
- Le drapeau tombe à tout changement de bloc (miné, posé, poussé par un piston).

### Sources (règle 7)

- Le débouché d'un amas saturé est cherché au moins un bloc sous le bloc qui suinte, dans une case sans eau.
- Une source déjà enregistrée continue de couler dans sa propre eau (sinon chaque niveau sorti demanderait une nouvelle recherche, et la source se déplacerait sans cesse), tant qu'elle reste plus bas que le bloc qui suinte.

### Géothermie (règle 8)

Une fois par seconde, chaque zone dont la réserve est positive en envoie `ocwo:geothermal_rate` unités aux nuages de la zone (16 = un niveau).

## Mesures

Le 18/12/2026, vol de 1 280 chunks sur du vrai terrain (graine 0, `runGameTestGeneration`, monde effacé avant chaque passage) :

| | Temps du fil principal pendant le vol | Moyenne par tick | p95 |
|---|---|---|---|
| Sans OCWO | 2 825 ms | 7,23 ms | 16,8 ms |
| Avec OCWO (1er passage) | 2 899 ms | 7,42 ms | 19,9 ms |
| Avec OCWO (2e passage) | 2 966 ms | 7,59 ms | 20,8 ms |

- Les résumés de chunk : 1 403 chunks en 52 à 56 ms en tout (0,04 ms par chunk), compris dans les chiffres ci-dessus.
- Tout notre code pendant le vol : environ 135 ms (0,35 ms par tick), plus les résumés.
- L'écart avec le jeu sans OCWO est de 3 à 5 %, du même ordre que l'écart entre deux passages.
- Réservoirs trouvés : 1 050 chunks avec de l'eau de surface, 733 réservoirs, dont 82 d'au moins 16 blocs de surface, 43 d'au moins 64, 23 d'au moins 256, **17 d'au moins 1 024**, 7 d'au moins 4 096, 3 d'au moins 16 384 ; les plus grands : 28 134, 25 464, 16 952, 12 811 blocs (la mer et de grands lacs). 22 restaient ouverts au bord de la zone générée.
- Seuil choisi : **1 024 blocs de surface**. Au-dessus, une quinzaine de grandes étendues par 1 280 chunks, qui dépassent souvent les chunks chargés. En dessous, des lacs et mares qui tiennent dans quelques chunks : la règle bloc par bloc d'avant (`06-pression.md`) les gère bien.

Tests (tous avec conservation exacte, tick par tick) : tunnel sous la mer sec ; berge percée qui se colmate ; lit de lac au repos sans boucle de source ; géothermie ; index qui suit l'eau (coupure, chunk inconnu, digue) ; mer fermée qui déborde d'un bloc entier ; lac fermé percé vers une grotte qui se vide vraiment ; lac percé qui baisse d'exactement un niveau ; mer ouverte qui se ferme ; surplus de la mer qui s'évapore ; digue qui coupe une petite partie, ensuite vidée sans que la grande paie ; lac coupé en deux grandes parties puis réuni.

## Choix faits seul

- **Une seule définition de colonne** pour mers et lacs : le haut d'une colonne est de l'eau d'origine pleine sans eau au-dessus, à la hauteur de la mer ou plus haut. Un réservoir = une hauteur.
- **Un niveau = 1/8 de bloc** pour la montée et la baisse.
- **Pas de limite à 7 niveaux** (prévue au départ) : remplacée par la descente d'un bloc entier, comme demandé le 18/12.
- **Le fond de chaque colonne** est retenu à la génération : sans lui, l'eau d'une grotte sous un lac percé passait pour le lac lui-même (et le lac devenait une source sans fin dans la grotte).
- **Une case qui garde son niveau en donnant de l'eau** donne un tick à ses voisines à la fin du tick : sans cela, l'eau donnée restait immobile.
- **Dette restante quand un réservoir disparaît** (moins d'un niveau) : prise sur la réserve de la zone, qui peut passer sous zéro.
- **Règles 3 et 4 dans le même commit** : l'évaporation de la mer utilise le stock de la règle 3, je les ai testées ensemble.
- Les chunks éloignés d'un test de jeu ne tickent pas : les tests de débordement placent le bassin près du test.

## Questions ouvertes

- Tunnel sous la mer : sec pour l'instant ; une vraie nappe suinterait (à reposer).
- Mer gelée : la glace remplace l'eau de surface, ces colonnes ne comptent pas comme de la mer.
- Une colonne sous un surplomb ne peut pas monter : son niveau reste au stock.
- Deux lacs qui se rejoignent à des hauteurs de génération différentes restent deux réservoirs : l'eau passe de l'un à l'autre pour de vrai (dette d'un côté, surplus de l'autre).
- Un monde d'avant cette version : les chunks se résument à leur chargement, ses réservoirs restent ouverts tant que leurs voisins n'ont pas été chargés.
- Pluie : quand elle existera, elle remboursera aussi la dette des mers.
- Geysers : plus tard.
