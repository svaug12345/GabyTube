#!/usr/bin/env python3
"""Petit outil pour piloter l'appli dans l'émulateur depuis la ligne de commande (via adb).

    ui.py wait-text "Bienvenue" 30   attend qu'un texte soit à l'écran (code retour 0 = vu)
    ui.py no-text "Erreur"           réussit si le texte n'est PAS à l'écran
    ui.py tap-text "Valider"         touche l'élément qui porte ce texte
    ui.py tap-id btnSurprise         touche l'élément qui porte cet identifiant
    ui.py has-id curseur             réussit si l'identifiant est à l'écran
    ui.py tap-centre                 touche le milieu de l'écran
    ui.py tap-fin curseur            touche le bout droit de l'élément (saute à la fin de la vidéo)
    ui.py type "essai-1234"          tape du texte dans le champ actif
    ui.py shot nom                   enregistre une capture d'écran dans essai/resultat/nom.png
    ui.py dump nom                   enregistre la description de l'écran (pour comprendre un échec)
"""
import re, subprocess, sys, time, os

SORTIE = os.path.join(os.path.dirname(__file__), "resultat")
os.makedirs(SORTIE, exist_ok=True)

def adb(*args, binaire=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=60)
    return r.stdout if binaire else r.stdout.decode("utf-8", "replace")

def ecran(essais_anr=3):
    """Liste des éléments à l'écran : texte, identifiant, rectangle. (uiautomator = l'outil d'Android pour ça)"""
    for _ in range(4):
        xml = adb("exec-out", "uiautomator", "dump", "/dev/tty")
        if "<hierarchy" in xml:
            break
        time.sleep(1)
    noeuds = []
    for n in re.findall(r"<node [^>]*>", xml):
        attr = dict(re.findall(r'([\w-]+)="([^"]*)"', n))
        b = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", attr.get("bounds", ""))
        if not b:
            continue
        x1, y1, x2, y2 = map(int, b.groups())
        texte = attr.get("text", "").replace("&apos;", "'").replace("&quot;", '"').replace("&amp;", "&").replace("&#10;", "\n")
        noeuds.append({"texte": texte, "id": attr.get("resource-id", "").split("/")[-1], "x": (x1 + x2) // 2, "y": (y1 + y2) // 2, "droite": x2})
    # L'émulateur de GitHub est lent : Android affiche parfois « … isn't responding » par-dessus l'appli.
    # On touche « Wait » et on relit l'écran, sinon tout le scénario échouerait pour rien.
    attendre_btn = next((n for n in noeuds if n["id"] == "aerr_wait"), None)
    if attendre_btn and essais_anr > 0:
        adb("shell", "input", "tap", str(attendre_btn["x"]), str(attendre_btn["y"]))
        time.sleep(2)
        return ecran(essais_anr - 1)
    return noeuds

def chercher(texte=None, ident=None):
    for n in ecran():
        if texte is not None and texte in n["texte"]:
            return n
        if ident is not None and n["id"] == ident:
            return n
    return None

def attendre(texte=None, ident=None, delai=20):
    fin = time.time() + delai
    while time.time() < fin:
        n = chercher(texte, ident)
        if n:
            return n
        time.sleep(1)
    return None

def toucher(n):
    adb("shell", "input", "tap", str(n["x"]), str(n["y"]))

def main():
    cmd, args = sys.argv[1], sys.argv[2:]
    if cmd == "wait-text":
        sys.exit(0 if attendre(texte=args[0], delai=int(args[1]) if len(args) > 1 else 20) else 1)
    if cmd == "no-text":
        sys.exit(1 if chercher(texte=args[0]) else 0)
    if cmd == "has-id":
        sys.exit(0 if attendre(ident=args[0], delai=int(args[1]) if len(args) > 1 else 5) else 1)
    if cmd in ("tap-text", "tap-id"):
        n = attendre(texte=args[0], delai=15) if cmd == "tap-text" else attendre(ident=args[0], delai=15)
        if not n:
            print(f"introuvable : {args[0]}")
            sys.exit(1)
        toucher(n)
        sys.exit(0)
    if cmd == "count-id":   # affiche combien d'éléments portent cet identifiant
        print(sum(1 for n in ecran() if n["id"] == args[0]))
        sys.exit(0)
    if cmd == "tap-fin":   # touche l'extrémité droite d'un élément (le bout d'un curseur)
        n = attendre(ident=args[0], delai=10)
        if not n:
            print(f"introuvable : {args[0]}")
            sys.exit(1)
        adb("shell", "input", "tap", str(n["droite"] - 45), str(n["y"]))
        sys.exit(0)
    if cmd == "swipe-gauche":   # glisse le doigt de droite à gauche, sur la première vidéo
        l, h = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())
        adb("shell", "input", "swipe", str(int(l * 0.9)), str(int(h * 0.30)), str(int(l * 0.05)), str(int(h * 0.30)), "250")
        sys.exit(0)
    if cmd == "tap-centre":
        l, h = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())
        adb("shell", "input", "tap", str(l // 2), str(h // 2))
        sys.exit(0)
    if cmd == "type":
        adb("shell", "input", "text", args[0])
        sys.exit(0)
    if cmd == "shot":
        open(os.path.join(SORTIE, args[0] + ".png"), "wb").write(adb("exec-out", "screencap", "-p", binaire=True))
        sys.exit(0)
    if cmd == "dump":
        with open(os.path.join(SORTIE, args[0] + ".txt"), "w", encoding="utf-8") as f:
            for n in ecran():
                if n["texte"] or n["id"]:
                    f.write(f'{n["id"]:<16} {n["x"]:>5},{n["y"]:<5} {n["texte"]!r}\n')
        sys.exit(0)
    print(__doc__)
    sys.exit(2)

main()
