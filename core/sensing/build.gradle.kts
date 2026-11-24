plugins {
    id("stillalive.jvm.library")
    id("stillalive.serialization")
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.ml)
}

val appAssets = layout.projectDirectory.dir("../../app/src/main/assets")
tasks.withType<Test>().configureEach {
    inputs.dir(appAssets.dir("replay")).withPropertyName("replayAssets").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(appAssets.dir("protocols")).withPropertyName("protocols").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(appAssets.file("models/activity_v1.json")).withPropertyName("model").withPathSensitivity(PathSensitivity.NONE)
    inputs.file(appAssets.file("models/activity_v2.json")).withPropertyName("modelV2").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("stillalive.assetsDir", appAssets.asFile.absolutePath)
}
