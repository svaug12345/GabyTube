// Fichier racine : on déclare juste les versions des plugins Android et Kotlin
// (mêmes versions que l'appli Livres audio, qui compile avec Android 16 / API 36)
plugins {
    id("com.android.application") version "8.9.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
