plugins {
    `kotlin-dsl`
}

dependencies {
    compileOnly(libs.android.gradle.api)
    compileOnly(libs.kotlin.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("androidLibrary") {
            id = "ao3reader.android.library"
            implementationClass = "ao3reader.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidApplication") {
            id = "ao3reader.android.application"
            implementationClass = "ao3reader.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("kmpLibrary") {
            id = "ao3reader.kmp.library"
            implementationClass = "ao3reader.buildlogic.KmpLibraryConventionPlugin"
        }
    }
}
