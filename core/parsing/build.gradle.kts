plugins {
    id("ao3reader.android.library")
}

android {
    namespace = "org.ao3reader.core.parsing"
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.jsoup)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation(libs.kotlinx.coroutines.android)
}
