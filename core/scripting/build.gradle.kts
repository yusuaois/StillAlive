plugins {
    id("stillalive.jvm.library")
    id("stillalive.serialization")
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    api(projects.core.pluginApi)
    implementation(libs.quickjs)

    testImplementation(projects.core.testing)
}
