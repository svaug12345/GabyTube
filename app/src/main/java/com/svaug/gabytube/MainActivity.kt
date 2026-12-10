package com.svaug.gabytube

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.graphics.Color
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
 * L'écran principal : la grille des vidéos de Gaby, et en bas la zone
 * « J'ai envie de fabriquer… » pour demander de nouvelles idées.
 *
 * Rien n'est décidé ici : la liste, la limite de 50 vidéos et le nombre de
 * demandes par jour viennent du serveur. L'écran ne fait qu'afficher.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val reglages by lazy { getSharedPreferences("gabytube", Context.MODE_PRIVATE) }
    private val adaptateur = VideoAdapter(auClic = { ouvrir(it) }, auCoeur = { basculerCoeur(it) })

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

        // La grille : 2 colonnes sur un téléphone, davantage si l'écran est large
        val colonnes = (resources.configuration.screenWidthDp / 180).coerceIn(2, 5)
        b.liste.layoutManager = GridLayoutManager(this, colonnes)
        b.liste.adapter = adaptateur

        b.rafraichir.setOnRefreshListener { charger() }
        b.filtres.setOnCheckedStateChangeListener { _, _ -> afficher() }
        b.btnInfo.setOnClickListener { aPropos() }
        b.bandeauMaj.setOnClickListener { nouvelleVersion?.let { installerMaj(it) } }

        // Demander des idées : bouton, touche « Rechercher » du clavier, ou « Surprends-moi »
        b.btnIdees.setOnClickListener { demanderIdees() }
        b.champIdee.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) { demanderIdees(); true } else false
        }
        b.btnSurprise.setOnClickListener { demander("") }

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
        reste = liste.reste
        enPause = liste.pause
        dernierChargement = System.currentTimeMillis()
        // on oublie les « déjà ouvertes » qui ne sont plus dans la liste
        val presentes = toutes.map { it.id }.toSet()
        ouvertes = ouvertes.filter { it in presentes }.toSet()
        afficher(remonter)
        majZoneDemande()
    }

    /** Dessine la grille selon le filtre choisi (Tout / Vidéos / Shorts / J'aime). */
    private fun afficher(remonter: Boolean = false) {
        val visibles = when (b.filtres.checkedChipId) {
            R.id.chipVideos -> toutes.filter { !it.short }
            R.id.chipShorts -> toutes.filter { it.short }
            R.id.chipAimees -> toutes.filter { it.aime }
            else -> toutes
        }
        val dejaOuvertes = ouvertes
        adaptateur.submitList(visibles.map { Ligne(it, it.id !in dejaOuvertes) }) {
            if (remonter) b.liste.scrollToPosition(0)   // les nouvelles vidéos sont en haut
        }
        b.vide.isVisible = visibles.isEmpty() && dernierChargement > 0
        b.vide.setText(
            when {
                toutes.isEmpty() -> R.string.liste_vide
                b.filtres.checkedChipId == R.id.chipAimees -> R.string.aimees_vide
                else -> R.string.filtre_vide
            }
        )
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

    /** Change le cœur d'une vidéo dans la liste gardée en mémoire, puis redessine. */
    private fun marquerCoeur(id: String, aime: Boolean) {
        toutes = toutes.map { if (it.id == id) it.copy(aime = aime) else it }
        afficher()
    }

    // ------------------------------------------------------------------ les demandes d'idées

    private fun demanderIdees() {
        val texte = b.champIdee.text?.toString()?.trim().orEmpty()
        if (texte.isEmpty()) {
            b.champIdee.requestFocus()
            dire(getString(R.string.ecris_une_envie))
            return
        }
        demander(texte)
    }

    /** Envoie la demande au serveur (texte vide = surprise) et affiche les nouvelles vidéos. */
    private fun demander(texte: String) {
        if (occupe) return
        occupe = true
        majZoneDemande()
        cacherClavier()
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.demander(code, texte) } }
            occupe = false
            resultat.onSuccess { liste ->
                b.champIdee.setText("")
                if (liste.ajoutees.isNotEmpty()) b.chipTout.isChecked = true
                recevoir(liste, remonter = liste.ajoutees.isNotEmpty())
                liste.message?.let { dire(it) }
            }.onFailure {
                majZoneDemande()
                expliquer(it)
            }
        }
    }

    /** Active ou grise la zone de demande, et écrit ce qu'il reste pour aujourd'hui. */
    private fun majZoneDemande() {
        val possible = !occupe && !enPause && reste > 0
        b.btnIdees.isEnabled = possible
        b.btnSurprise.isEnabled = possible
        b.champIdee.isEnabled = possible
        b.progression.isVisible = occupe
        b.reste.text = when {
            occupe -> getString(R.string.recherche_en_cours)
            dernierChargement == 0L -> ""
            enPause -> getString(R.string.demandes_en_pause)
            reste == 0 -> getString(R.string.plus_de_demandes)
            else -> resources.getQuantityString(R.plurals.demandes_restantes, reste, reste)
        }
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
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_name)
            .setMessage(getString(R.string.a_propos, BuildConfig.VERSION_NAME))
            .setPositiveButton(R.string.fermer, null)
            .setNeutralButton(R.string.verifier_maj) { _, _ -> verifierMaj(silencieux = false) }
            .setNegativeButton(R.string.changer_code) { _, _ ->
                code = ""
                demanderCode()
            }
            .show()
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

    /** Petit message qui s'efface tout seul, juste au-dessus de la zone de demande. */
    private fun dire(texte: String) {
        Snackbar.make(b.root, texte, Snackbar.LENGTH_LONG).setAnchorView(b.panneauDemande).show()
    }

    private fun cacherClavier() {
        val clavier = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        clavier.hideSoftInputFromWindow(b.champIdee.windowToken, 0)
        b.champIdee.clearFocus()
    }
}
