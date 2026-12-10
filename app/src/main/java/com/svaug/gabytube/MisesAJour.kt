package com.svaug.gabytube

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Mises à jour de l'appli.
 *
 * L'appli n'est pas sur le Play Store : chaque version est publiée dans les
 * « Releases » du dépôt GitHub. On compare donc le numéro de la dernière release
 * avec celui de l'appli installée ; s'il est plus grand, on télécharge l'APK
 * et on le confie à l'installateur d'Android (sans jamais ouvrir de navigateur).
 */
object MisesAJour {
    private const val DERNIERE_RELEASE = "https://api.github.com/repos/svaug12345/GabyTube/releases/latest"

    /** Ce que GitHub annonce : le numéro de version et l'adresse du fichier APK. */
    data class Publication(val version: String, val urlApk: String?)

    /** Lit la dernière version publiée sur GitHub. Réseau : à appeler hors du fil principal. */
    fun derniere(): Publication {
        val requete = Request.Builder()
            .url(DERNIERE_RELEASE)
            .header("Accept", "application/vnd.github+json")
            .build()
        Serveur.client.newCall(requete).execute().use { r ->
            if (!r.isSuccessful) throw IOException("GitHub répond ${r.code}")
            val json = JSONObject(r.body?.string().orEmpty())
            // Dans la release, on cherche le fichier qui se termine par .apk
            var urlApk: String? = null
            val fichiers = json.optJSONArray("assets")
            if (fichiers != null) {
                for (i in 0 until fichiers.length()) {
                    val f = fichiers.getJSONObject(i)
                    if (f.optString("name").endsWith(".apk")) urlApk = f.optString("browser_download_url")
                }
            }
            return Publication(json.getString("tag_name").removePrefix("v"), urlApk)
        }
    }

    /**
     * Compare deux versions « 1.11.10 » et « 1.11.9 » nombre par nombre
     * (en texte, « 1.11.10 » serait plus petit que « 1.11.9 »).
     * Renvoie > 0 si `a` est plus récente que `b`.
     */
    fun comparer(a: String, b: String): Int {
        val x = a.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    /** Télécharge l'APK dans le dossier temporaire de l'appli. Réseau : hors du fil principal. */
    fun telecharger(contexte: Context, url: String): File {
        val dossier = File(contexte.cacheDir, "maj").apply { mkdirs() }
        val apk = File(dossier, "GabyTube.apk")
        Serveur.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Téléchargement refusé (${r.code})")
            val corps = r.body ?: throw IOException("Téléchargement vide")
            apk.outputStream().use { sortie -> corps.byteStream().copyTo(sortie) }
        }
        return apk
    }

    /**
     * Ouvre l'installateur d'Android sur l'APK téléchargé.
     * Android vérifie lui-même que le fichier est signé avec la même clé que
     * l'appli installée : un APK venu d'ailleurs serait refusé.
     * (La première fois, Android demande d'autoriser GabyTube à installer des applis.)
     */
    fun installer(contexte: Context, apk: File) {
        // FileProvider : prête le fichier à l'installateur sans l'exposer aux autres applis
        val adresse = FileProvider.getUriForFile(contexte, "${contexte.packageName}.fichiers", apk)
        val intention = Intent(Intent.ACTION_VIEW)
            .setDataAndType(adresse, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        contexte.startActivity(intention)
    }
}
