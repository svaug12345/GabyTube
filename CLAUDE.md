# GabyTube — notes pour reprendre le projet

Appli Android (Kotlin, vues XML) pour Gaby, 11 ans : une liste fermée de vidéos/Shorts YouTube de bricolage.
Propriétaire : Sébastien (svaug12345). Tout est en français : code, commentaires, textes.

## Règles de travail
- Code **bien commenté en français**, avec des explications (Sébastien apprend en lisant).
- **Augmenter `versionCode` et `versionName`** dans `app/build.gradle.kts` à chaque modification de l'appli.
  Le workflow « Appli Android » publie alors la release `vX.Y.Z` avec l'APK ; l'appli compare `versionName`
  avec le tag de la dernière release pour proposer la mise à jour.
- Ne jamais écrire les codes d'accès ni la clé YouTube dans le dépôt (il est public).

- Habillage : charte SV (thème sombre, teal `#3CC2B8`, mêmes couleurs que Livres audio — `res/values/colors.xml`).
  Logo original (triangle « lecture » au pinceau + étincelle) : ne pas reproduire le logo de YouTube.

## Architecture
- `app/` : `MainActivity` (grille + écran « Idées » : panneau `panneau_idees.xml`), `PlayerActivity` (lecteur verrouillé : `YouTubePlayerView`
  de la bibliothèque android-youtube-player 13.1.0 sous un « voile » qui attrape tous les touchers, commandes maison),
  `Serveur.kt` (appels HTTP), `MisesAJour.kt` (release GitHub → téléchargement → installateur).
  `Themes.kt` (thèmes et sous-thèmes proposés). Statuts d'une vidéo côté serveur : visible, sortie (limite),
  retiree (parent), ecartee (« Je n'aime pas » de Gaby). Tables `coeurs` (J'aime et boîte), `coeurs_parents`
  (J'aime parents), `sous_themes` (ajoutés par l'IA : binding `AI`, modèle llama-3.3-70b ; en local, fausse IA `IA_TEST`
  et config `tests/config-locale.mjs` qui retire le bloc `[ai]`, sinon wrangler dev exige une connexion au compte).
- `serveur/` : Cloudflare Worker `gabytube` (`src/index.js` + page parents `src/admin.html`) et base D1 `gabytube`
  (id `01f81bd5-b938-424f-b59c-776f53c5168f`). En ligne sur https://gabytube.sebastien-vaug.workers.dev
  (`/api/sante` pour vérifier, `/admin` pour la page parents).
- Secrets du Worker : `CODE_APP`, `CODE_ADMIN` (bindings secret_text). La clé YouTube est posée depuis la page
  parents et rangée dans la table D1 `secrets` (ou secret `YOUTUBE_API_KEY` s'il existe).

## Tester
- Serveur : `cd serveur && npm install && npm test` (wrangler dev local + faux YouTube `tests/faux-youtube.mjs`).
  `GABYTUBE_SCRIPT=dist/worker.min.js npm test` teste un fichier déjà assemblé.
- Appli : pas de SDK Android en local dans les sessions cloud → la compilation se vérifie dans GitHub Actions.
- Essai de bout en bout : workflow « Essai sur émulateur » (à la main, ou push sur une branche `essai-*`).
  `essai/essai.sh` pilote l'appli dans un émulateur face à un serveur local ; rapport et captures d'écran
  arrivent dans la branche `captures-essai` (`rapport.txt`). La lecture vidéo n'y est PAS vérifiable :
  YouTube bloque les serveurs de GitHub (« confirm you're not a bot ») → à essayer sur un vrai téléphone.

## Mettre le serveur en ligne
- Voie normale : secrets `CLOUDFLARE_API_TOKEN` + `CLOUDFLARE_ACCOUNT_ID` dans le dépôt → le workflow « Serveur »
  fait `wrangler deploy` (les secrets du Worker sont conservés). Tant qu'ils n'existent pas, l'étape est sautée.
- Astuce utilisée pour la v0.2.0 : relire le code en ligne (`GET …/scripts/gabytube/content/v2`), lui appliquer
  la différence avec le nouveau fichier assemblé, vérifier le SHA-256, puis `PUT` (évite de renvoyer tout le fichier).
- Sans ces secrets (cas de la v0.1.0) : assembler avec esbuild (`--bundle --format=esm --minify --loader:.html=text`)
  et envoyer par l'API Cloudflare `PUT /accounts/{id}/workers/scripts/gabytube` (multipart : metadata + worker.js),
  en redéclarant les bindings (`DB` en d1, `AI` en ai, et `keep_bindings: ["secret_text"]` pour garder les codes).
- Penser à aligner `VERSION` dans `serveur/src/index.js` et `version` dans `serveur/package.json`.
