package com.svaug.gabytube

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.content.res.ColorStateList
import android.graphics.Color
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.svaug.gabytube.databinding.PanneauIdeesBinding
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import android.view.Gravity
import android.view.View
import android.widget.Toast
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.svaug.gabytube.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * L'écran principal : les vidéos de Gaby, une par ligne, et en haut le bouton « Idées »
 * qui déplie la recherche (« J'ai envie de fabriquer… », surprise, thèmes).
 *
 * Rien n'est décidé ici : la liste, la limite de 50 vidéos et le nombre de
 * demandes par jour viennent du serveur. L'écran ne fait qu'afficher.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        // Nom interne de la « boîte » des J'aime parents (un nom que Gaby ne peut pas taper : il commence par un caractère invisible)
        private const val BOITE_PARENTS = "\u0000parents"
    }

    private lateinit var b: ActivityMainBinding
    private val reglages by lazy { getSharedPreferences("gabytube", Context.MODE_PRIVATE) }
    private val adaptateur = VideoAdapter(
        auClic = { ouvrir(it) },
        auCoeur = { basculerCoeur(it) },
        auPouce = { ecarter(it) },
        auRangement = { choisirBoite(it) },
        auDemasquage = { masquer(it, false) },
    )

    /** Ce que montre l'écran : toute la liste, seulement les « J'aime », ou les vidéos masquées. */
    private enum class Vue { TOUT, AIMEES, MASQUEES }
    private var vue = Vue.TOUT
    private var boiteChoisie: String? = null        // la boîte affichée dans la rubrique J'aime (null = toutes)
    private var sousThemesAjoutes: List<Pair<String, String>> = emptyList()   // (thème, sous-thème) inventés par l'IA

    private var toutes: List<Video> = emptyList()   // la liste complète reçue du serveur
    private var reste = 0                           // demandes encore possibles aujourd'hui
    private var enPause = false                     // demandes mises en pause par un parent
    private var occupe = false                      // une demande d'idées est en cours
    private var dernierChargement = 0L
    private var retourDuLecteur = false             // true quand on revient du lecteur (un cœur a pu y changer)
    private var nouvelleVersion: MisesAJour.Publication? = null
    private var dialogueCode: AlertDialog? = null

    /** Le code d'accès, gardé dans le téléphone une fois tapé. */
    private var code: String
        get() = reglages.getString("code", "") ?: ""
        set(valeur) = reglages.edit().putString("code", valeur).apply()

    /** Les vidéos que Gaby a déjà ouvertes (les autres portent l'étiquette « Nouveau »). */
    private var ouvertes: Set<String>
        get() = reglages.getStringSet("ouvertes", emptySet()) ?: emptySet()
        set(valeur) = reglages.edit().putStringSet("ouvertes", valeur).apply()

    /**
     * Les vidéos que Gaby a masquées d'un glissement de doigt. Ce n'est qu'un rangement sur CE téléphone :
     * la vidéo reste dans sa liste côté serveur, elle est juste sortie de l'écran tant qu'elle ne la remet pas.
     */
    private var masquees: Set<String>
        get() = reglages.getStringSet("masquees", emptySet()) ?: emptySet()
        set(valeur) = reglages.edit().putStringSet("masquees", valeur).apply()

    /** Les boîtes que Gaby a créées elle-même (en plus de « À faire » et « Déjà fait »). */
    private var boitesPerso: Set<String>
        get() = reglages.getStringSet("boites", emptySet()) ?: emptySet()
        set(valeur) = reglages.edit().putStringSet("boites", valeur).apply()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // L'appli dessine jusqu'aux bords de l'écran (obligatoire sur Android 15+).
        // « dark » : notre fond est sombre, donc les icônes de la barre d'état doivent être claires.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        // …donc on laisse nous-mêmes la place de la barre d'état, de l'encoche,
        // de la barre de navigation et du clavier quand il est ouvert.
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { vue, marges ->
            val m = marges.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            vue.setPadding(m.left, m.top, m.right, m.bottom)
            WindowInsetsCompat.CONSUMED
        }

        // Une vidéo par ligne, en grand (GridLayoutManager : il suffirait de changer le 1 pour en mettre plusieurs)
        b.liste.layoutManager = GridLayoutManager(this, 1)
        b.liste.adapter = adaptateur
        adaptateur.colonnes = 1

        // Les étincelles ouvrent l'écran Idées (surprise, thèmes, recherche)
        b.btnOuvrirIdees.setOnClickListener { montrerIdees() }
        // « Tirer pour rafraîchir » seulement quand le haut de l'écran est entièrement revenu :
        // sinon le geste se mélangerait avec celui qui fait redescendre le titre et les filtres.
        b.haut.addOnOffsetChangedListener(AppBarLayout.OnOffsetChangedListener { _, decalage ->
            b.rafraichir.isEnabled = decalage == 0
        })

        b.rafraichir.setOnRefreshListener { charger() }
        // J'aime et Masquées : un appui montre la vue, un second appui revient à toute la liste
        b.btnAimees.setOnClickListener { changerVue(if (vue == Vue.AIMEES) Vue.TOUT else Vue.AIMEES) }
        b.btnMasquees.setOnClickListener { changerVue(if (vue == Vue.MASQUEES) Vue.TOUT else Vue.MASQUEES) }

        // Glisser une vidéo vers la gauche ou la droite la masque (ou la remet, dans la vue Masquées).
        // ItemTouchHelper : l'outil d'Android qui suit le doigt sur les cases d'une liste.
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            // on ne gère pas le déplacement vers le haut ou le bas (réordonner), seulement le glissement de côté
            override fun onMove(liste: RecyclerView, a: RecyclerView.ViewHolder, c: RecyclerView.ViewHolder) = false

            override fun onSwiped(case: RecyclerView.ViewHolder, direction: Int) {
                val video = adaptateur.currentList.getOrNull(case.bindingAdapterPosition)?.video
                if (video == null) afficher() else masquer(video, vue != Vue.MASQUEES)
            }
        }).attachToRecyclerView(b.liste)
        b.btnInfo.setOnClickListener { aPropos() }
        b.bandeauMaj.setOnClickListener { nouvelleVersion?.let { installerMaj(it) } }

        majZoneDemande()
        if (code.isEmpty()) demanderCode() else charger()
        verifierMaj(silencieux = true)
    }

    override fun onResume() {
        super.onResume()
        // Au retour dans l'appli : on redessine (étiquettes « Nouveau ») et, si la liste
        // date de plus d'une minute ou si on revient du lecteur, on la relit
        // (un parent a pu retirer une vidéo, Gaby a pu mettre un cœur dans le lecteur).
        afficher()
        val ancienne = System.currentTimeMillis() - dernierChargement > 60_000
        if (code.isNotEmpty() && dernierChargement > 0 && (ancienne || retourDuLecteur)) charger()
        retourDuLecteur = false
    }

    // ------------------------------------------------------------------ la liste

    /** Relit la liste sur le serveur. */
    private fun charger() {
        if (code.isEmpty()) { demanderCode(); return }
        b.rafraichir.isRefreshing = true
        lifecycleScope.launch {
            // Dispatchers.IO = « fais ça sur un fil d'arrière-plan » : le réseau ne doit pas figer l'écran
            val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.liste(code) } }
            b.rafraichir.isRefreshing = false
            resultat.onSuccess { recevoir(it) }.onFailure { expliquer(it) }
        }
    }

    /** Range ce que le serveur a renvoyé, puis redessine. */
    private fun recevoir(liste: Liste, remonter: Boolean = false) {
        toutes = liste.videos
        liste.sousThemes?.let { sousThemesAjoutes = it }
        reste = liste.reste
        enPause = liste.pause
        dernierChargement = System.currentTimeMillis()
        // on oublie les « déjà ouvertes » qui ne sont plus dans la liste
        val presentes = toutes.map { it.id }.toSet()
        ouvertes = ouvertes.filter { it in presentes }.toSet()
        masquees = masquees.filter { it in presentes }.toSet()
        afficher(remonter)
        majZoneDemande()
    }

    /** Dessine la liste selon la vue choisie (tout, J'aime ou masquées). */
    private fun afficher(remonter: Boolean = false) {
        val cachees = masquees
        if (vue == Vue.MASQUEES && toutes.none { it.id in cachees }) vue = Vue.TOUT   // plus rien de masqué : retour à la liste
        val visibles = when (vue) {
            Vue.MASQUEES -> toutes.filter { it.id in cachees }
            // La rubrique J'aime réunit les cœurs de Gaby et les « J'aime parents » (sauf ceux qu'elle a masqués)
            Vue.AIMEES -> toutes.filter {
                it.id !in cachees && when (boiteChoisie) {
                    null -> it.aime || it.parent
                    BOITE_PARENTS -> it.parent
                    else -> it.aime && it.boite == boiteChoisie
                }
            }
            Vue.TOUT -> toutes.filter { it.id !in cachees }
        }
        dessinerBoutonsDuHaut(toutes.count { it.id in cachees })
        adaptateur.vueMasquees = vue == Vue.MASQUEES
        // Les boîtes n'apparaissent que dans la rubrique J'aime
        val dansAimees = vue == Vue.AIMEES
        b.zoneBoites.isVisible = dansAimees
        if (dansAimees) dessinerBoites()
        val dejaOuvertes = ouvertes
        adaptateur.submitList(visibles.map { Ligne(it, it.id !in dejaOuvertes) }) {
            if (remonter) b.liste.scrollToPosition(0)   // les nouvelles vidéos sont en haut
        }
        b.vide.isVisible = visibles.isEmpty() && dernierChargement > 0
        b.vide.setText(
            when {
                toutes.isEmpty() -> R.string.liste_vide
                dansAimees && boiteChoisie != null -> R.string.boite_vide
                dansAimees -> R.string.aimees_vide
                else -> R.string.tout_masque
            }
        )
    }

    /** Passe d'une vue à l'autre et remonte en haut de la liste. */
    private fun changerVue(nouvelle: Vue) {
        vue = nouvelle
        afficher(remonter = true)
    }

    /** Colore le bouton de la vue active, et montre « Masquées » (avec leur nombre) seulement s'il y en a. */
    private fun dessinerBoutonsDuHaut(nombreMasquees: Int) {
        fun colorer(bouton: MaterialButton, actif: Boolean) {
            val fond = ContextCompat.getColor(this, if (actif) R.color.teal else R.color.teal_doux)
            val texte = ContextCompat.getColor(this, if (actif) R.color.sur_teal else R.color.encre)
            bouton.backgroundTintList = ColorStateList.valueOf(fond)
            bouton.setTextColor(texte)
            bouton.iconTint = ColorStateList.valueOf(texte)
        }
        colorer(b.btnAimees, vue == Vue.AIMEES)
        colorer(b.btnMasquees, vue == Vue.MASQUEES)
        b.btnMasquees.isVisible = nombreMasquees > 0
        b.btnMasquees.text = nombreMasquees.toString()
    }

    /**
     * Masque une vidéo (ou la remet). Rien n'est supprimé : « Annuler » dans le petit message du bas
     * défait le geste tout de suite, et le bouton à l'œil barré, en haut, permet de revoir les vidéos masquées.
     */
    private fun masquer(video: Video, cacher: Boolean) {
        masquees = if (cacher) masquees + video.id else masquees - video.id
        afficher()
        Snackbar.make(b.root, if (cacher) R.string.video_masquee else R.string.video_demasquee, Snackbar.LENGTH_LONG)
            .setAction(R.string.annuler) { masquer(video, !cacher) }
            .show()
    }

    /** Gaby touche une vidéo : on la note comme ouverte et on lance le lecteur. */
    private fun ouvrir(video: Video) {
        ouvertes = ouvertes + video.id
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_ID, video.id)
                .putExtra(PlayerActivity.EXTRA_TITRE, video.titre)
                .putExtra(PlayerActivity.EXTRA_SHORT, video.short)
                .putExtra(PlayerActivity.EXTRA_AIME, video.aime)
        )
        retourDuLecteur = true
    }

    /**
     * Gaby touche un cœur. On change l'affichage tout de suite (c'est plus agréable),
     * puis on prévient le serveur ; s'il refuse (trop de « J'aime », pas de réseau…), on revient en arrière.
     */
    private fun basculerCoeur(video: Video) {
        val voulu = !video.aime
        marquerCoeur(video.id, voulu)
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.aimer(code, video.id, voulu) } }
            resultat.onFailure {
                marquerCoeur(video.id, !voulu)
                expliquer(it)
            }
        }
    }

    // ------------------------------------------------------------------ je n'aime pas

    /** Gaby touche le pouce vers le bas : on demande confirmation, puis la vidéo disparaît pour de bon. */
    private fun ecarter(video: Video) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ecarter_titre)
            .setMessage(R.string.ecarter_message)
            .setNegativeButton(R.string.ecarter_non, null)
            .setPositiveButton(R.string.ecarter_oui) { _, _ ->
                toutes = toutes.filter { it.id != video.id }   // elle part tout de suite de l'écran
                afficher()
                lifecycleScope.launch {
                    val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.ecarter(code, video.id) } }
                    resultat.onFailure {
                        expliquer(it)
                        charger()   // le serveur n'a pas suivi : on réaffiche la vraie liste
                    }
                }
            }
            .show()
    }

    // ------------------------------------------------------------------ les boîtes de la rubrique J'aime

    /** Tous les noms de boîtes : les deux de départ, celles créées par Gaby, celles déjà utilisées. */
    private fun nomsBoites(): List<String> =
        (listOf(getString(R.string.boite_a_faire), getString(R.string.boite_deja_fait)) +
            boitesPerso.sorted() + toutes.mapNotNull { it.boite }).distinct()

    /** Dessine la rangée de puces « Toutes · À faire · Déjà fait · … » avec le nombre de vidéos de chacune. */
    private fun dessinerBoites() {
        val aimees = toutes.filter { it.aime }
        val parents = toutes.count { it.parent }
        if (boiteChoisie != null && boiteChoisie != BOITE_PARENTS && boiteChoisie !in nomsBoites()) boiteChoisie = null
        if (boiteChoisie == BOITE_PARENTS && parents == 0) boiteChoisie = null
        b.boites.removeAllViews()
        // « Toutes », puis « ♥ Parents » s'il y en a, puis les boîtes de Gaby
        val choix: List<String?> = listOf<String?>(null) + (if (parents > 0) listOf(BOITE_PARENTS) else emptyList()) + nomsBoites()
        for (nom in choix) {
            val nombre = when (nom) {
                null -> toutes.count { it.aime || it.parent }
                BOITE_PARENTS -> parents
                else -> aimees.count { it.boite == nom }
            }
            val titre = when (nom) {
                null -> getString(R.string.boite_toutes)
                BOITE_PARENTS -> getString(R.string.boite_parents)
                else -> nom
            }
            val puce = Chip(this)
            puce.setEnsureMinTouchTargetSize(false)   // puce basse : on gagne de la hauteur
            puce.text = "$titre ($nombre)"
            puce.isCheckable = true
            puce.isChecked = nom == boiteChoisie
            puce.setOnClickListener {
                boiteChoisie = nom
                afficher()
            }
            b.boites.addView(puce)
        }
    }

    /** Gaby touche le petit dossier d'une vidéo aimée : elle choisit la boîte. */
    private fun choisirBoite(video: Video) {
        val noms = nomsBoites()
        val choix = noms + getString(R.string.nouvelle_boite) + getString(R.string.sans_boite)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ranger_titre)
            .setItems(choix.toTypedArray()) { _, i ->
                when {
                    i < noms.size -> ranger(video, noms[i])
                    i == noms.size -> nouvelleBoite(video)
                    else -> ranger(video, "")
                }
            }
            .show()
    }

    /** Petite fenêtre pour donner un nom à une nouvelle boîte, puis y ranger la vidéo. */
    private fun nouvelleBoite(video: Video) {
        val champ = EditText(this).apply {
            hint = getString(R.string.nom_boite)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }
        val marge = (24 * resources.displayMetrics.density).toInt()
        val boite = FrameLayout(this).apply {
            setPadding(marge, marge / 3, marge, 0)
            addView(champ)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.nouvelle_boite)
            .setView(boite)
            .setNegativeButton(R.string.fermer, null)
            .setPositiveButton(R.string.valider) { _, _ ->
                val nom = champ.text.toString().trim().take(30)
                if (nom.isNotEmpty()) {
                    boitesPerso = boitesPerso + nom
                    ranger(video, nom)
                }
            }
            .show()
    }

    /** Range la vidéo (texte vide = la sortir de sa boîte) : à l'écran tout de suite, puis sur le serveur. */
    private fun ranger(video: Video, nom: String) {
        val avant = video.boite
        marquerBoite(video.id, nom.ifEmpty { null })
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.ranger(code, video.id, nom) } }
            resultat.onFailure {
                marquerBoite(video.id, avant)
                expliquer(it)
            }
        }
    }

    private fun marquerBoite(id: String, nom: String?) {
        toutes = toutes.map { if (it.id == id) it.copy(boite = nom) else it }
        afficher()
    }

    // ------------------------------------------------------------------ les thèmes

    /**
     * L'écran « Idées » : un grand panneau qui monte du bas. Il s'ouvre sur l'accueil (la carte Surprise,
     * les tuiles colorées des thèmes, le champ pour écrire une envie). Toucher une tuile montre les idées
     * du thème ; en toucher une lance la demande et referme le panneau.
     */
    private fun montrerIdees() {
        val panneau = BottomSheetDialog(this)
        val p = PanneauIdeesBinding.inflate(layoutInflater)
        val dp = resources.displayMetrics.density

        p.resteIdees.text = texteReste()

        // Lance une demande et referme le panneau (texte vide = surprise)
        fun lancer(texte: String) {
            panneau.dismiss()
            demander(texte)
        }

        p.carteSurprise.setOnClickListener { lancer("") }

        // --- Le champ « écris ton envie » ---
        fun chercher() {
            val texte = p.champIdee.text?.toString()?.trim().orEmpty()
            if (texte.isEmpty()) p.champIdee.error = getString(R.string.ecris_une_envie) else lancer(texte)
        }
        p.btnIdees.setOnClickListener { chercher() }
        p.champIdee.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_NULL) { chercher(); true } else false
        }

        // --- Le détail d'un thème ---
        fun ouvrirTheme(theme: String, deBase: List<String>) {
            val (emoji, couleur) = Themes.DECOR[theme] ?: ("✨" to ContextCompat.getColor(this, R.color.teal))
            p.emojiTheme.text = emoji
            p.nomTheme.text = theme
            p.nomTheme.setTextColor(couleur)

            // (Re)dessine les idées : celles de l'appli, puis celles ajoutées par l'IA
            fun remplir() {
                p.sousThemes.removeAllViews()
                val toutes = (deBase + sousThemesAjoutes.filter { it.first == theme }.map { it.second }).distinct()
                for (idee in toutes) {
                    val puce = Chip(this)
                    puce.text = idee
                    puce.textSize = 15f
                    puce.chipBackgroundColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(couleur, 50))
                    puce.chipStrokeColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(couleur, 130))
                    puce.setOnClickListener { lancer(idee) }
                    p.sousThemes.addView(puce)
                }
            }
            remplir()

            // « Trouver d'autres idées » : l'IA invente de nouvelles idées pour ce thème
            p.btnPlusIdees.isEnabled = true
            p.btnPlusIdees.text = getString(R.string.plus_idees)
            p.btnPlusIdees.setOnClickListener {
                p.btnPlusIdees.isEnabled = false   // un seul appel à la fois
                p.btnPlusIdees.text = getString(R.string.ia_cherche)
                val existants = deBase + sousThemesAjoutes.filter { it.first == theme }.map { it.second }
                lifecycleScope.launch {
                    val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.plusDeSousThemes(code, theme, existants) } }
                    p.btnPlusIdees.isEnabled = true
                    p.btnPlusIdees.text = getString(R.string.plus_idees)
                    resultat.onSuccess {
                        sousThemesAjoutes = it
                        if (p.nomTheme.text == theme) remplir()   // (si Gaby n'a pas changé de thème entre-temps)
                        Toast.makeText(this@MainActivity, R.string.ia_trouve, Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        val message = (it as? ErreurServeur)?.message ?: getString(R.string.pas_de_connexion)
                        Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
            }

            // Le détail garde la hauteur de l'accueil : sinon le panneau rétrécirait d'un coup
            p.detail.minimumHeight = p.accueil.height
            p.accueil.visibility = View.GONE
            p.detail.visibility = View.VISIBLE
            p.root.scrollTo(0, 0)
        }
        p.retourThemes.setOnClickListener {
            p.detail.visibility = View.GONE
            p.accueil.visibility = View.VISIBLE
        }

        // --- Les tuiles des thèmes, deux par ligne ---
        for (paire in Themes.LISTE.chunked(2)) {
            val ligne = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((theme, deBase) in paire) {
                val (emoji, couleur) = Themes.DECOR[theme] ?: ("✨" to ContextCompat.getColor(this, R.color.teal))
                val tuile = MaterialCardView(this).apply {
                    radius = 18 * dp
                    cardElevation = 0f
                    // la couleur du thème, très transparente, par-dessus le fond sombre : une tuile teintée
                    setCardBackgroundColor(ColorUtils.compositeColors(ColorUtils.setAlphaComponent(couleur, 46), ContextCompat.getColor(this@MainActivity, R.color.carte)))
                    strokeColor = ColorUtils.setAlphaComponent(couleur, 120)
                    strokeWidth = (1 * dp).toInt()
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(0, (78 * dp).toInt(), 1f).apply { setMargins((5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt()) }
                    setOnClickListener { ouvrirTheme(theme, deBase) }
                }
                tuile.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((12 * dp).toInt(), 0, (10 * dp).toInt(), 0)
                    addView(TextView(this@MainActivity).apply {
                        text = emoji
                        textSize = 28f
                        setTextColor(Color.BLACK)   // un émoji garde ses couleurs seulement si le texte est opaque
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = theme
                        textSize = 15f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(couleur)
                        maxLines = 2
                        setPadding((10 * dp).toInt(), 0, 0, 0)
                    })
                })
                ligne.addView(tuile)
            }
            p.grilleThemes.addView(ligne)
        }

        panneau.setContentView(p.root)
        // Ouvert en grand tout de suite (par défaut, ce genre de panneau ne monte qu'à mi-écran)
        panneau.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        panneau.behavior.skipCollapsed = true
        panneau.show()
    }

    /** Change le cœur d'une vidéo dans la liste gardée en mémoire, puis redessine. */
    private fun marquerCoeur(id: String, aime: Boolean) {
        toutes = toutes.map { if (it.id == id) it.copy(aime = aime) else it }
        afficher()
    }

    // ------------------------------------------------------------------ les demandes d'idées

    /** Envoie la demande au serveur (texte vide = surprise) et affiche les nouvelles vidéos. */
    private fun demander(texte: String) {
        if (occupe) return
        occupe = true
        b.haut.setExpanded(true)   // pour voir la barre de progression, en haut
        majZoneDemande()
        dire(getString(R.string.recherche_en_cours))
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.demander(code, texte) } }
            occupe = false
            resultat.onSuccess { liste ->
                majZoneDemande()
                if (liste.ajoutees.isNotEmpty()) vue = Vue.TOUT   // les nouvelles idées arrivent dans la liste complète
                recevoir(liste, remonter = liste.ajoutees.isNotEmpty())
                liste.message?.let { dire(it) }
            }.onFailure {
                majZoneDemande()
                expliquer(it)
            }
        }
    }

    /** Montre la barre de progression, en haut, pendant qu'une demande est en cours. */
    private fun majZoneDemande() {
        b.progression.isVisible = occupe
    }

    /** La petite phrase « Encore 3 demandes aujourd'hui », affichée dans l'écran Idées. */
    private fun texteReste(): String = when {
        occupe -> getString(R.string.recherche_en_cours)
        dernierChargement == 0L -> ""
        enPause -> getString(R.string.demandes_en_pause)
        reste == 0 -> getString(R.string.plus_de_demandes)
        else -> resources.getQuantityString(R.plurals.demandes_restantes, reste, reste)
    }

    // ------------------------------------------------------------------ le code d'accès

    /** Fenêtre affichée au premier lancement (ou si le code est refusé). */
    private fun demanderCode(refuse: Boolean = false) {
        if (dialogueCode?.isShowing == true) return
        val champ = EditText(this).apply {
            hint = getString(R.string.code_acces)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
        }
        val marge = (24 * resources.displayMetrics.density).toInt()
        val boite = FrameLayout(this).apply {
            setPadding(marge, marge / 3, marge, 0)
            addView(champ)
        }
        val dialogue = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.bienvenue)
            .setMessage(if (refuse) R.string.code_refuse else R.string.code_demande)
            .setView(boite)
            .setCancelable(false)
            .setPositiveButton(R.string.valider, null)   // le clic est géré plus bas pour ne pas fermer si le code est mal tapé
            .create()
        dialogue.setOnShowListener {
            dialogue.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                // On accepte seulement lettres, chiffres et tirets (et on met tout en minuscules)
                val saisi = champ.text.toString().trim().lowercase()
                if (!Regex("[a-z0-9-]{4,40}").matches(saisi)) {
                    champ.error = getString(R.string.code_mal_forme)
                } else {
                    code = saisi
                    dialogue.dismiss()
                    charger()
                }
            }
        }
        dialogueCode = dialogue
        dialogue.show()
    }

    // ------------------------------------------------------------------ à propos et mises à jour

    private fun aPropos() {
        // Le texte de la fenêtre : la version, puis un lien vers la page parents.
        // SpannableStringBuilder = un texte dont on peut « décorer » un morceau (ici le rendre cliquable).
        val texte = SpannableStringBuilder(getString(R.string.a_propos, BuildConfig.VERSION_NAME))
        texte.append("\n\n")
        val debutLien = texte.length
        texte.append(getString(R.string.lien_page_parents))
        // ClickableSpan : ce morceau de texte réagit au toucher, souligné comme un lien.
        texte.setSpan(object : ClickableSpan() {
            override fun onClick(vue: View) = ouvrirPageParents()
        }, debutLien, texte.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val dialogue = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_name)
            .setMessage(texte)
            .setPositiveButton(R.string.fermer, null)
            .setNeutralButton(R.string.verifier_maj) { _, _ -> verifierMaj(silencieux = false) }
            .setNegativeButton(R.string.changer_code) { _, _ ->
                code = ""
                demanderCode()
            }
            .show()
        // Sans cette ligne, Android affiche le lien mais ne réagit pas au toucher :
        // LinkMovementMethod transmet les touchers du texte au ClickableSpan.
        dialogue.findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance()
    }

    /**
     * Ouvre la page parents (BuildConfig.SERVEUR + "/admin") dans le navigateur du téléphone.
     * Elle reste protégée par le code parents : le lien seul ne donne accès à rien.
     */
    private fun ouvrirPageParents() {
        val adresse = Uri.parse(BuildConfig.SERVEUR + "/admin")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, adresse))
        } catch (e: ActivityNotFoundException) {
            // Aucun navigateur sur le téléphone : on le dit au lieu de planter.
            dire(getString(R.string.pas_de_navigateur))
        }
    }

    /**
     * Regarde sur GitHub s'il existe une version plus récente.
     * `silencieux` = au démarrage : on n'affiche rien si tout est à jour ou si GitHub ne répond pas.
     */
    private fun verifierMaj(silencieux: Boolean) {
        if (!silencieux) dire(getString(R.string.maj_verification))
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { MisesAJour.derniere() } }
            resultat.onSuccess { publication ->
                val plusRecente = MisesAJour.comparer(publication.version, BuildConfig.VERSION_NAME) > 0
                if (plusRecente && publication.urlApk != null) {
                    nouvelleVersion = publication
                    b.bandeauMaj.text = getString(R.string.maj_disponible, publication.version)
                    b.bandeauMaj.isVisible = true
                    if (!silencieux) proposerMaj(publication)
                } else {
                    b.bandeauMaj.isVisible = false
                    if (!silencieux) dire(getString(R.string.maj_a_jour, BuildConfig.VERSION_NAME))
                }
            }.onFailure {
                if (!silencieux) dire(getString(R.string.maj_impossible))
            }
        }
    }

    private fun proposerMaj(publication: MisesAJour.Publication) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.maj_titre, publication.version))
            .setMessage(getString(R.string.maj_message, BuildConfig.VERSION_NAME))
            .setPositiveButton(R.string.installer) { _, _ -> installerMaj(publication) }
            .setNegativeButton(R.string.plus_tard, null)
            .show()
    }

    /** Télécharge la nouvelle version puis ouvre l'installateur d'Android. */
    private fun installerMaj(publication: MisesAJour.Publication) {
        val url = publication.urlApk ?: return
        b.bandeauMaj.isEnabled = false
        b.bandeauMaj.text = getString(R.string.maj_telechargement, publication.version)
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { MisesAJour.telecharger(this@MainActivity, url) } }
            b.bandeauMaj.isEnabled = true
            b.bandeauMaj.text = getString(R.string.maj_disponible, publication.version)
            resultat.onSuccess { apk ->
                runCatching { MisesAJour.installer(this@MainActivity, apk) }
                    .onFailure { dire(getString(R.string.maj_echec)) }
            }.onFailure {
                dire(getString(R.string.maj_echec))
            }
        }
    }

    // ------------------------------------------------------------------ petits outils

    /** Explique une erreur avec des mots simples. */
    private fun expliquer(erreur: Throwable) {
        when {
            // 401 = le serveur ne reconnaît pas le code : on le redemande
            erreur is ErreurServeur && erreur.statut == 401 -> {
                code = ""
                demanderCode(refuse = true)
            }
            erreur is ErreurServeur -> dire(erreur.message ?: getString(R.string.erreur_inconnue))
            erreur is IOException -> dire(getString(R.string.pas_de_connexion))
            else -> dire(getString(R.string.erreur_inconnue))
        }
    }

    /** Petit message qui s'efface tout seul, en bas de l'écran. */
    private fun dire(texte: String) {
        Snackbar.make(b.root, texte, Snackbar.LENGTH_LONG).show()
    }

}
