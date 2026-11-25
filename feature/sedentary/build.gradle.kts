plugins {
    id("stillalive.plugin")
}

val appAssets = layout.projectDirectory.dir("../../app/src/main/assets")
tasks.withType<Test>().configureEach {
    inputs.dir(appAssets.dir("scripts")).withPropertyName("exampleScripts").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("stillalive.assetsDir", appAssets.asFile.absolutePath)
}
