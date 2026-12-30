plugins {
    id("virga.android.library")
    id("virga.android.hilt")
    id("virga.jvm.test")
}

android {
    namespace = "app.lusk.virga.sync"
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    lint {
        // Defined by the WorkManager lint rules, which only this module has.
        error += "SpecifyForegroundServiceType"
    }
    // Robolectric needs the merged manifest + resources on the unit-test
    // classpath; without this the test runtime cannot find AndroidManifest.xml.
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:data"))
    // Read the watchdog on/off preference to decide whether to (re)start the
    // persistent keep-alive service on boot / heartbeat.
    implementation(project(":core:datastore"))
    // Direct rclone use (RcloneEngine in SyncWorker/SyncExecutor) — explicit now
    // that core:data no longer re-exports rclone via api().
    implementation(project(":core:rclone"))

    implementation(libs.bundles.coroutines)
    implementation(libs.work.runtime.ktx)
    implementation(libs.hilt.work)
    ksp(libs.hilt.work.compiler)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)

    testImplementation(libs.work.testing)
    // SyncSchedulerTest builds an in-memory Room DB directly (was transitive via
    // core:data's old api() export — now explicit).
    testImplementation(project(":core:database"))
    // Integration tests run with Robolectric so they exercise the real
    // androidx.work.WorkManager backed by an in-memory database; this needs
    // the JUnit 4 vintage engine alongside the project's default JUnit 5.
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testRuntimeOnly(libs.junit5.vintage)
}
