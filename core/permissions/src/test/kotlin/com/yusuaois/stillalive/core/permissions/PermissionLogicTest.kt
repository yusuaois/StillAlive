package com.yusuaois.stillalive.core.permissions

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import org.junit.Test

class PermissionLogicTest {

    private fun facts(
        sdk: Int = 36,
        post: Boolean = false,
        enabled: Boolean = true,
        ar: Boolean = false,
        battery: Boolean = false,
        postPermanent: Boolean = false,
        arPermanent: Boolean = false,
    ) = PermissionFacts(sdk, post, enabled, ar, battery, postPermanent, arPermanent)

    @Test
    fun `API 36 fresh install asks at runtime, sensing depends on activity recognition`() {
        val f = facts()
        val s = PermissionLogic.status(f)
        assertThat(s[Capability.NOTIFICATIONS]).isEqualTo(CapabilityStatus.DENIED)
        assertThat(s[Capability.ACTIVITY_RECOGNITION]).isEqualTo(CapabilityStatus.DENIED)
        assertThat(s[Capability.BACKGROUND_SENSING]).isEqualTo(CapabilityStatus.DENIED)
        assertThat(PermissionLogic.request(Capability.NOTIFICATIONS, f)).isEqualTo(CapabilityRequest.Runtime(PermissionLogic.POST_NOTIFICATIONS))
        assertThat(PermissionLogic.request(Capability.BACKGROUND_SENSING, f)).isEqualTo(CapabilityRequest.Runtime(PermissionLogic.ACTIVITY_RECOGNITION))
        assertThat(PermissionLogic.status(facts(ar = true))[Capability.BACKGROUND_SENSING]).isEqualTo(CapabilityStatus.GRANTED)
    }

    @Test
    fun `permanently denied leads to the settings screen`() {
        val f = facts(postPermanent = true, arPermanent = true)
        assertThat(PermissionLogic.status(Capability.NOTIFICATIONS, f)).isEqualTo(CapabilityStatus.PERMANENTLY_DENIED)
        assertThat(PermissionLogic.request(Capability.NOTIFICATIONS, f)).isEqualTo(CapabilityRequest.Settings(SettingsScreen.APP_NOTIFICATIONS))
        assertThat(PermissionLogic.request(Capability.ACTIVITY_RECOGNITION, f)).isEqualTo(CapabilityRequest.Settings(SettingsScreen.APP_DETAILS))
    }

    @Test
    fun `notifications switched off in the settings need the settings, on every API level`() {
        val api36 = facts(post = true, enabled = false)
        val api30 = facts(sdk = 30, post = true, enabled = false)
        assertThat(PermissionLogic.status(Capability.NOTIFICATIONS, api36)).isEqualTo(CapabilityStatus.PERMANENTLY_DENIED)
        assertThat(PermissionLogic.request(Capability.NOTIFICATIONS, api30)).isEqualTo(CapabilityRequest.Settings(SettingsScreen.APP_NOTIFICATIONS))
        assertThat(PermissionLogic.status(Capability.NOTIFICATIONS, facts(sdk = 30, post = true))).isEqualTo(CapabilityStatus.GRANTED)
    }

    @Test
    fun `older API levels`() {
        val api28 = facts(sdk = 28, post = true)
        assertThat(PermissionLogic.status(Capability.ACTIVITY_RECOGNITION, api28)).isEqualTo(CapabilityStatus.NOT_APPLICABLE)
        assertThat(PermissionLogic.status(Capability.BACKGROUND_SENSING, api28)).isEqualTo(CapabilityStatus.GRANTED)
        assertThat(PermissionLogic.request(Capability.ACTIVITY_RECOGNITION, api28)).isEqualTo(CapabilityRequest.None)
        val api31 = facts(sdk = 31, post = true)
        assertThat(PermissionLogic.status(Capability.ACTIVITY_RECOGNITION, api31)).isEqualTo(CapabilityStatus.DENIED)
        assertThat(PermissionLogic.status(Capability.BACKGROUND_SENSING, api31)).isEqualTo(CapabilityStatus.GRANTED)
    }

    @Test
    fun `optional and reserved capabilities`() {
        assertThat(PermissionLogic.request(Capability.IGNORE_BATTERY_OPTIMIZATIONS, facts())).isEqualTo(CapabilityRequest.Settings(SettingsScreen.BATTERY_OPTIMIZATION))
        assertThat(PermissionLogic.status(Capability.IGNORE_BATTERY_OPTIMIZATIONS, facts(battery = true))).isEqualTo(CapabilityStatus.GRANTED)
        assertThat(PermissionLogic.request(Capability.SEND_ALERTS, facts())).isEqualTo(CapabilityRequest.Runtime(PermissionLogic.SEND_SMS))
        assertThat(PermissionLogic.status(Capability.SEND_ALERTS, facts().copy(sendSmsGranted = true))).isEqualTo(CapabilityStatus.GRANTED)
        assertThat(PermissionLogic.request(Capability.SEND_ALERTS, facts().copy(hasTelephony = false))).isEqualTo(CapabilityRequest.Unavailable)
        assertThat(PermissionLogic.status(Capability.FULL_SCREEN_ALERTS, facts().copy(sdk = 34, fullScreenIntentAllowed = false))).isEqualTo(CapabilityStatus.DENIED)
        assertThat(PermissionLogic.request(Capability.FULL_SCREEN_ALERTS, facts().copy(sdk = 34, fullScreenIntentAllowed = false)))
            .isEqualTo(CapabilityRequest.Settings(SettingsScreen.FULL_SCREEN_INTENT))
        assertThat(PermissionLogic.status(Capability.FULL_SCREEN_ALERTS, facts().copy(sdk = 33, fullScreenIntentAllowed = false))).isEqualTo(CapabilityStatus.GRANTED)
    }

    @Test
    fun `a first dismissal is not a permanent denial, a second denial is`() {
        assertThat(PermissionLogic.isPermanentDenial(granted = false, timesAsked = 1, rationaleBefore = false, rationaleAfter = false)).isFalse()
        assertThat(PermissionLogic.isPermanentDenial(granted = false, timesAsked = 1, rationaleBefore = false, rationaleAfter = true)).isFalse()
        assertThat(PermissionLogic.isPermanentDenial(granted = false, timesAsked = 2, rationaleBefore = true, rationaleAfter = false)).isTrue()
        assertThat(PermissionLogic.isPermanentDenial(granted = false, timesAsked = 3, rationaleBefore = false, rationaleAfter = false)).isTrue()
        assertThat(PermissionLogic.isPermanentDenial(granted = true, timesAsked = 3, rationaleBefore = false, rationaleAfter = false)).isFalse()
    }
}
