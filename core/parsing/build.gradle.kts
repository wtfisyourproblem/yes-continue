plugins {
    id("ao3reader.kmp.library")
}

android {
    namespace = "org.ao3reader.core.parsing"
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project(":core:model"))
            api(libs.ksoup)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies {
            implementation("com.tom-roush:pdfbox-android:2.0.27.0")
            implementation(libs.kotlinx.coroutines.android)
        }
        val androidUnitTest by getting {
            dependencies {
                implementation(libs.junit)
            }
        }
    }
}
