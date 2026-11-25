plugins {
    id("stillalive.android.library")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.yusuaois.stillalive.core.database"
    sourceSets.getByName("test").assets.srcDir("$projectDir/schemas")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.pluginApi)
    implementation(projects.core.datahub)
    implementation(projects.core.notify)
    implementation(projects.core.pluginHost)
    implementation(projects.core.scripting)
    implementation(projects.core.runtime)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    testImplementation(projects.core.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.room.testing)
}
