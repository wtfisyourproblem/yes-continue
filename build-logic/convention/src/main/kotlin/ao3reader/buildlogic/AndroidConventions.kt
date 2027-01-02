package ao3reader.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

private data class AndroidSdkVersions(
    val compileSdk: Int,
    val minSdk: Int,
    val targetSdk: Int,
    val buildTools: String,
    val javaVersion: JavaVersion,
)

private fun Project.readSdkVersions(): AndroidSdkVersions {
    val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

    fun value(name: String): String =
        libs.findVersion(name).orElseThrow {
            IllegalStateException("libs.versions.toml 缺少 [versions] $name")
        }.requiredVersion

    return AndroidSdkVersions(
        compileSdk = value("compileSdk").toInt(),
        minSdk = value("minSdk").toInt(),
        targetSdk = value("targetSdk").toInt(),
        buildTools = value("buildTools"),
        javaVersion = JavaVersion.toVersion(value("javaVersion")),
    )
}

private fun Project.configureKotlinJvmTarget(javaVersion: JavaVersion) {
    extensions.configure<KotlinAndroidProjectExtension> {
        compilerOptions {
            jvmTarget.set(JvmTarget.fromTarget(javaVersion.toString()))
        }
    }
}

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        pluginManager.apply("org.jetbrains.kotlin.android")

        val versions = readSdkVersions()
        extensions.configure<LibraryExtension> {
            compileSdk = versions.compileSdk
            buildToolsVersion = versions.buildTools
            defaultConfig.minSdk = versions.minSdk
            compileOptions {
                sourceCompatibility = versions.javaVersion
                targetCompatibility = versions.javaVersion
            }
        }
        configureKotlinJvmTarget(versions.javaVersion)
    }
}

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        pluginManager.apply("org.jetbrains.kotlin.android")

        val versions = readSdkVersions()
        extensions.configure<ApplicationExtension> {
            compileSdk = versions.compileSdk
            buildToolsVersion = versions.buildTools
            defaultConfig {
                minSdk = versions.minSdk
                targetSdk = versions.targetSdk
            }
            compileOptions {
                sourceCompatibility = versions.javaVersion
                targetCompatibility = versions.javaVersion
            }
        }
        configureKotlinJvmTarget(versions.javaVersion)
    }
}

class KmpLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        pluginManager.apply("org.jetbrains.kotlin.multiplatform")

        val versions = readSdkVersions()
        extensions.configure<LibraryExtension> {
            compileSdk = versions.compileSdk
            buildToolsVersion = versions.buildTools
            defaultConfig.minSdk = versions.minSdk
            compileOptions {
                sourceCompatibility = versions.javaVersion
                targetCompatibility = versions.javaVersion
            }
        }
        extensions.configure<KotlinMultiplatformExtension> {
            androidTarget {
                compilerOptions {
                    jvmTarget.set(JvmTarget.fromTarget(versions.javaVersion.toString()))
                }
            }
            iosArm64()
            iosSimulatorArm64()
            applyDefaultHierarchyTemplate()
        }
    }
}
