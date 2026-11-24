plugins {
    id("stillalive.jvm.library")
    id("stillalive.serialization")
}

dependencies {
    api(projects.core.model)
    api(libs.kotlinx.serialization.json)
}
