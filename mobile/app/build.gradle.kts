import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val sharedSchemaDir = rootProject.layout.projectDirectory.dir("../shared-schema").asFile

fun sha256(file: java.io.File): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
    return digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

val ddl0001Hash = sha256(java.io.File(sharedSchemaDir, "sql/0001_init.sql"))
val ddl0002Hash = sha256(java.io.File(sharedSchemaDir, "sql/0002_indexes.sql"))

android {
    namespace = "com.localfocusguard.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.localfocusguard.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField("String", "DDL_0001_SHA256", "\"$ddl0001Hash\"")
        buildConfigField("String", "DDL_0002_SHA256", "\"$ddl0002Hash\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main") {
            // Nhung DDL truc tiep tu shared-schema/sql (khong copy tay).
            assets.srcDir(java.io.File(sharedSchemaDir, "sql"))
        }
        getByName("test") {
            // Test vectors/doc lap tu shared-schema tren classpath.
            resources.srcDir(sharedSchemaDir)
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
