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
 * Configures Android Lint for library modules.
 *
 * Pre-existing errors surfaced when enabling lintDebug across library modules are kept as
 * warnings (never disabled or hidden behind a baseline) until fixed in follow-up tasks.
 * NewApi and every other error-severity check remain hard failures.
 */
internal fun Lint.configureVirgaLibraryLint() {
    configureVirgaLint()
    warning += setOf(
        "LocalContextGetResourceValueCall",
        "StateFlowValueCalledInComposition",
        "MissingPermission",
        "SpecifyForegroundServiceType",
    )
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
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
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
