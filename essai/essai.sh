#!/usr/bin/env bash
# Essai de bout en bout dans un émulateur Android (lancé par .github/workflows/essai.yml).
#
# L'appli (compilée pour parler à un serveur LOCAL) est installée dans l'émulateur, puis ce script
# joue le rôle de Gaby : il tape le code, demande des idées, ouvre une vidéo… et prend des captures.
# Le serveur local est le vrai code du dossier serveur/, branché sur le faux YouTube des tests ;
# seule la lecture de la vidéo utilise le vrai YouTube.
set -u
cd "$(dirname "$0")/.."
PKG=com.svaug.gabytube
UI="python3 essai/ui.py"
SORTIE=essai/resultat
RAPPORT=$SORTIE/rapport.txt
mkdir -p $SORTIE
: > $RAPPORT
ECHECS=0

ok()    { echo "OK     $1" | tee -a $RAPPORT; }
echec() {
  echo "ECHEC  $1" | tee -a $RAPPORT; ECHECS=$((ECHECS + 1)); $UI dump "echec-$ECHECS"; $UI shot "echec-$ECHECS"
  # Si l'appli n'est plus à l'écran, on note pourquoi (plantage ?) et on la relance pour ne pas fausser toute la suite
  if ! adb shell dumpsys activity activities | grep "ResumedActivity" | grep -q "$PKG"; then
    echo "       (l'appli n'était plus à l'écran : relancée)" | tee -a $RAPPORT
    adb logcat -d | grep -B 2 -A 30 "FATAL EXCEPTION" | tail -60 > "$SORTIE/echec-$ECHECS-plantage.txt"
    adb shell dumpsys activity activities | grep "ResumedActivity" >> "$SORTIE/echec-$ECHECS-plantage.txt"
    adb shell am start -n $PKG/.MainActivity; sleep 4
  fi
}
# voir "texte" délai "ce qu'on vérifie"
voir()  { if $UI wait-text "$1" "$2"; then ok "$3"; else echec "$3 (attendu : « $1 »)"; fi; }
# Ouvre l'écran Idées s'il n'est pas déjà ouvert ; fermer() le referme (touche Retour)
idees() { if $UI no-text "Surprends-moi"; then $UI tap-id btnOuvrirIdees; sleep 2; fi; }
fermer() { adb shell input keyevent 4; sleep 1; }
admin() { curl -s -X POST "http://127.0.0.1:8787/api/admin/$1" -H 'x-admin: admin-essai' -H 'content-type: application/json' -d "$2" > /dev/null; }

# --- Données de départ : une vraie vidéo YouTube ajoutée « par un parent », puis la (fausse) clé de recherche
admin ajouter '{"url":"https://youtu.be/aqz-KE-bpKQ"}'
admin cle '{"cle":"cle-de-test-0123456789"}'

# L'émulateur neuf affiche une bulle « Viewing full screen » au premier plein écran : on la désactive
adb shell settings put secure immersive_mode_confirmations confirmed
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -n $PKG/.MainActivity

echo "=== 1. Code d'accès"
voir "Bienvenue sur GabyTube" 60 "premier lancement : la fenêtre du code s'affiche"
$UI shot 01-code
$UI type "mauvais-code"; $UI tap-text "Valider"
voir "n'est pas le bon" 20 "un mauvais code est refusé par le serveur"
$UI shot 02-code-refuse
$UI type "essai-1234"; $UI tap-text "Valider"
voir "Titre oEmbed" 20 "avec le bon code, la liste s'affiche"
idees; $UI shot 03a-idees-depliees
voir "Encore 5 demandes" 10 "le nombre de demandes restantes est affiché"
voir "Nouveau" 5 "une vidéo jamais ouverte porte l'étiquette Nouveau"
$UI shot 03-liste

voir "Fils et tissu" 5 "l'écran Idées montre les tuiles des thèmes"
fermer
if $UI no-text "Surprends-moi"; then ok "la touche Retour referme l'écran Idées"; else echec "la touche Retour referme l'écran Idées"; fi

echo "=== 2. Lecteur"
$UI tap-text "Titre oEmbed"
sleep 10
if adb shell dumpsys activity activities | grep -q "ResumedActivity.*PlayerActivity"; then ok "toucher une vidéo ouvre le lecteur"; else echec "toucher une vidéo ouvre le lecteur"; fi
$UI shot 10-lecteur-10s
# Depuis les serveurs de GitHub, YouTube refuse souvent de jouer la vidéo (« confirm you're not a bot »).
# Ce n'est pas un défaut de l'appli : on le note, et on vérifie alors l'écran d'erreur à la place.
if $UI wait-text "ne peut pas être lue" 5; then
  echo "NON VERIFIE  lecture, pause et fin de vidéo : YouTube bloque les serveurs de GitHub (à essayer sur un vrai téléphone)" | tee -a $RAPPORT
  voir "ne peut pas être lue" 5 "si YouTube refuse la vidéo, l'appli l'explique"
  $UI shot 11-refus-youtube
  $UI tap-text "Retour à mes vidéos"
else
$UI tap-centre; sleep 1
$UI shot 11-commandes
if $UI has-id curseur 5; then ok "un toucher sur la vidéo affiche nos commandes"; else echec "un toucher sur la vidéo affiche nos commandes"; fi
$UI tap-id btnCentre; sleep 2
$UI shot 12-pause
$UI tap-id btnCentre; sleep 3
$UI tap-centre; sleep 1
$UI tap-fin curseur   # saute tout près de la fin en touchant le bout du curseur
sleep 25
$UI shot 13-fin
voir "Retour à mes vidéos" 20 "à la fin, le bouton Retour à mes vidéos apparaît"
$UI tap-text "Retour à mes vidéos"
fi
if $UI has-id btnAimees 15; then ok "retour à la liste"; else echec "retour à la liste"; fi
if $UI no-text "Nouveau"; then ok "l'étiquette Nouveau disparaît une fois la vidéo ouverte"; else echec "l'étiquette Nouveau disparaît une fois la vidéo ouverte"; fi
$UI shot 14-retour-liste

