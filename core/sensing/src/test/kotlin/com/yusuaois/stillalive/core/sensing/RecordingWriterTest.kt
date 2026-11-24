package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.sensing.recording.ContextSignal
import com.yusuaois.stillalive.core.sensing.recording.ContextTimeline
import com.yusuaois.stillalive.core.sensing.recording.ContextValues
import com.yusuaois.stillalive.core.sensing.recording.FrameHoldback
import com.yusuaois.stillalive.core.sensing.recording.FrameLabels
import com.yusuaois.stillalive.core.sensing.recording.ScreenState
import com.yusuaois.stillalive.core.sensing.recording.LabelTimeline
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.recording.RecordingLabels
import com.yusuaois.stillalive.core.sensing.recording.RecordingWriter
import org.junit.Test

class RecordingWriterTest {

    @Test
    fun `rows follow the recording format read by ml recording py`() {
        val out = StringBuilder()
        val writer = RecordingWriter(out)
        writer.writeHeader()
        val frames = MotionFrames(1795248000000, 2, floatArrayOf(0.1234f, 9.712f, 0.421f, 0f, 9.8f, -0.00001f), floatArrayOf(0.0012f, -0.0021f, 0.00005f, 0f, 0f, 0f))
        writer.write(frames, stepCounter = 10234, screenOn = true, activity = ActivityClass.SITTING, location = PhoneLocation.POCKET)
        writer.write(MotionFrames(1795248000040, 1, floatArrayOf(0f, 9.8f, 0f), null), null, false, null, null)
        val lines = out.lines().filter { it.isNotEmpty() }
        assertThat(lines[0]).isEqualTo(
            "timestamp,acc_x,acc_y,acc_z,gyro_x,gyro_y,gyro_z,step_counter,screen_on,label_activity,label_phone_location,label_transition,segment," +
                "screen_unlocked,screen_on_ms,charging,media_active,proximity_cm,light_lux,vendor_pocket,hw_stationary",
        )
        assertThat(lines[1]).isEqualTo("1795248000000,0.1234,9.7120,0.4210,0.00120,-0.00210,0.00005,10234,1,SITTING,POCKET,0,,,,,,,,,")
        assertThat(lines[2]).isEqualTo("1795248000020,0.0000,9.8000,0.0000,0.00000,0.00000,0.00000,10234,1,SITTING,POCKET,0,,,,,,,,,")
        assertThat(lines[3]).isEqualTo("1795248000040,0.0000,9.8000,0.0000,,,,,0,,,0,,,,,,,,,")
        assertThat(writer.rows).isEqualTo(3)
    }

    @Test
    fun `a label change applies from its timestamp on, also to frames that arrive later`() {
        val labels = LabelTimeline(transitionMs = 0)
        labels.set(1_000, RecordingLabels(ActivityClass.SITTING, PhoneLocation.POCKET))
        labels.set(1_050, RecordingLabels(ActivityClass.STANDING, PhoneLocation.POCKET))
        val out = StringBuilder()
        RecordingWriter(out).write(MotionFrames(1_000, 5, FloatArray(15), null), null, true, labels::frameAt)
        val activities = out.lines().filter { it.isNotEmpty() }.map { it.split(',')[9] }
        assertThat(activities).containsExactly("SITTING", "SITTING", "SITTING", "STANDING", "STANDING").inOrder()
        assertThat(labels.at(999)).isEqualTo(RecordingLabels.NONE)
        assertThat(labels.current().activity).isEqualTo(ActivityClass.STANDING)
    }

    @Test
    fun `frames within 3 s before and after every label change are marked transition`() {
        val labels = LabelTimeline()
        labels.set(10_000, RecordingLabels(ActivityClass.SITTING, PhoneLocation.POCKET, segment = 1))
        labels.set(70_000, RecordingLabels(ActivityClass.STANDING, PhoneLocation.POCKET, segment = 2))
        labels.set(70_000, RecordingLabels(ActivityClass.STANDING, PhoneLocation.POCKET, segment = 2))
        assertThat(labels.changes()).hasSize(2)
        assertThat(labels.frameAt(6_999).transition).isFalse()
        assertThat(labels.frameAt(7_000).transition).isTrue()
        assertThat(labels.frameAt(12_980).transition).isTrue()
        assertThat(labels.frameAt(13_000).transition).isFalse()
        assertThat(labels.frameAt(40_000).labels.segment).isEqualTo(1)
        assertThat(labels.frameAt(66_999).transition).isFalse()
        assertThat(labels.frameAt(67_000).transition).isTrue()
        assertThat(labels.frameAt(72_999).let { it.transition && it.labels.activity == ActivityClass.STANDING }).isTrue()
    }

    @Test
    fun `context signals are written per frame, screen-on time counts from the moment the screen went on`() {
        val context = ContextTimeline()
        context.setScreen(0, ScreenState.OFF)
        context.set(ContextSignal.CHARGING, 0, false)
        context.set(ContextSignal.PROXIMITY, 0, 5.0f)
        context.setScreen(1_000, ScreenState.ON)
        context.setScreen(1_500, ScreenState.UNLOCKED)
        context.set(ContextSignal.MEDIA, 1_520, true)
        context.set(ContextSignal.LIGHT, 1_540, 123.4f)
        val out = StringBuilder()
        RecordingWriter(out).write(MotionFrames(1_500, 3, FloatArray(9), null), null, true, { FrameLabels(RecordingLabels.NONE, false) }, context::valuesAt)
        val rows = out.lines().filter { it.isNotEmpty() }.map { it.split(',').drop(13) }
        assertThat(rows[0]).containsExactly("1", "500", "0", "", "5.0", "", "", "").inOrder()
        assertThat(rows[1]).containsExactly("1", "520", "0", "1", "5.0", "", "", "").inOrder()
        assertThat(rows[2]).containsExactly("1", "540", "0", "1", "5.0", "123.4", "", "").inOrder()
        context.setScreen(2_000, ScreenState.OFF)
        assertThat(context.valuesAt(2_100).let { it.screenOnMs to it.screenUnlocked }).isEqualTo(0L to false)
        context.setScreen(3_000, ScreenState.ON)
        assertThat(context.valuesAt(3_250).screenOnMs).isEqualTo(250)
        context.prune(2_500)
        assertThat(context.valuesAt(2_600).charging).isFalse()
        assertThat(context.valuesAt(2_600).screenOnMs).isEqualTo(0)
        assertThat(ContextTimeline().valuesAt(0)).isEqualTo(ContextValues.UNKNOWN)
    }

    @Test
    fun `the holdback keeps frames until a manual change can no longer reach them`() {
        val holdback = FrameHoldback(holdMs = 4_000)
        fun batch(t0: Long) = FrameHoldback.Pending(MotionFrames(t0, 25, FloatArray(75), null), null, true)
        assertThat(holdback.push(batch(0), now = 600)).isEmpty()
        assertThat(holdback.push(batch(500), now = 4_400)).isEmpty()
        assertThat(holdback.push(batch(1_000), now = 4_600).map { it.frames.t0 }).containsExactly(0L)
        assertThat(holdback.push(batch(1_500), now = 10_000).map { it.frames.t0 }).containsExactly(500L, 1_000L, 1_500L).inOrder()
        assertThat(holdback.push(batch(2_000), now = 5_000)).isEmpty()
        assertThat(holdback.drain().map { it.frames.t0 }).containsExactly(2_000L)
    }
}
