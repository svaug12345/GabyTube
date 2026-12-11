package com.svaug.gabytube

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.svaug.gabytube.databinding.ItemVideoBinding
import java.util.Locale

/** Une case de la grille : la vidéo + « Gaby ne l'a pas encore ouverte ». */
data class Ligne(val video: Video, val nouvelle: Boolean)

/** Durée lisible : 75 → « 1:15 », 3700 → « 1:01:40 ». */
fun formatDuree(secondes: Int): String =
    if (secondes >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", secondes / 3600, secondes % 3600 / 60, secondes % 60)
    else String.format(Locale.ROOT, "%d:%02d", secondes / 60, secondes % 60)

/**
 * Fait le lien entre la liste des vidéos et la grille à l'écran (RecyclerView).
 * ListAdapter + DiffUtil : quand la liste change, seules les cases concernées
 * sont redessinées (et animées), pas toute la grille.
 */
class VideoAdapter(
    private val auClic: (Video) -> Unit,    // Gaby touche la vidéo
    private val auCoeur: (Video) -> Unit,   // Gaby touche le cœur
    private val auPouce: (Video) -> Unit,   // Gaby touche le pouce vers le bas
    private val auRangement: (Video) -> Unit, // Gaby touche le petit dossier
    private val auDemasquage: (Video) -> Unit, // Gaby touche l'œil (vue des vidéos masquées)
) : ListAdapter<Ligne, VideoAdapter.Case>(DIFFERENCES) {

    /**
     * Le nombre de miniatures par ligne (l'appli n'utilise plus que 1, les grandes). À 3 (« petites »), il n'y a plus la place pour tout :
     * on cache le nom de la chaîne et le dossier, et on réduit le titre.
     * À 1 (« grandes »), un titre court ne réserve pas une deuxième ligne vide.
     */
    /** true dans la vue « Masquées » : chaque vidéo montre l'œil qui la remet dans la liste. */
    var vueMasquees = false
        set(valeur) {
            if (field != valeur) {
                field = valeur
                notifyDataSetChanged()
            }
        }

    var colonnes = 1
        set(valeur) {
            if (field != valeur) {
                field = valeur
                notifyDataSetChanged()   // toutes les cases doivent être redessinées
            }
        }

    class Case(val b: ItemVideoBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Case =
        Case(ItemVideoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(case: Case, position: Int) {
        val ligne = getItem(position)
        val video = ligne.video
        with(case.b) {
            titre.text = video.titre
            chaine.text = video.chaine
            duree.text = formatDuree(video.duree)
            duree.isVisible = video.duree > 0 && !video.short
            badgeShort.isVisible = video.short
            badgeNouveau.isVisible = ligne.nouvelle
            miniature.load(video.miniature) { crossfade(true) }
            root.setOnClickListener { auClic(video) }

            // Le cœur : plein et teal si la vidéo est aimée, vide et gris sinon
            coeur.setImageResource(if (video.aime) R.drawable.ic_coeur_plein else R.drawable.ic_coeur)
            coeur.setColorFilter(ContextCompat.getColor(root.context, if (video.aime) R.color.teal else R.color.encre_douce))
            coeur.contentDescription = root.context.getString(if (video.aime) R.string.ne_plus_aimer else R.string.aimer)
            coeur.setOnClickListener { auCoeur(video) }
            pouce.setOnClickListener { auPouce(video) }
            demasquer.isVisible = vueMasquees
            demasquer.setOnClickListener { auDemasquage(video) }

            // Le dossier n'existe que pour une vidéo aimée ; il est teal quand elle est rangée dans une boîte
            val compact = colonnes >= 3
            titre.minLines = if (colonnes == 1) 1 else 2
            badgeParents.isVisible = video.parent
            rangement.isVisible = video.aime && !compact
            rangement.setColorFilter(ContextCompat.getColor(root.context, if (video.boite != null) R.color.teal else R.color.encre_douce))
            rangement.setOnClickListener { auRangement(video) }

            // INVISIBLE (et pas GONE) : le texte garde sa place, les boutons restent calés à droite
            chaine.visibility = if (compact) View.INVISIBLE else View.VISIBLE
            titre.textSize = if (compact) 12f else 14f
        }
    }

    companion object {
        private val DIFFERENCES = object : DiffUtil.ItemCallback<Ligne>() {
            override fun areItemsTheSame(a: Ligne, b: Ligne) = a.video.id == b.video.id
            override fun areContentsTheSame(a: Ligne, b: Ligne) = a == b
        }
    }
}
