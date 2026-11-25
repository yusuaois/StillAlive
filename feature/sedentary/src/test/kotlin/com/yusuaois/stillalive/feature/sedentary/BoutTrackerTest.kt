package com.yusuaois.stillalive.feature.sedentary

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.Posture
import org.junit.Test

class BoutTrackerTest {
    private val s = 1_000L

    @Test
    fun `a bout starts after 60 s of sitting, dated to the start of sitting`() {
        val t = BoutTracker(SedentaryConfig())
        assertThat(t.onPosture(Posture.SEDENTARY, 0)).isEmpty()
        assertThat(t.nextDeadline()).isEqualTo(60 * s)
        assertThat(t.advance(59 * s)).isEmpty()
        assertThat(t.advance(60 * s)).containsExactly(BoutEvent.Started(0))
        assertThat(t.currentBoutStart).isEqualTo(0)
    }

    @Test
    fun `sitting interrupted before 60 s does not start a bout`() {
        val t = BoutTracker(SedentaryConfig())
        t.onPosture(Posture.SEDENTARY, 0)
        assertThat(t.onPosture(Posture.STANDING, 50 * s)).isEmpty()
        assertThat(t.onPosture(Posture.SEDENTARY, 70 * s)).isEmpty()
        assertThat(t.advance(129 * s)).isEmpty()
        assertThat(t.advance(130 * s)).containsExactly(BoutEvent.Started(70 * s))
    }

    @Test
    fun `a break needs 60 s of standing or moving and is dated to its start`() {
        val t = BoutTracker(SedentaryConfig())
        t.onPosture(Posture.SEDENTARY, 0)
        t.advance(60 * s)
        assertThat(t.onPosture(Posture.STANDING, 600 * s)).isEmpty()
        assertThat(t.onPosture(Posture.SEDENTARY, 630 * s)).isEmpty()
        t.onPosture(Posture.ACTIVE, 900 * s)
        assertThat(t.advance(1_000 * s)).containsExactly(BoutEvent.Ended(0, 900 * s, isBreak = true))
        assertThat(t.currentBoutStart).isNull()
    }

    @Test
    fun `missed deadlines are applied in order when the next change arrives late`() {
        val t = BoutTracker(SedentaryConfig())
        t.onPosture(Posture.SEDENTARY, 0)
        val events = t.onPosture(Posture.ACTIVE, 2_000 * s)
        assertThat(events).containsExactly(BoutEvent.Started(0))
        assertThat(t.advance(2_060 * s)).containsExactly(BoutEvent.Ended(0, 2_000 * s, isBreak = true))
    }

    @Test
    fun `unknown is tolerated up to the limit, a break that already began is not cancelled by it`() {
        val t = BoutTracker(SedentaryConfig())
        t.onPosture(Posture.SEDENTARY, 0)
        t.advance(60 * s)
        t.onPosture(Posture.UNKNOWN, 100 * s)
        assertThat(t.advance(219 * s)).isEmpty()
        t.onPosture(Posture.SEDENTARY, 219 * s)
        t.onPosture(Posture.STANDING, 300 * s)
        t.onPosture(Posture.UNKNOWN, 330 * s)
        assertThat(t.advance(360 * s)).containsExactly(BoutEvent.Ended(0, 300 * s, isBreak = true))
    }

    @Test
    fun `no data for longer than the tolerance ends the bout without a break`() {
        val t = BoutTracker(SedentaryConfig())
        t.onPosture(Posture.SEDENTARY, 0)
        t.advance(60 * s)
        t.onPosture(null, 500 * s)
        assertThat(t.advance(620 * s)).containsExactly(BoutEvent.Ended(0, 500 * s, isBreak = false))
    }
}
