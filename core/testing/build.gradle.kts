plugins {
    id("stillalive.jvm.library")
}

dependencies {
    api(projects.core.model)
    api(projects.core.common)
    api(projects.core.pluginApi)
    api(projects.core.ml)
    api(projects.core.sensing)
    api(projects.core.datahub)
    api(projects.core.notify)
    api(projects.core.pluginHost)
    api(projects.core.runtime)
    api(projects.core.scripting)
    api(libs.kotlinx.coroutines.test)
    api(libs.junit4)
    api(libs.truth)
}
