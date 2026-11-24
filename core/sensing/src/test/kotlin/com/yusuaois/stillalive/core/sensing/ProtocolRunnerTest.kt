package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.sensing.recording.LabelTimeline
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.recording.PhoneTop
import com.yusuaois.stillalive.core.sensing.recording.PocketSide
import com.yusuaois.stillalive.core.sensing.recording.ProtocolCue
import com.yusuaois.stillalive.core.sensing.recording.ProtocolPhase
import com.yusuaois.stillalive.core.sensing.recording.ProtocolRunner
import com.yusuaois.stillalive.core.sensing.recording.ProtocolStep
import com.yusuaois.stillalive.core.sensing.recording.RecordingLabels
import com.yusuaois.stillalive.core.sensing.recording.RecordingMetadata
import com.yusuaois.stillalive.core.sensing.recording.RecordingMode
import com.yusuaois.stillalive.core.sensing.recording.RecordingProtocol
import com.yusuaois.stillalive.core.sensing.recording.RecordingSidecar
import com.yusuaois.stillalive.core.sensing.recording.ScreenFacing
import com.yusuaois.stillalive.core.sensing.recording.SegmentStatus
import com.yusuaois.stillalive.core.sensing.recording.SidecarDevice
import org.junit.Assert.assertThrows
import org.junit.Test

class ProtocolRunnerTest {

    private fun step(id: String, activity: ActivityClass?, location: PhoneLocation, seconds: Int, prepare: Int = 0, count: Int? = null) =
        ProtocolStep(id, activity, location, seconds, LocalizedText.verbatim(id), prepareSeconds = prepare, countSteps = count)

    private fun protocol(vararg steps: ProtocolStep) = RecordingProtocol(id = "test", name = LocalizedText.verbatim("Test"), steps = steps.toList())

    /** Runs the runner like the Android driver: from deadline to deadline. */
    private fun runToEnd(runner: ProtocolRunner): List<Pair<Long, ProtocolCue>> {
        val cues = ArrayList<Pair<Long, ProtocolCue>>()
        while (true) {
            val deadline = runner.nextDeadline() ?: break
            runner.advance(deadline).forEach { cues += deadline to it }
        }
        return cues
    }

    @Test
    fun `a protocol runs step by step with lead-ins, announcements and labelled segments`() {
        val labels = LabelTimeline()
        val runner = ProtocolRunner(
            protocol(
                step("a", ActivityClass.SITTING, PhoneLocation.POCKET, 60, prepare = 10),
                step("b", ActivityClass.STANDING, PhoneLocation.POCKET, 40),
                step("c", ActivityClass.WALKING, PhoneLocation.DESK, 20, prepare = 5),
                step("d", null, PhoneLocation.POCKET, 20, count = 100),
            ),
            labels,
        )
        assertThat(runner.start(0).single()).isInstanceOf(ProtocolCue.Prepare::class.java)
        val cues = runToEnd(runner)
        assertThat(cues.map { (t, c) -> t to c::class.simpleName }).containsExactly(
            10_000L to "Start",
            60_000L to "Upcoming",
            70_000L to "Start",
            110_000L to "Prepare",
            115_000L to "Start",
            135_000L to "Start",
            155_000L to "Finished",
        ).inOrder()
        assertThat((cues.last().second as ProtocolCue.Finished).completed).isTrue()

        val segments = runner.segments()
        assertThat(segments.map { Triple(it.stepId, it.start, it.end) }).containsExactly(
            Triple("a", 10_000L, 70_000L), Triple("b", 70_000L, 110_000L), Triple("c", 115_000L, 135_000L), Triple("d", 135_000L, 155_000L),
        ).inOrder()
        assertThat(segments.map { it.status }.toSet()).containsExactly(SegmentStatus.COMPLETED)
        assertThat(segments.last().countSteps).isEqualTo(100)

        assertThat(labels.at(5_000)).isEqualTo(RecordingLabels.NONE)
        assertThat(labels.at(30_000)).isEqualTo(RecordingLabels(ActivityClass.SITTING, PhoneLocation.POCKET, 1))
        assertThat(labels.at(112_000)).isEqualTo(RecordingLabels.NONE)
        assertThat(labels.at(120_000)).isEqualTo(RecordingLabels(ActivityClass.WALKING, PhoneLocation.DESK, 3))
        assertThat(labels.at(140_000)).isEqualTo(RecordingLabels(null, PhoneLocation.POCKET, 4))
        assertThat(labels.at(160_000)).isEqualTo(RecordingLabels.NONE)
        assertThat(labels.frameAt(67_000).transition).isTrue()
        assertThat(labels.frameAt(72_980).transition).isTrue()
        assertThat(labels.frameAt(73_000).transition).isFalse()
        assertThat(runner.nextDeadline()).isNull()
    }

