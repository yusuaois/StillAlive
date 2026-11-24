plugins {
    id("stillalive.jvm.library")
    id("stillalive.serialization")
}

dependencies {
    api(libs.kotlinx.coroutines.core)
}
