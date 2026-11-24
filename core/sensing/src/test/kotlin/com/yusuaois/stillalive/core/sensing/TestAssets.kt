package com.yusuaois.stillalive.core.sensing

import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.ml.classifier.LogRegClassifier
import com.yusuaois.stillalive.core.ml.classifier.LogRegModelFile
import com.yusuaois.stillalive.core.ml.classifier.ModelVariant
import com.yusuaois.stillalive.core.ml.v2.MotionModelFile
import com.yusuaois.stillalive.core.sensing.replay.ReplayLibrary
import com.yusuaois.stillalive.core.sensing.replay.Scenario
import kotlinx.coroutines.yield
import java.io.File
import kotlin.time.Duration

/** The app assets (replay data, scenarios, model), shared by the tests of this module. */
object TestAssets {
    private val dir = File(System.getProperty("stillalive.assetsDir"))

    val library: ReplayLibrary by lazy {
        File(dir, "replay/samples.bin").inputStream().use { ReplayLibrary.load(File(dir, "replay/index.json").readText(), it) }
    }

    fun scenario(id: String): Scenario = Scenario.parse(File(dir, "replay/scenarios/$id.json").readText())

    fun protocolFiles(): List<File> = File(dir, "protocols").listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }

    private val model by lazy { LogRegModelFile.parse(File(dir, "models/activity_v1.json").readText()) }
    val fullClassifier by lazy { LogRegClassifier(model, ModelVariant.FULL) }
    val accOnlyClassifier by lazy { LogRegClassifier(model, ModelVariant.ACC_ONLY) }
    val modelV2: MotionModelFile by lazy { MotionModelFile.parse(File(dir, "models/activity_v2.json").readText()) }
}

/** Wall time that only moves when someone sleeps. */
class FakeWallTime : WallTimeSource {
    var nanos = 0L
    override fun elapsedNanos(): Long = nanos
    override suspend fun sleep(duration: Duration) {
        nanos += duration.inWholeNanoseconds
        yield()
    }
}
