import com.android.build.api.dsl.Lint
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestResult
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Configures the KGP DSL — replaces the AGP `kotlinOptions { }` block that was
 * removed in AGP 9. Sets a single jvmTarget for both Kotlin and Java compilation.
 */
internal fun Project.configureKotlinJvmTarget() {
    extensions.getByType<KotlinAndroidProjectExtension>().compilerOptions {
        jvmTarget.set(Versions.jvmTarget)
    }
}

/** Adds the core-library-desugaring dependency once per module. */
internal fun Project.addCoreLibraryDesugaring() {
    val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
    dependencies {
        add("coreLibraryDesugaring", libs.library("desugar-jdk-libs"))
    }
}

/** Looks up a library by alias from a version catalog. */
internal fun VersionCatalog.library(alias: String) =
    findLibrary(alias).orElseThrow { IllegalArgumentException("No library aliased '$alias' in catalog") }

/** Configures Android Lint across app and library modules so NewApi always fails the build. */
internal fun Lint.configureVirgaLint() {
    error += "NewApi"
    textReport = true
}

/**
 * Lint checks that only exist when a given library is on the module's classpath
 * (lint ignores a check id it does not know and reports it as `UnknownIssueId`, so each is
 * configured only by the plugin or module that brings the library in).
 *
 * Compose UI / runtime checks: configured by `virga.android.compose`.
 */
internal val composeLintChecks = setOf(
    "LocalContextGetResourceValueCall",
    "StateFlowValueCalledInComposition",
)

/** Turns the library-specific [checks] into hard failures so findings can't come back. */
internal fun Lint.failOn(checks: Set<String>) {
    error += checks
}

/** Configures Android Lint for library modules. NewApi and every other error check stay hard failures. */
internal fun Lint.configureVirgaLibraryLint() {
    configureVirgaLint()
}

/** Apply Kover so the module's unit-test coverage feeds the root project's
 * aggregated report (root merges these via `kover(project(...))`). Kover 0.9.8+
 * auto-populates each module's total report from its Android variants — no
 * per-variant wiring needed (0.9.1 couldn't see AGP 9's built-in-Kotlin
 * variants, which is why this needs the newer Kover).
 */
internal fun Project.configureKover() {
    pluginManager.apply("org.jetbrains.kotlinx.kover")
}

/** Apply JUnit Platform + a one-line summary listener to every Test task. */
internal fun Project.configureTestTasks() {
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging {
            events("skipped", "failed")
        }
        addTestListener(object : org.gradle.api.tasks.testing.TestListener {
            override fun beforeSuite(suite: TestDescriptor) = Unit
            override fun beforeTest(testDescriptor: TestDescriptor) = Unit
            override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit
            override fun afterSuite(suite: TestDescriptor, result: TestResult) {
                if (suite.parent == null) {
                    logger.lifecycle(
                        "${project.path} tests: ${result.testCount} total, " +
                            "${result.successfulTestCount} passed, " +
                            "${result.failedTestCount} failed, " +
                            "${result.skippedTestCount} skipped",
                    )
                }
            }
        })
    }
}