    @Test
    fun `pause, redo, skip and stop are recorded in the segments`() {
        val labels = LabelTimeline()
        val runner = ProtocolRunner(
            protocol(
                step("x", ActivityClass.SITTING, PhoneLocation.POCKET, 60),
                step("y", ActivityClass.STANDING, PhoneLocation.POCKET, 60),
                step("z", ActivityClass.WALKING, PhoneLocation.POCKET, 60),
            ),
            labels,
        )
        runner.start(0)
        assertThat(runner.pause(20_000)).containsExactly(ProtocolCue.Paused)
        assertThat(labels.at(25_000)).isEqualTo(RecordingLabels.NONE)
        runner.progress(25_000).let {
            assertThat(it.paused).isTrue()
            assertThat(it.phaseEnd).isNull()
            assertThat(it.remainingMs).isEqualTo(40_000)
        }
        assertThat(runner.nextDeadline()).isNull()
        assertThat(runner.resume(30_000)).containsExactly(ProtocolCue.Resumed)
        assertThat(runner.nextDeadline()).isEqualTo(60_000)
        assertThat(labels.at(31_000).segment).isEqualTo(1)

        runner.redo(40_000)
        runner.skip(50_000)
        assertThat(runner.progress(50_000).let { it.stepIndex to it.phase }).isEqualTo(1 to ProtocolPhase.RUN)
        val stop = runner.stop(80_000)
        assertThat((stop.single() as ProtocolCue.Finished).completed).isFalse()

        assertThat(runner.segments().map { listOf(it.segment, it.stepId, it.start, it.end, it.status, it.pausedMs) }).containsExactly(
            listOf(1, "x", 0L, 40_000L, SegmentStatus.ABORTED, 10_000L),
            listOf(2, "x", 40_000L, 50_000L, SegmentStatus.SKIPPED, 0L),
            listOf(3, "y", 50_000L, 80_000L, SegmentStatus.STOPPED, 0L),
        ).inOrder()
        assertThat(labels.at(81_000)).isEqualTo(RecordingLabels.NONE)
        assertThat(runner.finished).isTrue()
        assertThat(runner.skip(90_000)).isEmpty()
    }

    @Test
    fun `skipping during a lead-in records an empty skipped segment`() {
        val runner = ProtocolRunner(
            protocol(step("stairs", ActivityClass.WALKING_UPSTAIRS, PhoneLocation.POCKET, 60, prepare = 30), step("sit", ActivityClass.SITTING, PhoneLocation.POCKET, 30)),
            LabelTimeline(),
        )
        runner.start(0)
        runner.skip(5_000)
        assertThat(runner.segments().first().let { Triple(it.stepId, it.status, it.end) }).isEqualTo(Triple("stairs", SegmentStatus.SKIPPED, 5_000L))
        assertThat(runner.segments()[1].let { it.stepId to it.start }).isEqualTo("sit" to 5_000L)
    }

