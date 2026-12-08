// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import org.junit.Assert.*
import org.junit.Test

class AccessibilityRecoveryPolicyTest {
    private val own = "io.oreach/io.oreach.InputService"
    @Test fun preservesOtherServicesAndRecognizesShortNames() {
        val list = "other.app/.Service:io.oreach/.InputService:another/.Reader"
        assertTrue(AccessibilityServiceList.contains(list, own))
        assertEquals(list, AccessibilityServiceList.update(list, own, true))
        assertEquals("other.app/.Service:another/.Reader", AccessibilityServiceList.update(list, own, false))
    }
    @Test fun rebindUsesFreshListSoConcurrentOtherServiceChangesSurvive() {
        val removed = AccessibilityServiceList.update("first/.Reader:$own", own, false)
        val externallyChanged = "$removed:second/.Magnifier"
        assertEquals("first/.Reader:second/.Magnifier:$own", AccessibilityServiceList.update(externallyChanged, own, true))
    }
    @Test fun healthyServiceDoesNotRestart() {
        assertEquals(AccessibilityRecoveryPolicy.Action.NONE, AccessibilityRecoveryPolicy().next(true, true, 100))
    }
    @Test fun disabledServiceRecoversOnceThenBacksOff() {
        val policy = AccessibilityRecoveryPolicy()
        assertEquals(AccessibilityRecoveryPolicy.Action.ENABLE, policy.next(false, false, 100))
        assertEquals(AccessibilityRecoveryPolicy.Action.NONE, policy.next(false, false, 101))
        assertEquals(AccessibilityRecoveryPolicy.Action.ENABLE, policy.next(false, false, 60100))
    }
    @Test fun apparentlyEnabledButDisconnectedServiceGetsBindingGracePeriod() {
        val policy = AccessibilityRecoveryPolicy()
        assertEquals(AccessibilityRecoveryPolicy.Action.NONE, policy.next(true, false, 0))
        assertEquals(AccessibilityRecoveryPolicy.Action.NONE, policy.next(true, false, 9999))
        assertEquals(AccessibilityRecoveryPolicy.Action.REBIND, policy.next(true, false, 10000))
        assertEquals(AccessibilityRecoveryPolicy.Action.NONE, policy.next(true, false, 10001))
    }
    @Test fun successfulReconnectResetsMissingTimer() {
        val policy = AccessibilityRecoveryPolicy()
        policy.next(true, false, 0)
        policy.next(true, true, 5000)
        assertEquals(AccessibilityRecoveryPolicy.Action.NONE, policy.next(true, false, 10000))
        assertEquals(AccessibilityRecoveryPolicy.Action.REBIND, policy.next(true, false, 20000))
    }
}
