plugins {
    id("stillalive.android.library")
}

android {
    namespace = "com.yusuaois.stillalive.core.permissions"
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
}
