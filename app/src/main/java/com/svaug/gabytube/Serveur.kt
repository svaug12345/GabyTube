package com.svaug.gabytube

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Une vidéo de la liste, telle que le serveur la décrit. */
data class Video(
    val id: String,        // l'identifiant YouTube (11 caractères)
    val titre: String,
    val chaine: String,
    val duree: Int,        // en secondes (0 = inconnue)
    val short: Boolean,    // true = vidéo verticale « Short »
    val aime: Boolean,     // true = Gaby a mis un cœur
    val boite: String?,    // la boîte où elle a rangé cette vidéo aimée (null = pas rangée)
    val parent: Boolean,   // true = « J'aime parents » : poussée par papa ou maman
    val ajouteeLe: Long,
) {
    /** Petite image pour la grille (YouTube la fournit pour chaque vidéo). */
    val miniature: String get() = "https://i.ytimg.com/vi/$id/mqdefault.jpg"

    /** Image plus grande, affichée dans le lecteur avant et après la lecture. */
    val affiche: String get() = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
}

/** La réponse du serveur : la liste, et ce que Gaby peut encore demander aujourd'hui. */
data class Liste(
    val videos: List<Video>,
    val reste: Int,              // demandes d'idées encore possibles aujourd'hui
    val pause: Boolean,          // true = un parent a mis les demandes en pause
    val ajoutees: List<String>,  // identifiants des vidéos qui viennent d'être ajoutées
    val message: String?,        // petit mot à afficher (« 4 nouvelles idées ! »)
    // Les sous-thèmes ajoutés par l'IA, sous la forme (thème, sous-thème). null = le serveur n'en parle pas cette fois.
    val sousThemes: List<Pair<String, String>>?,
)

/** Le serveur a refusé : `statut` est le code HTTP (401 = mauvais code, 429 = quota…). */
class ErreurServeur(val statut: Int, val code: String, message: String) : Exception(message)

/**
 * Tout ce que l'appli sait demander au serveur GabyTube.
 *
 * L'appli ne parle JAMAIS directement à YouTube pour chercher des vidéos :
 * elle demande au serveur, qui applique les règles (liste limitée, filtres,
 * vidéos retirées par les parents…). Ces fonctions font du réseau : il faut
 * les appeler hors du fil principal (voir `withContext(Dispatchers.IO)`).
 */
object Serveur {
    // L'adresse est fixée à la compilation (voir app/build.gradle.kts) :
    // https://gabytube.sebastien-vaug.workers.dev pour l'appli publiée.
    private val ADRESSE = BuildConfig.SERVEUR
    private val JSON = "application/json; charset=utf-8".toMediaType()

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)   // une recherche d'idées peut prendre quelques secondes
        .build()

    /** Envoie une requête ; `corps` absent = lecture (GET), présent = action (POST). */
    private fun appeler(code: String, chemin: String, corps: JSONObject? = null): JSONObject {
        val requete = Request.Builder()
            .url("$ADRESSE/api/$chemin")
            .header("X-Code", code)   // le code d'accès tapé au premier lancement
        if (corps != null) requete.post(corps.toString().toRequestBody(JSON))

        client.newCall(requete.build()).execute().use { reponse ->
            val texte = reponse.body?.string().orEmpty()
            val json = try { JSONObject(texte) } catch (e: Exception) { JSONObject() }
            if (!reponse.isSuccessful) {
                throw ErreurServeur(
                    reponse.code,
                    json.optString("erreur", "inconnue"),
                    json.optString("message", "Le serveur a répondu ${reponse.code}."),
                )
            }
            return json
        }
    }

    /** La liste des vidéos visibles. */
    fun liste(code: String): Liste = lire(appeler(code, "videos"))

    /** Demande de nouvelles idées. Un texte vide = « Surprends-moi » (thème au hasard). */
    fun demander(code: String, texte: String): Liste =
        lire(appeler(code, "demande", JSONObject().put("texte", texte)))

    /**
     * Prévient le serveur que la vidéo est ouverte (pour l'historique des parents).
     * Lève une ErreurServeur 404 si un parent l'a retirée entre-temps.
     */
    fun signalerVue(code: String, id: String) {
        appeler(code, "vue", JSONObject().put("id", id))
    }

    /**
     * Met ou retire un « J'aime ». Une vidéo aimée ne sort plus de la liste et oriente les idées suivantes.
     * Lève une ErreurServeur 409 quand le nombre maximum de « J'aime » est atteint.
     */
    fun aimer(code: String, id: String, aime: Boolean) {
        appeler(code, "aime", JSONObject().put("id", id).put("aime", aime))
    }

    /** Range une vidéo aimée dans une boîte (texte vide = la sortir de sa boîte). */
    fun ranger(code: String, id: String, boite: String) {
        appeler(code, "ranger", JSONObject().put("id", id).put("boite", boite))
    }

    /** « Je n'aime pas » : la vidéo quitte la liste et ne sera plus proposée. */
    fun ecarter(code: String, id: String) {
        appeler(code, "ecarter", JSONObject().put("id", id))
    }

    /**
     * Le « + d'idées » d'un thème : le serveur demande à une IA de nouveaux sous-thèmes
     * (en lui donnant ceux qui existent déjà) et renvoie la liste complète des sous-thèmes ajoutés.
     */
    fun plusDeSousThemes(code: String, theme: String, existants: List<String>): List<Pair<String, String>> {
        val corps = JSONObject().put("theme", theme).put("existants", JSONArray(existants))
        return lireSousThemes(appeler(code, "themes/plus", corps)) ?: emptyList()
    }

    /** Lit la liste « sous_themes » d'une réponse, si elle y est. */
    private fun lireSousThemes(json: JSONObject): List<Pair<String, String>>? {
        val tableau = json.optJSONArray("sous_themes") ?: return null
        val liste = mutableListOf<Pair<String, String>>()
        for (i in 0 until tableau.length()) {
            val t = tableau.getJSONObject(i)
            liste += t.optString("theme") to t.optString("texte")
        }
        return liste
    }

    /** Transforme le JSON du serveur en objets Kotlin. */
    private fun lire(json: JSONObject): Liste {
        val videos = mutableListOf<Video>()
        val tableau = json.optJSONArray("videos")
        if (tableau != null) {
            for (i in 0 until tableau.length()) {
                val v = tableau.getJSONObject(i)
                videos += Video(
                    id = v.getString("id"),
                    titre = v.optString("titre"),
                    chaine = v.optString("chaine"),
                    duree = v.optInt("duree"),
                    short = v.optInt("short") == 1,
                    aime = v.optInt("aime") == 1,
                    // isNull : en JSON, « pas de boîte » arrive sous la forme null
                    boite = if (v.isNull("boite")) null else v.optString("boite").ifEmpty { null },
                    parent = v.optInt("parent") == 1,
                    ajouteeLe = v.optLong("ajoutee_le"),
                )
            }
        }
        val ajoutees = mutableListOf<String>()
        json.optJSONArray("ajoutees")?.let { a -> for (i in 0 until a.length()) ajoutees += a.getString(i) }
        return Liste(
            videos = videos,
            reste = json.optInt("reste"),
            pause = json.optBoolean("pause"),
            ajoutees = ajoutees,
            message = if (json.has("message")) json.getString("message") else null,
            sousThemes = lireSousThemes(json),
        )
    }
}
