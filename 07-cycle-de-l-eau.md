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

- **Résumé de chunk** : quand un chunk finit sa génération, il enregistre ses **colonnes de mer** : les colonnes où l'eau est à la hauteur de la mer (bloc juste sous le niveau de la mer) sans eau au-dessus. On en tire le nombre de blocs de surface de mer et les bords que la mer traverse. Pour un monde d'avant cette version, le résumé est calculé au premier chargement du chunk.
- **Réservoir** : un ensemble de morceaux de mer reliés, y compris dans des chunks générés mais non chargés. Deux chunks voisins sont reliés si une colonne de mer de l'un touche une colonne de mer de l'autre à travers leur bord. Dans un chunk, la mer peut faire plusieurs morceaux (une digue au milieu) : chacun est un nœud à part.
- **Fermé ou ouvert** : un réservoir est fermé quand tous ses bords sont connus. Il est ouvert s'il touche un chunk pas encore généré (ou pas encore vu par cette version).
- Le détail bloc par bloc (`WaterBodies`, pression) ne sert que là où quelque chose est modifié : l'eau de mer au repos reste inerte.
- **Taille minimale** : un grand réservoir a au moins `ocwo:sea_min_surface` blocs de surface. En dessous, c'est de l'eau ordinaire (réserve de zone et réservoirs abstraits de `06-pression.md`, comme avant). Seuil mesuré : voir « Mesures ».

### 3. Chaque réservoir a un seul stock

- L'eau qui entre dans la mer (l'écoulement ou la pression lui en versent) est **absorbée tout de suite** dans le stock : la mer garde son niveau. L'eau qu'on lui prend crée **une dette** : le stock passe sous zéro, la mer garde son niveau.
- Un réservoir **fermé** monte d'un niveau (1/8 de bloc) d'un coup quand son stock atteint son nombre de blocs de surface (en niveaux), et baisse d'un niveau quand il atteint moins ce nombre. C'est ce qui fait déborder une mer fermée ou baisser une mer percée.
- Un réservoir **ouvert** n'a pas de limite, mais on garde son compte, sans plafond. Quand il se ferme, son stock est réparti sur sa surface (en niveaux entiers), et le reste va aux nuages.

### 4. La mer au niveau d'origine

Deux règles en plus pour une mer à son niveau d'origine :
- **son surplus s'évapore** vers les nuages des zones qu'elle couvre, selon sa surface dans chaque zone et la météo de chacune : rien sous la pluie, plus vite s'il fait chaud ;
- **sa dette se rembourse** avec l'eau qui revient. La pluie n'existe pas encore : pour l'instant, seuls les rivières et l'écoulement la remboursent.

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

- Le résumé d'un chunk tient en peu de place : un masque de 256 colonnes (4 nombres de 64 bits), un facteur de chaleur et un indicateur de pluie du biome. Il est gardé pour tout le monde dans une seule sauvegarde de la dimension (`ocwo:sea_reservoirs`), pour connaître aussi les chunks non chargés. Un chunk connu sans mer ne coûte qu'un bit (carte par région de 32 × 32 chunks).
- Le calcul au moment où le chunk devient complet lit 2 blocs par colonne (512 lectures) : négligeable devant la génération.
- Les réservoirs sont réunis au fur et à mesure (le plus petit rejoint le plus grand). Chaque réservoir compte ses bords ouverts ; il se ferme quand ce compte tombe à 0.
- Une colonne entre dans la mer ou en sort quand l'eau apparaît ou disparaît dans sa case au niveau de la mer (digue, canal, eau pompée). Le chunk est alors redécoupé et ses réservoirs recalculés une fois par seconde au plus.
- Une colonne est de la mer pour l'eau de son bloc de surface et de toute l'eau d'origine en dessous, dans la même colonne. L'eau d'une grotte sous-marine hors de ces colonnes reste de l'eau ordinaire.

### Stock, montée et baisse (règle 3)

- Le stock est en unités d'humidité (16 par niveau), comme le registre des zones. La conservation reste exacte : eau visible + humidité + réserves + nuages + stocks des réservoirs.
- Monter ou baisser d'un niveau change d'un niveau le bloc du haut de chaque colonne de mer (en le posant sans bruit, l'eau reste au repos). Une colonne qu'on ne peut pas changer (un bloc posé dessus, eau en mouvement) rend son niveau au stock. Dans les chunks non chargés, le changement est fait à leur prochain chargement, colonne par colonne, avec la même règle.
- Après une montée, l'eau posée qui touche une case libre sur le côté est réveillée : elle peut déborder là où le terrain descend.
- Une mer ne baisse pas de plus de 7 niveaux sous son niveau d'origine (le bloc de surface garde au moins un niveau) : au-delà, la dette s'accumule. Limite de cette version.

### Évaporation (règle 4)

Une fois par seconde, pour une mer à son niveau d'origine avec un surplus : chaque zone qu'elle couvre en évapore `ocwo:sea_evaporation` unités pour 100 blocs de surface, multiplié par le facteur de chaleur de son biome (le même que l'évaporation de l'humidité : 0,5 au froid, 1 tempéré, 3,5 dans le désert), et rien s'il pleut sur ce biome. Jamais plus que le surplus. Les fractions s'accumulent par réservoir : rien n'est perdu.

### Séparations et fusions (règle 5)

À chaque recalcul, le stock de tous les réservoirs concernés est mis en commun, puis :
- les grandes parties se le partagent selon leur surface (le reste de la division va à la plus grande) ;
- les petites parties ne reçoivent rien ;
- si aucune partie n'est grande, le surplus va aux nuages de la zone de la plus grande partie, et une dette à sa réserve (qui peut alors passer sous zéro, et se rembourse avec l'eau qui s'infiltre).

Une fusion de deux mers à des niveaux différents prend le niveau de la plus grande ; l'autre partie y est mise colonne par colonne, par le stock.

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

À compléter : seuil des grands réservoirs, coût de la génération.

## Choix faits seul

À compléter au fil du chantier.

## Questions ouvertes

- Tunnel sous la mer : sec pour l'instant ; une vraie nappe suinterait (à reposer).
- Mer gelée : la glace remplace l'eau de surface, ces colonnes ne comptent pas comme de la mer.
- Pluie : quand elle existera, elle remboursera aussi la dette des mers.
- Geysers : plus tard.
