plugins {
    id("ao3reader.android.library")
}

android {
    namespace = "org.ao3reader.core.translation"

}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}
