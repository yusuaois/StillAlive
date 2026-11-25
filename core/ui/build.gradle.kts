plugins {
    id("stillalive.android.library")
    id("stillalive.android.compose")
}

android {
    namespace = "com.yusuaois.stillalive.core.ui"
    testOptions {
        unitTests.all {
            // Robolectric + Compose need more than the default 512 MB
            it.maxHeapSize = "1536m"
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.pluginApi)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.compose.material.icons.core)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.compose.ui.test.manifest)
}
