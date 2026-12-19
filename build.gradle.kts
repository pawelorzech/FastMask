plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

allprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")

    configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        android.set(true)
        ignoreFailures.set(false)
        filter {
            exclude("**/generated/**")
            exclude("**/build/**")
        }
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    baseline = file("$rootDir/config/detekt/detekt-baseline.xml")
    source.setFrom(
        files(
            "$rootDir/app/src/main/java",
            "$rootDir/app/src/test/java",
            "$rootDir/app/src/androidTest/java",
        ),
    )
}

tasks.register<Exec>("installGitHooks") {
    group = "git"
    description = "Configures git core.hooksPath to .githooks."
    workingDir = rootDir
    commandLine("git", "config", "core.hooksPath", ".githooks")
}

tasks.register("preCommitCheck") {
    group = "verification"
    description = "Runs ktlintCheck, detekt, lintDebug, and testDebugUnitTest."
    dependsOn("ktlintCheck", ":app:ktlintCheck", "detekt", ":app:lintDebug", ":app:testDebugUnitTest")
}
