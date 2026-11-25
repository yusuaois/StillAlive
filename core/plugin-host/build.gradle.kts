plugins {
    id("stillalive.jvm.library")
    id("stillalive.serialization")
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    api(projects.core.pluginApi)
    implementation(projects.core.datahub)
    api(projects.core.notify)
    testImplementation(projects.core.testing)
}
