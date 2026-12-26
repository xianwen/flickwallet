pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "flick-wallet"
include(":sync-runtime", ":app", ":ui", ":data", ":core", ":core-rust")
listOf("benchmark", "testsupport").filter { rootDir.resolve("$it/build.gradle.kts").isFile }.forEach { include(":$it") }

val gradleCacheUrl = System.getenv("GRADLE_CACHE_URL").takeUnless { System.getenv("GRADLE_CACHE_OFF") == "true" }
buildCache {
    local {
        isEnabled = true
    }
    if (!gradleCacheUrl.isNullOrBlank()) {
        remote<HttpBuildCache> {
            url = uri(gradleCacheUrl)
            isAllowInsecureProtocol = true
            isAllowUntrustedServer = false
            isPush = System.getenv("GRADLE_CACHE_PUSH") == "true"
            val user = System.getenv("GRADLE_CACHE_USER")
            val pass = System.getenv("GRADLE_CACHE_PASSWORD")
            if (!user.isNullOrBlank() && !pass.isNullOrBlank()) {
                credentials {
                    username = user
                    password = pass
                }
            }
        }
    }
}
