package com.svaug.gabytube

/**
 * Les thèmes et sous-thèmes proposés à Gaby quand elle ne sait pas quoi chercher.
 * Toucher un sous-thème lance une demande d'idées avec ce texte (elle compte comme une demande du jour).
 *
 * Pour en ajouter : une ligne `"Nom du thème" to listOf("sous-thème", …)`.
 * Le sous-thème est le texte envoyé à la recherche : autant l'écrire comme on le taperait.
 */
object Themes {
    /**
     * L'habillage de chaque thème dans l'écran « Idées » : un émoji et une couleur vive (pour sa tuile).
     * La couleur s'écrit 0xFFRRVVBB : FF = opaque, puis rouge, vert, bleu en hexadécimal.
     */
    val DECOR: Map<String, Pair<String, Int>> = mapOf(
        "Carton" to ("📦" to 0xFFE8A15A.toInt()),
        "Papier" to ("✂️" to 0xFF7FC8F8.toInt()),
        "Fils et tissu" to ("🧶" to 0xFFF58CB1.toInt()),
        "Déco de chambre" to ("🛏️" to 0xFFB79CF2.toInt()),
        "Dessin et peinture" to ("🎨" to 0xFFFFD166.toInt()),
        "Bijoux et accessoires" to ("📿" to 0xFF6EE7C8.toInt()),
        "Modelage" to ("🏺" to 0xFFF4978E.toInt()),
        "Récup et nature" to ("🌿" to 0xFF8FD694.toInt()),
        "Cadeaux et fêtes" to ("🎁" to 0xFFFF7A7A.toInt()),
        "Jeux et miniatures" to ("🎲" to 0xFF7AA8FF.toInt()),
    )

    val LISTE: List<Pair<String, List<String>>> = listOf(
        "Carton" to listOf(
            "maison de poupée en carton", "décor en carton", "meuble miniature en carton",
            "jeu en carton", "boîte de rangement en carton", "sapin en carton",
        ),
        "Papier" to listOf(
            "origami facile", "carte pop-up", "fleurs en papier", "guirlande en papier",
            "kirigami", "marque-page", "quilling débutant",
        ),
        "Fils et tissu" to listOf(
            "bracelet brésilien", "scoubidou", "pompons en laine", "tissage facile",
            "couture facile à la main", "tricotin", "macramé débutant",
        ),
        "Déco de chambre" to listOf(
            "déco de chambre", "attrape-rêves", "mobile à suspendre", "cadre photo décoré",
            "porte-crayons", "lettres décorées",
        ),
        "Dessin et peinture" to listOf(
            "dessin facile étape par étape", "dessin kawaii", "aquarelle débutant",
            "peinture sur galets", "lettering facile", "mandala facile",
        ),
        "Bijoux et accessoires" to listOf(
            "bracelet de perles", "perles à repasser", "chouchou fait main", "porte-clés", "barrettes décorées",
        ),
        "Modelage" to listOf(
            "pâte fimo débutant", "pâte à sel", "argile autodurcissante", "bougie maison",
        ),
        "Récup et nature" to listOf(
            "bricolage récup", "bricolage avec rouleaux de papier toilette", "bricolage bouteille plastique",
            "herbier", "cabane à oiseaux", "land art",
        ),
        "Cadeaux et fêtes" to listOf(
            "cadeau fait main", "carte d'anniversaire", "emballage cadeau original",
            "décoration de Noël", "calendrier de l'avent", "décoration d'anniversaire",
        ),
        "Jeux et miniatures" to listOf(
            "jeu de société fait maison", "labyrinthe à billes en carton", "flipper en carton",
            "miniatures pour maison de poupée", "théâtre de marionnettes",
        ),
    )
}
