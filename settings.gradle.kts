pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            when (requested.id.id) {
                "com.android.application" -> useModule("com.android.tools.build:gradle:${requested.version}")
                "com.android.library" -> useModule("com.android.tools.build:gradle:${requested.version}")
                "org.jetbrains.kotlin.android" ->
                    useModule("org.jetbrains.kotlin:kotlin-gradle-plugin:${requested.version}")
                "org.jetbrains.kotlin.multiplatform" ->
                    useModule("org.jetbrains.kotlin:kotlin-gradle-plugin:${requested.version}")
                "org.jetbrains.compose" ->
                    useModule("org.jetbrains.compose:compose-gradle-plugin:${requested.version}")
                "androidx.room" ->
                    useModule("androidx.room:room-gradle-plugin:${requested.version}")
                "com.google.devtools.ksp" ->
                    useModule("com.google.devtools.ksp:symbol-processing-gradle-plugin:${requested.version}")
            }
        }
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// 构建脚本启用严格路径校验，IDE 同步时仅提示警告。
buildCache {
    local {
        directory = file(".build-cache/gradle-build-cache")
    }
}

val workspaceRoot = rootDir.canonicalFile
val workspacePrefix =
    workspaceRoot.path.trimEnd(java.io.File.separatorChar) + java.io.File.separatorChar

fun isInsideWorkspace(path: java.io.File): Boolean =
    path.canonicalFile.path.startsWith(workspacePrefix, ignoreCase = true)

val strictWorkspaceDirs =
    (System.getenv("AO3READER_STRICT_WORKSPACE") ?: "").equals("1", ignoreCase = true) ||
        gradle.startParameter.projectProperties["ao3reader.strictWorkspaceDirs"]
            ?.toBoolean() == true

fun checkWorkspaceDir(label: String, path: java.io.File) {
    if (isInsideWorkspace(path)) return
    val message = "$label 不在工作区内：${path.path}\n" +
        "期望位置：${workspaceRoot.path} 下的 .build-cache/ 与 .build-tmp/。\n" +
        "请用 bash scripts/build.sh 或 scripts\\build.ps1 构建（它们会在运行时算好这些目录）。\n" +
        "IDE 直接 Sync 时这条只是警告：Gradle 缓存与系统临时目录不在工作区不影响编译。"
    if (strictWorkspaceDirs) error(message) else logger.warn("警告：$message")
}

checkWorkspaceDir("GRADLE_USER_HOME", gradle.gradleUserHomeDir)
checkWorkspaceDir("java.io.tmpdir", java.io.File(System.getProperty("java.io.tmpdir")))

rootProject.name = "AO3Reader"

includeBuild("build-logic")

include(":app")
include(":shared")
include(":core:model")
include(":core:parsing")
include(":core:data")
include(":core:translation")
