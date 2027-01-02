plugins {
    id("ao3reader.kmp.library")
}

android {
    namespace = "org.ao3reader.core.model"
}

kotlin {
    sourceSets {
        val androidUnitTest by getting {
            dependencies {
                implementation(libs.junit)
            }
        }
    }
}
