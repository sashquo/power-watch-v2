import java.util.Properties
import java.io.InputStreamReader
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")
android { namespace = "com.example.powerwatchviewer"; compileSdk = 35
 defaultConfig {
   applicationId = "com.example.powerwatchviewer"; minSdk = 26; targetSdk = 35; versionCode = 31; versionName = "1.4.8"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
   val location = Properties().apply { rootProject.file("private-location.properties").takeIf { it.exists() }?.inputStream()?.use { load(InputStreamReader(it, Charsets.UTF_8)) } }
   fun literal(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
   buildConfigField("String", "DEFAULT_STREET", literal(location.getProperty("street", "")))
   buildConfigField("String", "DEFAULT_HOUSE", literal(location.getProperty("house", "")))
   buildConfigField("String", "DEFAULT_GROUP", "\"37.1\"")
 }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
 buildFeatures { compose = true; buildConfig = true }
}
dependencies {
 implementation("com.garmin.connectiq:ciq-companion-app-sdk:2.2.0@aar")
 implementation(platform("androidx.compose:compose-bom:2024.12.01"))
 androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
 implementation("androidx.activity:activity-compose:1.9.3")
 implementation("androidx.compose.material3:material3")
 implementation("androidx.compose.ui:ui")
 implementation("androidx.compose.foundation:foundation")
 implementation("androidx.compose.material:material-icons-extended")
 implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
 implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
 implementation("androidx.work:work-runtime-ktx:2.9.1")
 implementation("com.google.firebase:firebase-messaging:24.1.0")
 implementation("com.google.android.gms:play-services-base:18.5.0")
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.json:json:20240303")
 androidTestImplementation("androidx.test.ext:junit:1.2.1")
 androidTestImplementation("androidx.test:rules:1.6.1")
 androidTestImplementation("androidx.compose.ui:ui-test-junit4")
 debugImplementation("androidx.compose.ui:ui-test-manifest")
 debugImplementation("androidx.compose.ui:ui-tooling")
 implementation("androidx.compose.ui:ui-tooling-preview")
}