    @Test
    fun `the protocols in the app assets are valid`() {
        val protocols = TestAssets.protocolFiles().map { RecordingProtocol.parse(it.readText()) }
        assertThat(protocols.map { it.id }).containsExactly("calibration_short", "desk_scenarios", "pocket_default")
        val default = protocols.first { it.id == "pocket_default" }
        assertThat(default.totalSeconds / 60.0).isWithin(5.0).of(40.0)
        assertThat(default.steps.count { it.countSteps == 100 }).isEqualTo(2)
        assertThat(default.steps.map { it.location }.toSet()).containsExactly(PhoneLocation.POCKET, PhoneLocation.DESK, PhoneLocation.HAND)
        assertThat(default.steps.count { it.id.startsWith("stand_") || it.id.matches(Regex("sit_[0-9]")) }).isEqualTo(12)
        assertThat(default.steps.filter { it.activity == null }.all { it.countSteps != null }).isTrue()
        assertThat(default.steps.filter { it.optional }.map { it.id }).containsExactly("upstairs", "downstairs")
        protocols.flatMap { it.steps }.forEach { assertThat(it.instruction.values.keys).containsAtLeast("en", "de") }

        val desk = protocols.first { it.id == "desk_scenarios" }
        assertThat(desk.totalSeconds / 60.0).isWithin(3.0).of(20.0)
        assertThat(desk.steps.map { it.location }.toSet()).containsExactly(PhoneLocation.DESK)
        assertThat(desk.steps.map { it.conditions["scenario"] }.toSet()).containsExactly("typing", "still", "phone_use", "video", "away")
        assertThat(desk.steps.filter { it.conditions["person"] == "AWAY" }.map { it.activity }.toSet()).containsExactly(ActivityClass.WALKING)
        assertThat(desk.steps.filter { it.conditions["person"] == "PRESENT" }.map { it.activity }.toSet()).containsExactly(ActivityClass.SITTING)
        desk.steps.forEach { assertThat(it.conditions.keys).containsExactly("phonePose", "screen", "deskActivity", "person", "scenario") }
    }

    @Test
    fun `invalid protocols are rejected with a readable message`() {
        val bad = """{"format":"stillalive.protocol/1","id":"p","name":"P","steps":[{"id":"s","activity":"RUNNING","location":"POCKET","seconds":10,"instruction":"x"}]}"""
        assertThrows(IllegalArgumentException::class.java) { RecordingProtocol.parse(bad) }
        val empty = """{"format":"stillalive.protocol/1","id":"p","name":"P","steps":[]}"""
        assertThat(assertThrows(IllegalArgumentException::class.java) { RecordingProtocol.parse(empty) }.message).contains("no steps")
        val short = """{"format":"stillalive.protocol/1","id":"p","name":"P","steps":[{"id":"s","location":"POCKET","seconds":1,"instruction":"x"}]}"""
        assertThat(assertThrows(IllegalArgumentException::class.java) { RecordingProtocol.parse(short) }.message).contains("seconds")
        assertThrows(IllegalArgumentException::class.java) { RecordingMetadata(subject = "Alice") }
        val badCondition = """{"format":"stillalive.protocol/1","id":"p","name":"P","steps":[{"id":"s","location":"DESK","seconds":10,"instruction":"x","conditions":{"screen":"on off"}}]}"""
        assertThat(assertThrows(IllegalArgumentException::class.java) { RecordingProtocol.parse(badCondition) }.message).contains("condition")
    }

    @Test
    fun `the sidecar round-trips metadata, protocol and segments`() {
        val labels = LabelTimeline()
        val p = protocol(
            step("a", ActivityClass.SITTING, PhoneLocation.POCKET, 30),
            step("b", null, PhoneLocation.HAND, 30, count = 100).copy(conditions = mapOf("screen" to "VIDEO", "person" to "AWAY")),
        )
        val runner = ProtocolRunner(p, labels).also { it.start(1_000); runToEnd(it) }
        val metadata = RecordingMetadata("P1", PocketSide.LEFT, ScreenFacing.THIGH, PhoneTop.UP, trousers = "jeans", chair = "office chair", desk = "office desk")
        val sidecar = RecordingSidecar(
            device = SidecarDevice("OnePlus", "PLK110", 37), zone = "Europe/Berlin", startedAt = 0, endedAt = 70_000, rows = 3_500,
            mode = RecordingMode.PROTOCOL, transitionMs = labels.transitionMs, metadata = metadata, protocol = p,
            segments = runner.segments(), labelChanges = RecordingSidecar.changesOf(labels.changes()), protocolCompleted = true,
            screenOffTimeoutMs = 30_000, contextSources = mapOf("proximity_cm" to "tcs3760 Proximity Sensor Wakeup"),
        )
        assertThat(runner.segments()[1].conditions).containsExactly("screen", "VIDEO", "person", "AWAY")
        val text = sidecar.encode()
        assertThat(text).contains("\"format\": \"stillalive.recording/3\"")
        assertThat(text).contains("\"label_transition\"")
        assertThat(RecordingSidecar.decode(text)).isEqualTo(sidecar)
        assertThat(metadata.orientation).isEqualTo("THIGH_UP")
    }
}
