plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.svaug.gabytube"
    compileSdk = 36   // Android 16

    defaultConfig {
        applicationId = "com.svaug.gabytube"
        minSdk = 26          // Android 8 minimum
        targetSdk = 36
        // ⚠️ À augmenter à CHAQUE mise à jour (versionCode +1, versionName au choix).
        // C'est versionName que l'appli compare avec la dernière version publiée sur GitHub.
        versionCode = 11
        versionName = "0.7.2"

        // Adresse du serveur, lue dans le code avec BuildConfig.SERVEUR.
        // Les essais automatiques (dossier essai/) la remplacent par un serveur local :
        //   gradle assembleDebug -PserveurEssai=http://10.0.2.2:8787
        val serveurEssai = providers.gradleProperty("serveurEssai").orNull
        buildConfigField("String", "SERVEUR", "\"${serveurEssai ?: "https://gabytube.sebastien-vaug.workers.dev"}\"")
        // Le http « simple » (sans s) n'est autorisé que pour ces essais ; l'appli publiée n'accepte que le https.
        manifestPlaceholders["httpSimple"] = (serveurEssai != null).toString()
    }

    // Clé de signature fixe : indispensable pour installer une mise à jour
    // par-dessus l'ancienne version sans tout désinstaller.
    signingConfigs {
        create("release") {
            storeFile = file("gabytube.jks")
            storePassword = "gabytube"
            keyAlias = "gabytube"
            keyPassword = "gabytube"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true   // pour lire le numéro de version dans le code (BuildConfig.VERSION_NAME)
        viewBinding = true   // accès direct aux vues des layouts (b.liste, b.btnIdees…)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")            // enableEdgeToEdge()
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")  // lifecycleScope (tâches en arrière-plan)
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4") // miniatures au format 16:9
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0") // « tirer pour rafraîchir »
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // OkHttp : les requêtes vers le serveur GabyTube et vers GitHub (mises à jour)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Coil : charge et met en cache les miniatures des vidéos
    implementation("io.coil-kt:coil:2.7.0")
    // Le lecteur YouTube officiel (« IFrame Player ») emballé dans une vue Android.
    // On le pilote depuis le code : l'enfant ne touche jamais la page YouTube elle-même.
    implementation("com.pierfrancescosoffritti.androidyoutubeplayer:core:13.1.0")
}
