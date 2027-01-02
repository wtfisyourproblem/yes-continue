plugins {
    id("ao3reader.kmp.library")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.ao3reader.core.data"
}

room {
    schemaDirectory("$projectDir/schemas")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":core:model"))
            implementation(project(":core:parsing"))
            implementation(project(":core:translation"))

            implementation(libs.androidx.room.runtime)
            implementation(libs.androidx.datastore.preferences.core)
            implementation(libs.ktor.client.core)
            implementation(libs.okio)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.androidx.datastore.preferences)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
            implementation(libs.androidx.sqlite.bundled)
        }
        val androidUnitTest by getting {
            dependencies {
                implementation(libs.junit)
            }
        }
    }
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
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
