// build-logic is a separate build, so the pins in the root build.gradle.kts never reach
// it. Gradle's own kotlin-dsl plugin brings an older kotlin-gradle-plugin, and the
// plugins compiled here pull freemarker (via Kover) and guava. All of it runs only on
// the build machine and none of it ships in the APK; pin it so the dependency graph
// is clean. Revisit on every Gradle, AGP or Kotlin bump.
buildscript {
    configurations.classpath {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlin" && requested.name == "kotlin-gradle-plugin") {
                useVersion("2.4.20")
            }
        }
    }
}

plugins {
    `kotlin-dsl`
}

group = "app.lusk.virga.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

configurations.configureEach {
    resolutionStrategy.eachDependency {
        when (requested.module.toString()) {
            "org.freemarker:freemarker" -> useVersion("2.3.35")
            "com.google.guava:guava" ->
                useVersion(if (requested.version.orEmpty().endsWith("-android")) "33.7.2-android" else "33.7.2-jre")
        }
    }
}

dependencies {
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.ksp.gradle.plugin)
    compileOnly(libs.kover.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("androidLibrary") {
            id = "virga.android.library"
            implementationClass = "AndroidLibraryConventionPlugin"
        }
        register("androidApplication") {
            id = "virga.android.application"
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("androidCompose") {
            id = "virga.android.compose"
            implementationClass = "AndroidComposeConventionPlugin"
        }
        register("androidHilt") {
            id = "virga.android.hilt"
            implementationClass = "AndroidHiltConventionPlugin"
        }
        register("jvmTest") {
            id = "virga.jvm.test"
            implementationClass = "JvmTestConventionPlugin"
        }
    }
}
