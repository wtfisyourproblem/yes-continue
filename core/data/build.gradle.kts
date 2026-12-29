plugins {
    id("ao3reader.android.library")
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.ao3reader.core.data"
}

ksp {
    arg("room.schemaLocation", layout.projectDirectory.dir("schemas").asFile.absolutePath)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:parsing"))
    implementation(project(":core:translation"))

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.jsoup)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)
    testImplementation(libs.junit)
}

configurations.matching { it.name.contains("ksp", ignoreCase = true) }.configureEach {
    resolutionStrategy.eachDependency {
        when {
            requested.group == "com.google.devtools.ksp" && requested.name == "symbol-processing-api" ->
                useVersion("2.2.20-2.0.3")
            requested.group == "org.jetbrains.kotlin" && requested.name in setOf("kotlin-stdlib", "kotlin-stdlib-common") ->
                useVersion("2.3.20")
            requested.group == "org.jetbrains.kotlin" && requested.name == "kotlin-metadata-jvm" ->
                useVersion("2.2.20")
        }
    }
}
