package com.yusuaois.stillalive.core.sensing.replay

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** `index.json` of the replay assets. */
@Serializable
data class ReplayIndex(
    val format: String,
    val sampleRateHz: Int,
    val encoding: String,
    val file: String,
    val frames: Int,
    val channels: List<ReplayChannel>,
    val segments: List<ReplaySegment>,
)

@Serializable
data class ReplayChannel(val name: String, val unit: String, val scale: Double)

@Serializable
data class ReplaySegment(
    val id: Int,
    val subject: Int,
    val activity: ActivityClass,
    val offset: Int,
    val length: Int,
    val firstWindow: Int,
    val windows: Int,
)

/**
 * The stitched UCI HAR test split in memory: 6 int16 channels per frame (≈ 2.5 MB), dequantized on access.
 * Read-only after loading, so it can be shared between replay runs.
 */
class ReplayLibrary(val index: ReplayIndex, private val samples: ShortArray) {

    private val scales = FloatArray(CHANNELS) { index.channels[it].scale.toFloat() }

    init {
        require(index.format == FORMAT) { "Unsupported replay format ${index.format}" }
        require(index.sampleRateHz == 50 && index.channels.map { it.name } == CHANNEL_NAMES) { "Unexpected replay layout" }
        require(samples.size == index.frames * CHANNELS) { "samples.bin holds ${samples.size / CHANNELS} frames, index says ${index.frames}" }
    }

    val subjects: List<Int> = index.segments.map { it.subject }.distinct().sorted()

    fun segments(subject: Int, activity: ActivityClass): List<ReplaySegment> =
        index.segments.filter { it.subject == subject && it.activity == activity }

    /** Physical values of one frame: acc x, y, z (m/s²) into [acc], gyro x, y, z (rad/s) into [gyro]. */
    fun read(frame: Int, acc: FloatArray, accOffset: Int, gyro: FloatArray, gyroOffset: Int) {
        val base = frame * CHANNELS
        for (axis in 0..2) {
            acc[accOffset + axis] = samples[base + axis] * scales[axis]
            gyro[gyroOffset + axis] = samples[base + 3 + axis] * scales[3 + axis]
        }
    }

    companion object {
        const val FORMAT = "stillalive.replay/1"
        const val CHANNELS = 6
        val CHANNEL_NAMES = listOf("acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z")
        private val json = Json { ignoreUnknownKeys = true }

        fun load(indexJson: String, samples: InputStream): ReplayLibrary {
            val index = json.decodeFromString(ReplayIndex.serializer(), indexJson)
            val bytes = samples.readBytes()
            val shorts = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            return ReplayLibrary(index, shorts)
        }
    }
}
