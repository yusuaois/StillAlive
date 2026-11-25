plugins {
    id("stillalive.jvm.library")
    id("stillalive.serialization")
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    api(projects.core.pluginApi)
    api(projects.core.ml)
    api(projects.core.sensing)
    api(projects.core.datahub)
    api(projects.core.notify)
    api(projects.core.pluginHost)
    implementation(projects.core.scripting)
    testImplementation(projects.core.testing)
}

val appAssets = layout.projectDirectory.dir("../../app/src/main/assets")
val dataContract = layout.projectDirectory.file("../../docs/data-contract.md")
tasks.withType<Test>().configureEach {
    inputs.dir(appAssets.dir("replay")).withPropertyName("replayAssets").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(appAssets.file("models/activity_v1.json")).withPropertyName("model").withPathSensitivity(PathSensitivity.NONE)
    inputs.file(dataContract).withPropertyName("dataContract").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("stillalive.assetsDir", appAssets.asFile.absolutePath)
    systemProperty("stillalive.dataContract", dataContract.asFile.absolutePath)
}
