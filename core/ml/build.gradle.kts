plugins {
    id("stillalive.jvm.library")
    id("stillalive.serialization")
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
}

val shippedModel = layout.projectDirectory.file("../../app/src/main/assets/models/activity_v1.json")
val shippedModelV2 = layout.projectDirectory.file("../../app/src/main/assets/models/activity_v2.json")
tasks.withType<Test>().configureEach {
    inputs.file(shippedModel).withPropertyName("shippedModel").withPathSensitivity(PathSensitivity.NONE)
    inputs.file(shippedModelV2).withPropertyName("shippedModelV2").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("stillalive.modelFile", shippedModel.asFile.absolutePath)
    systemProperty("stillalive.modelV2File", shippedModelV2.asFile.absolutePath)
}
