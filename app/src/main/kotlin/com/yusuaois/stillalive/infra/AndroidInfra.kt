package com.yusuaois.stillalive.infra

import android.content.res.AssetManager
import android.util.Log
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.ml.classifier.LogRegClassifier
import com.yusuaois.stillalive.core.ml.classifier.LogRegModelFile
import com.yusuaois.stillalive.core.ml.classifier.ModelVariant
import com.yusuaois.stillalive.core.runtime.ReplayCatalog
import com.yusuaois.stillalive.core.ml.v2.MotionModelFile
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.sensing.pipeline.ClassifierPipeline
import com.yusuaois.stillalive.core.sensing.pipeline.PocketPipeline
import com.yusuaois.stillalive.core.sensing.pipeline.RecognitionSettings
import com.yusuaois.stillalive.core.sensing.pipeline.SensingPipeline
import com.yusuaois.stillalive.core.sensing.replay.ReplayLibrary
import com.yusuaois.stillalive.core.sensing.replay.Scenario

/** Logger port → Logcat. */
class LogcatLogger : Logger {
    override fun debug(tag: String, message: String) { Log.d("SA/$tag", message) }
    override fun info(tag: String, message: String) { Log.i("SA/$tag", message) }
    override fun warn(tag: String, message: String, error: Throwable?) { Log.w("SA/$tag", message, error) }
    override fun error(tag: String, message: String, error: Throwable?) { Log.e("SA/$tag", message, error) }
}

/** Replay data and scenarios shipped in the APK assets (`replay/`). */
class AssetReplayCatalog(private val assets: AssetManager) : ReplayCatalog {
    private val library by lazy {
        val index = assets.open("replay/index.json").bufferedReader().use { it.readText() }
        assets.open("replay/samples.bin").use { ReplayLibrary.load(index, it) }
    }

    override val scenarioIds: List<String>
        get() = assets.list("replay/scenarios").orEmpty().filter { it.endsWith(".json") }.map { it.removeSuffix(".json") }.sorted()

    override fun library(): ReplayLibrary = library

    override fun scenario(id: String): Scenario =
        Scenario.parse(assets.open("replay/scenarios/$id.json").bufferedReader().use { it.readText() })
}

/**
 * The activity models shipped in the APK: live sensing uses v2 (phone in a trouser pocket), replays use v1, because the
 * replay data are UCI HAR waist recordings without v2's thigh angle.
 */
class AssetModels(private val assets: AssetManager) {
    private val v1 by lazy { LogRegModelFile.parse(assets.open("models/$V1.json").bufferedReader().use { it.readText() }) }
    val v2: MotionModelFile by lazy { MotionModelFile.parse(assets.open("models/$V2.json").bufferedReader().use { it.readText() }) }

    fun modelId(realm: Realm): String = if (realm == Realm.LIVE) V2 else V1

    fun pipeline(realm: Realm, settings: RecognitionSettings): SensingPipeline = when (realm) {
        Realm.LIVE -> PocketPipeline(v2, settings)
        Realm.REPLAY -> ClassifierPipeline(LogRegClassifier(v1, ModelVariant.FULL), LogRegClassifier(v1, ModelVariant.ACC_ONLY))
    }

    companion object {
        const val V1 = "activity_v1"
        const val V2 = "activity_v2"
    }
}
