plugins {
    id("stillalive.android.library")
    id("stillalive.hilt.android")
}

android {
    namespace = "com.yusuaois.stillalive.core.platform"
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.pluginApi)
    implementation(projects.core.sensing)
    implementation(projects.core.datahub)
    implementation(projects.core.notify)
    implementation(projects.core.runtime)
    implementation(projects.core.permissions)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(projects.core.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
