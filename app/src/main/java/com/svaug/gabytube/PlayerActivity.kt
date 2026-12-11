package com.svaug.gabytube

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants.PlayerError
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants.PlayerState
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import com.svaug.gabytube.databinding.ActivityPlayerBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Le lecteur, verrouillé.
 *
 * La vidéo est jouée par le lecteur officiel de YouTube, mais Gaby ne le touche
 * jamais directement : une vue transparente (le « voile ») est posée par-dessus
 * et attrape tous les doigts. Le logo YouTube, le titre cliquable et les vidéos
 * suggérées sont donc inatteignables. Les boutons (lecture, pause, avance…)
 * sont les nôtres et pilotent le lecteur par son API.
 */
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_TITRE = "titre"
        const val EXTRA_SHORT = "short"
        const val EXTRA_AIME = "aime"
        private const val DELAI_MASQUAGE = 3500L   // les commandes s'effacent après 3,5 s de lecture
    }

    private lateinit var b: ActivityPlayerBinding
    private lateinit var idVideo: String

    private var lecteur: YouTubePlayer? = null        // disponible quand YouTube a fini de charger
    private var etat = PlayerState.UNKNOWN
    private var duree = 0f                            // en secondes
    private var glisse = false                        // true pendant que le doigt déplace le curseur
    private var enErreur = false
    private var aime = false                          // Gaby a mis un cœur à cette vidéo
    private var patience = true                       // au tout début, on montre le rond de chargement plutôt que le bouton lecture

    private val minuteur = Handler(Looper.getMainLooper())
    private val masquer = Runnable { montrerCommandes(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID)
        if (id == null) { finish(); return }
        idVideo = id

        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)

        // Plein écran : pas de barre d'état ni de boutons de navigation pendant la vidéo
        // (un balayage depuis le bord les fait réapparaître un instant).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, b.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        // Nos deux barres de boutons évitent l'encoche et les bords arrondis de l'écran
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, marges ->
            val m = marges.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            b.barreHaut.updatePadding(left = m.left, top = m.top, right = m.right)
            b.barreBas.updatePadding(left = m.left, right = m.right, bottom = m.bottom)
            marges
        }

        b.titre.text = intent.getStringExtra(EXTRA_TITRE).orEmpty()
        b.affiche.load("https://i.ytimg.com/vi/$idVideo/hqdefault.jpg")
        // Un Short est vertical : inutile de proposer de tourner l'écran
        b.btnEcran.isVisible = !intent.getBooleanExtra(EXTRA_SHORT, false)

        aime = intent.getBooleanExtra(EXTRA_AIME, false)
        dessinerCoeur()
        brancherBoutons()
        demarrerLecteur()
        signalerVue()
        dessiner()
    }

    // ------------------------------------------------------------------ le lecteur YouTube

    private fun demarrerLecteur() {
        // La vue du lecteur suit la vie de l'écran : pause quand on quitte, nettoyage à la fermeture
        lifecycle.addObserver(b.lecteur)

        val options = IFramePlayerOptions.Builder(this)
            .controls(0)       // pas de boutons YouTube : on utilise les nôtres
            .fullscreen(0)     // pas de bouton plein écran YouTube
            .rel(0)            // suggestions limitées à la même chaîne (et de toute façon inatteignables)
            .ivLoadPolicy(3)   // pas d'annotations cliquables sur la vidéo
            .build()

        b.lecteur.initialize(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                lecteur = youTubePlayer
                youTubePlayer.loadVideo(idVideo, 0f)   // charge ET démarre la vidéo
                // Si au bout de 5 s la vidéo n'a pas démarré toute seule, on propose le bouton lecture
                minuteur.postDelayed({ patience = false; dessiner() }, 5000)
            }

            override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerState) {
                etat = state
                dessiner()
            }

            override fun onVideoDuration(youTubePlayer: YouTubePlayer, duration: Float) {
                duree = duration
                b.curseur.max = duration.toInt()
                b.tempsTotal.text = formatDuree(duration.toInt())
            }

            override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) {
                if (!glisse) {
                    b.curseur.progress = second.toInt()
                    b.tempsEcoule.text = formatDuree(second.toInt())
                }
            }

            override fun onVideoId(youTubePlayer: YouTubePlayer, videoId: String) {
                // Ceinture et bretelles : si le lecteur passait à une autre vidéo que celle demandée, on ferme
                if (videoId != idVideo) {
                    youTubePlayer.pause()
                    finish()
                }
            }

            override fun onError(youTubePlayer: YouTubePlayer, error: PlayerError) {
                enErreur = true
                Log.w("GabyTube", "Le lecteur YouTube signale une erreur : $error (vidéo $idVideo)")
                b.messageErreur.setText(
                    when (error) {
                        PlayerError.VIDEO_NOT_FOUND, PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER -> R.string.video_illisible
                        else -> R.string.video_erreur
                    }
                )
                dessiner()
            }
        }, true, options)
    }

    /** Prévient le serveur (historique des parents). S'il répond « retirée », on ferme le lecteur. */
    private fun signalerVue() {
        val code = getSharedPreferences("gabytube", Context.MODE_PRIVATE).getString("code", "") ?: ""
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.signalerVue(code, idVideo) } }
            val erreur = resultat.exceptionOrNull()
            if (erreur is ErreurServeur && erreur.statut == 404) {
                lecteur?.pause()
                Toast.makeText(this@PlayerActivity, R.string.video_retiree, Toast.LENGTH_LONG).show()
                finish()
            }
            // toute autre erreur (pas de réseau…) est ignorée : ce n'est qu'un compteur
        }
    }

    // ------------------------------------------------------------------ nos commandes

    private fun brancherBoutons() {
        // Un doigt sur la vidéo = afficher ou cacher les commandes (le voile attrape le doigt, pas YouTube)
        b.voile.setOnClickListener { montrerCommandes(!b.barreBas.isVisible) }

        b.btnRetour.setOnClickListener { finish() }
        b.btnCoeur.setOnClickListener { basculerCoeur() }
        b.btnPouce.setOnClickListener { ecarter() }
        b.btnFin.setOnClickListener { finish() }

        b.btnCentre.setOnClickListener {
            when (etat) {
                PlayerState.PLAYING, PlayerState.BUFFERING -> lecteur?.pause()
                PlayerState.ENDED -> { lecteur?.seekTo(0f); lecteur?.play() }
                else -> lecteur?.play()
            }
        }

        b.btnMoins10.setOnClickListener { sauter(-10) }
        b.btnPlus10.setOnClickListener { sauter(10) }

        b.curseur.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(barre: SeekBar, valeur: Int, parLeDoigt: Boolean) {
                if (parLeDoigt) b.tempsEcoule.text = formatDuree(valeur)
            }
            override fun onStartTrackingTouch(barre: SeekBar) {
                glisse = true
                minuteur.removeCallbacks(masquer)
            }
            override fun onStopTrackingTouch(barre: SeekBar) {
                glisse = false
                lecteur?.seekTo(barre.progress.toFloat())
                programmerMasquage()
            }
        })

        // Bouton « tourner l'écran » : bascule entre paysage et portrait
        b.btnEcran.setOnClickListener {
            val paysage = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation =
                if (paysage) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    /** « Je n'aime pas » depuis le lecteur : confirmation, puis la vidéo quitte la liste et le lecteur se ferme. */
    private fun ecarter() {
        minuteur.removeCallbacks(masquer)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ecarter_titre)
            .setMessage(R.string.ecarter_message)
            .setNegativeButton(R.string.ecarter_non) { _, _ -> programmerMasquage() }
            .setPositiveButton(R.string.ecarter_oui) { _, _ ->
                lecteur?.pause()
                val code = getSharedPreferences("gabytube", Context.MODE_PRIVATE).getString("code", "") ?: ""
                lifecycleScope.launch {
                    val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.ecarter(code, idVideo) } }
                    if (resultat.isFailure) {
                        Toast.makeText(this@PlayerActivity, R.string.pas_de_connexion, Toast.LENGTH_LONG).show()
                    }
                    finish()   // l'écran principal relit la liste à notre retour
                }
            }
            .show()
    }

    /** Le cœur du lecteur : plein et teal si la vidéo est aimée, vide et blanc sinon. */
    private fun dessinerCoeur() {
        b.btnCoeur.setImageResource(if (aime) R.drawable.ic_coeur_plein else R.drawable.ic_coeur)
        b.btnCoeur.setColorFilter(ContextCompat.getColor(this, if (aime) R.color.teal else R.color.blanc))
        b.btnCoeur.contentDescription = getString(if (aime) R.string.ne_plus_aimer else R.string.aimer)
    }

    /** Met ou retire le « J'aime » ; si le serveur refuse, on revient en arrière et on dit pourquoi. */
    private fun basculerCoeur() {
        val voulu = !aime
        aime = voulu
        dessinerCoeur()
        programmerMasquage()
        val code = getSharedPreferences("gabytube", Context.MODE_PRIVATE).getString("code", "") ?: ""
        lifecycleScope.launch {
            val resultat = withContext(Dispatchers.IO) { runCatching { Serveur.aimer(code, idVideo, voulu) } }
            resultat.onFailure { erreur ->
                aime = !voulu
                dessinerCoeur()
                val message = (erreur as? ErreurServeur)?.message ?: getString(R.string.pas_de_connexion)
                Toast.makeText(this@PlayerActivity, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Avance ou recule de quelques secondes, sans sortir de la vidéo. */
    private fun sauter(secondes: Int) {
        if (duree <= 0f) return   // durée pas encore connue : on ne saute nulle part
        val cible = (b.curseur.progress + secondes).coerceIn(0, duree.toInt())
        b.curseur.progress = cible
        b.tempsEcoule.text = formatDuree(cible)
        lecteur?.seekTo(cible.toFloat())
        programmerMasquage()
    }

    /** Met l'écran d'accord avec l'état du lecteur (en lecture, en pause, terminé, en erreur…). */
    private fun dessiner() {
        val enLecture = etat == PlayerState.PLAYING
        val termine = etat == PlayerState.ENDED
        val demarre = enLecture || etat == PlayerState.PAUSED || etat == PlayerState.BUFFERING || termine

        // L'affiche (la miniature) couvre le lecteur avant le démarrage et à la fin :
        // à la fin, elle cache les vidéos que YouTube suggère.
        // En pause on ne couvre rien : on veut pouvoir regarder tranquillement une étape du bricolage.
        b.affiche.isVisible = !demarre || termine || enErreur
        b.chargement.isVisible = !enErreur && ((!demarre && patience) || etat == PlayerState.BUFFERING)
        b.messageErreur.isVisible = enErreur

        b.btnCentre.setImageResource(
            when {
                termine -> R.drawable.ic_rejouer
                enLecture || etat == PlayerState.BUFFERING -> R.drawable.ic_pause
                else -> R.drawable.ic_lecture
            }
        )
        b.btnCentre.contentDescription = getString(
            when {
                termine -> R.string.revoir
                enLecture || etat == PlayerState.BUFFERING -> R.string.pause
                else -> R.string.lecture
            }
        )
        b.btnFin.isVisible = termine || enErreur

        // En lecture, les commandes s'effacent toutes seules ; sinon elles restent affichées
        if (enLecture) programmerMasquage() else montrerCommandes(true)
    }

    private fun montrerCommandes(visibles: Boolean) {
        minuteur.removeCallbacks(masquer)
        val pret = lecteur != null && !enErreur
        b.barreHaut.isVisible = visibles
        b.barreBas.isVisible = visibles && pret
        b.fondCommandes.isVisible = visibles
        b.btnCentre.isVisible = visibles && pret && !b.chargement.isVisible
        if (visibles && etat == PlayerState.PLAYING) minuteur.postDelayed(masquer, DELAI_MASQUAGE)
    }

    private fun programmerMasquage() {
        minuteur.removeCallbacks(masquer)
        if (etat == PlayerState.PLAYING && !glisse) minuteur.postDelayed(masquer, DELAI_MASQUAGE)
    }

    override fun onDestroy() {
        minuteur.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