# si le lecteur est resté ouvert (échec plus haut), on revient à la liste pour ne pas fausser la suite
sleep 2
if adb shell dumpsys activity activities | grep -q "ResumedActivity.*PlayerActivity"; then adb shell input keyevent 4; sleep 2; fi

echo "=== 3. Demandes d'idées"
idees; $UI tap-text "Surprends-moi"
voir "Tuto carton" 40 "Surprends-moi ajoute des vidéos"
if $UI no-text "Surprends-moi"; then ok "après une demande, l'écran Idées se referme"; else echec "après une demande, l'écran Idées se referme"; fi
$UI shot 20-surprise
idees; voir "Encore 4 demandes" 10 "le compteur de demandes descend"
$UI tap-id champIdee; sleep 1; $UI type "origami"
$UI shot 21-saisie
$UI tap-text "Chercher"
voir "Tuto carton n°9" 40 "une demande écrite ajoute des vidéos"
idees; voir "Encore 3 demandes" 10 "le compteur descend encore"; fermer
$UI shot 22-demande

echo "=== 3 a. Masquer d'un glissement"
$UI swipe-gauche
voir "Vidéo masquée" 5 "glisser une vidéo la masque"
if $UI no-text "Tuto carton n°9"; then ok "la vidéo masquée quitte la liste"; else echec "la vidéo masquée quitte la liste"; fi
$UI shot 23-masquee
$UI tap-id btnMasquees; sleep 1
voir "Tuto carton n°9" 5 "le bouton Masquées permet de la revoir"
$UI shot 24-vue-masquees
$UI tap-id demasquer; sleep 2
voir "Tuto carton n°9" 5 "l'œil la remet dans la liste"
if $UI has-id btnMasquees 2; then echec "le bouton Masquées disparaît quand il n'y a plus rien de masqué"; else ok "le bouton Masquées disparaît quand il n'y a plus rien de masqué"; fi

echo "=== 3 bis. J'aime"
$UI tap-id coeur; sleep 2          # le cœur de la première vidéo de la grille
$UI tap-id btnAimees               # la rubrique J'aime
sleep 1
voir "Toutes (2)" 5 "la rubrique J'aime réunit la vidéo aimée et celle poussée par un parent"
voir "♥ Parents (1)" 5 "la boîte des J'aime parents apparaît"
$UI shot 25-jaime
$UI tap-id btnAimees   # second appui : retour à toute la liste

echo "=== 4. Retrait par un parent"
admin retirer '{"id":"HOW00000009"}'
$UI tap-text "Tuto carton n°9"
if $UI has-id btnAimees 30; then ok "une vidéo retirée entre-temps par un parent ne se lit pas (retour à la liste)"; else echec "une vidéo retirée entre-temps par un parent ne se lit pas (retour à la liste)"; fi
$UI shot 30-retiree

echo "=== 4 bis. Thèmes, boîtes, je n'aime pas"
idees
$UI shot 31-themes
$UI tap-text "Carton"
voir "maison de poupée en carton" 10 "toucher une tuile montre les idées du thème"
$UI tap-id btnPlusIdees
voir "papier mâché" 20 "« Trouver d'autres idées » ajoute des idées proposées par l'IA"
$UI shot 31b-ia
$UI tap-id retourThemes; sleep 1
$UI tap-text "Papier"
$UI tap-text "kirigami"
voir "Tuto carton n°14" 40 "toucher un sous-thème lance une demande"
$UI tap-id coeur; sleep 2
$UI tap-id rangement
voir "Nouvelle boîte" 10 "le petit dossier d'une vidéo aimée propose les boîtes"
$UI tap-text "À faire"; sleep 2
$UI tap-id btnAimees
voir "À faire (1)" 10 "la rubrique J'aime montre les boîtes et leur contenu"
$UI shot 32-boites
$UI tap-id btnAimees
$UI tap-id pouce
voir "disparaître" 10 "le pouce vers le bas demande confirmation"
$UI shot 33-je-n-aime-pas
$UI tap-text "Oui, l'enlever"; sleep 3
$UI shot 34-apres

echo "=== 5. Mises à jour"
$UI tap-id btnInfo
voir "Version 0." 10 "la fenêtre À propos affiche la version"
$UI shot 40-a-propos
$UI tap-text "Mises à jour"
voir "la dernière version" 30 "la vérification des mises à jour répond"
$UI shot 41-maj

echo "=== 6. Plantages"
adb logcat -d > $SORTIE/logcat.txt
# Un plantage de NOTRE appli s'écrit « Process: com.svaug.gabytube » juste sous « FATAL EXCEPTION »
# (l'outil d'essai uiautomator plante parfois de son côté : ça ne compte pas)
if grep -q "Process: $PKG" $SORTIE/logcat.txt; then
  echec "aucun plantage de l'appli"
  grep -B 2 -A 25 "Process: $PKG" $SORTIE/logcat.txt | head -80 | tee -a $RAPPORT
else
  ok "aucun plantage de l'appli"
fi
# on ne garde du journal que ce qui concerne l'appli et le lecteur (le reste est énorme)
grep -E " [VDIWEF] (GabyTube|chromium) *:|FATAL" $SORTIE/logcat.txt | tail -300 > $SORTIE/journal.txt; rm -f $SORTIE/logcat.txt

echo; echo "===== $ECHECS échec(s) ====="; cat $RAPPORT
exit $ECHECS
