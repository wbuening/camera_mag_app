import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.wolfgangbuening.magnifier"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.wolfgangbuening.magnifier"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // R8/Proguard aktiviert. Der Projektcode reflektiert nichts,
            // daher sind keine zusätzlichen Keep-Regeln nötig.
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            // Optionale Release-Signierung: Eine Datei keystore.properties
            // (NICHT ins Repo einchecken, *.keystore/*.jks sind bereits in
            // .gitignore) im Projekt-Root-Verzeichnis anlegen:
            //   storeFile=PFAD/ZUM/RELEASE.KEYSTORE
            //   storePassword=...
            //   keyAlias=...
            //   keyPassword=...
            // Ohne diese Datei wird der Release-Build mit dem Debug-Keystore
            // signiert (nur für Tests/Interne Nutzung!).
            val keystoreProps = rootProject.file("keystore.properties")
            if (keystoreProps.exists()) {
                val props = Properties()
                keystoreProps.inputStream().use { props.load(it) }
                signingConfigs.create("release") {
                    storeFile = rootProject.file(props.getProperty("storeFile"))
                    storePassword = props.getProperty("storePassword")
                    keyAlias = props.getProperty("keyAlias")
                    keyPassword = props.getProperty("keyPassword")
                }
                signingConfig = signingConfigs.getByName("release")
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    // ViewModel für zustandserhaltende App-Logik (Zoom, Freeze, Filter, Licht).
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.2")
    // Stellt den viewModels()-Delegate für AppCompatActivity bereit.
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    
    // CameraX dependencies
    val cameraxVersion = "1.4.2"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}