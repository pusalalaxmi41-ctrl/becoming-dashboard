package com.becoming.dashboard

import android.app.Application
import com.becoming.dashboard.platform.DnsGuardState
import com.becoming.dashboard.platform.PrivateDnsPolicy
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PrivateDnsPolicyTest {
    @Test @Config(sdk = [34])
    fun ordinaryInstallCannotClaimOrApplyManagement() {
        val policy = PrivateDnsPolicy(RuntimeEnvironment.getApplication())
        assertEquals(DnsGuardState.PERSONAL, policy.status())
        assertEquals(DnsGuardState.PERSONAL, policy.setProtected(true))
        assertEquals(DnsGuardState.PERSONAL, policy.setProtected(false))
    }

    @Test @Config(sdk = [28])
    fun earlierAndroidVersionsDoNotOfferThePolicy() {
        val policy = PrivateDnsPolicy(RuntimeEnvironment.getApplication())
        assertEquals(DnsGuardState.UNSUPPORTED, policy.setProtected(true))
    }
}
