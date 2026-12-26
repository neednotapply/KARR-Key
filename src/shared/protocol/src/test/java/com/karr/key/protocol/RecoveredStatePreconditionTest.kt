package com.karr.key.protocol

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RecoveredStatePreconditionTest {
    private val precondition = RecoveredStatePrecondition.IGNITION_OFF

    @Test
    fun ignitionOnBlocks() {
        assertNotNull(precondition.blockReason(LiveUnitStatus(ignitionOn = true)))
    }

    @Test
    fun ignitionOffDoesNotBlock() {
        assertNull(precondition.blockReason(LiveUnitStatus(ignitionOn = false)))
    }

    @Test
    fun unknownIgnitionDoesNotBlock() {
        assertNull(precondition.blockReason(null))
        assertNull(precondition.blockReason(LiveUnitStatus()))
    }
}
