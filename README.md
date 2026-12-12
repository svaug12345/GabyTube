# GabyTube

Un petit « YouTube » rien que pour Gaby : des vidéos et des Shorts de bricolage (DIY), et **seulement ceux de sa liste**.
Elle peut demander de nouvelles idées, la liste reste petite (50 vidéos par défaut), et un espace parents permet de voir tout ce qu'elle a eu sous les yeux et de retirer une vidéo.

## Comment ça marche

```
Appli Android (Gaby)  ──►  Serveur GabyTube (Cloudflare)  ──►  YouTube (recherche)
Page parents (papa)   ──►          │
                                   └─ base de données : la liste, l'historique, les réglages
```

- **L'appli** (dossier `app/`) affiche la liste et lit les vidéos. Elle ne cherche jamais elle-même sur YouTube.
- **Le serveur** (dossier `serveur/`) garde la liste et applique les règles. La clé YouTube n'existe que chez lui.
- **La page parents** est servie par le serveur : `https://gabytube.sebastien-vaug.workers.dev/admin`

## Les règles (toutes côté serveur, donc impossibles à contourner depuis le téléphone)

| Règle | Valeur par défaut | Où la changer |
|---|---|---|
| Vidéos visibles au maximum | 50 (les plus anciennes sortent) | Page parents → Réglages |
| Vidéos ajoutées par demande | 4 | idem |
| Demandes par jour | 5 | idem |
| Durée maximale d'une vidéo | 20 minutes | idem |
| « J'aime » au maximum | 20 | idem |
| Pause des demandes | non | idem |

Quand Gaby demande une idée, le serveur cherche sur YouTube avec le filtre le plus strict (`safeSearch=strict`),
en ajoutant « DIY tuto » à ce qu'elle a tapé et en commençant par la catégorie « Howto & Style ».
Il écarte les directs, les vidéos réservées aux adultes, celles qu'on ne peut pas lire hors de YouTube,
les vidéos trop longues, les chaînes bloquées, et tout ce qui est déjà passé dans la liste
(une vidéo retirée par un parent ne revient jamais).

## Les « J'aime »

Gaby peut mettre un cœur sur une vidéo (dans la grille ou dans le lecteur) et la retrouver avec le filtre « J'aime ».
Une vidéo aimée ne sort plus de la liste (elle compte quand même dans les 50), et ses goûts orientent les idées suivantes :
une place par demande est réservée à une chaîne qu'elle aime (la moitié des places pour « Surprends-moi »),
et « Surprends-moi » repart une fois sur deux d'une envie qui lui a déjà plu. Les parents voient les cœurs dans la page parents.

Dans la rubrique « J'aime », le petit dossier d'une vidéo permet de la ranger dans une boîte (« À faire », « Déjà fait »,
ou une boîte qu'elle crée) ; les boîtes apparaissent en haut de la rubrique.

## « Je n'aime pas », thèmes et taille des miniatures

- Le pouce vers le bas (grille et lecteur) fait disparaître une vidéo après confirmation. Elle n'est plus jamais proposée,
  mais reste dans la page parents (onglet Anciennes, « Écartée par Gaby »), d'où on peut la remettre.
- L'écran « Idées » (les étincelles, en haut) prend tout l'écran : la carte « Surprends-moi ! », une tuile colorée
  par thème (`app/.../Themes.kt` : nom, émoji, couleur, idées) et le champ « écris ton envie ». Toucher une tuile montre
  les idées du thème, en toucher une lance une demande. « Trouver d'autres idées » demande à une IA (Workers AI de
  Cloudflare, incluse dans le compte) d'en inventer ; elles sont listées dans la page parents → Réglages (supprimables).
- Glisser une vidéo sur le côté la masque (sur ce téléphone seulement, rien n'est supprimé) ; le bouton à l'œil barré,
  en haut, montre les vidéos masquées, où l'œil les remet dans la liste.
- Les vidéos s'affichent en grand, une par ligne.
- « J'aime parents » : une vidéo ajoutée par son lien dans la page parents, ou marquée « ♥ Recommander », apparaît
  dans la rubrique J'aime de Gaby (boîte « ♥ Parents ») et ne sort pas de la liste.

## Le lecteur verrouillé

La vidéo est jouée par le lecteur officiel de YouTube, mais une vue transparente posée par-dessus attrape tous les doigts :
le logo YouTube, le titre cliquable et les vidéos suggérées sont inatteignables. Les boutons (lecture, pause, ±10 s, curseur)
sont ceux de l'appli. À la fin, l'affiche de la vidéo recouvre les suggestions.

## Technologies

| Partie | Techno |
|---|---|
| Appli Android (`app/`) | Kotlin, vues Android classiques (RecyclerView, ConstraintLayout), lecteur YouTube officiel intégré ; Android 8 minimum |
| Serveur (`serveur/`) | JavaScript sur Cloudflare Workers, base de données D1, Workers AI pour inventer des idées, API YouTube Data v3 |
| Automatisation | GitHub Actions : compilation et publication de l'APK (`build.yml`), mise en ligne du serveur (`serveur.yml`), essai sur émulateur (`essai.yml`) |

## Installer l'appli

1. Sur le téléphone, ouvrir la [dernière release](https://github.com/svaug12345/GabyTube/releases/latest) et télécharger `GabyTube-vX.Y.Z.apk`.
2. L'installer (Android demande d'autoriser l'installation depuis le navigateur).
3. Au premier lancement, taper le **code d'accès** (il est affiché dans la page parents → Réglages).

## Mettre à jour

- **L'appli** vérifie toute seule au démarrage s'il existe une version plus récente sur GitHub, et affiche un bandeau.
  On peut aussi vérifier à la main : bouton ⓘ en haut à droite → « Mises à jour ».
- **Sortir une nouvelle version** : augmenter `versionCode` et `versionName` dans `app/build.gradle.kts`, pousser sur `main`.
  GitHub compile l'APK et publie la release (workflow « Appli Android »).

## Brancher la recherche YouTube (une seule fois)

Il faut une clé « YouTube Data API v3 » :

1. [Google Cloud Console](https://console.cloud.google.com/apis/credentials) → un projet où l'API « YouTube Data API v3 » est activée.
2. *Créer des identifiants* → *Clé API*. Restriction d'API : « YouTube Data API v3 ».
   Pas de restriction « sites web » : c'est le serveur qui appelle YouTube, pas une page de baiji.fr.
3. Coller la clé dans la page parents → Réglages → « Recherche YouTube ». Elle est essayée avant d'être enregistrée.

Le quota gratuit (10 000 unités par jour) permet une cinquantaine de demandes par jour.

## Le serveur

```
cd serveur
npm install
npm test        # lance le vrai serveur en local, branché sur un faux YouTube, et vérifie toutes les règles
```

Les secrets (`CODE_APP`, `CODE_ADMIN`) sont réglés dans Cloudflare (Workers → gabytube → Settings), jamais dans ce dépôt.
Pour que GitHub mette le serveur en ligne tout seul à chaque modification, ajouter au dépôt les secrets
`CLOUDFLARE_API_TOKEN` et `CLOUDFLARE_ACCOUNT_ID` (voir `.github/workflows/serveur.yml`).

## Limites connues

- YouTube peut afficher une publicité avant une vidéo ; elle n'est pas cliquable, mais on ne peut pas la passer.
- En pause, YouTube peut montrer des miniatures d'autres vidéos de la même chaîne ; elles ne sont pas cliquables.
- Le filtre de YouTube n'est pas parfait : l'historique et le bouton « Retirer » de la page parents sont là pour ça.
