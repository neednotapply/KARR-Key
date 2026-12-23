package com.karr.key.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ViolationInhibitTest {

    @Test
    fun driverDoorBitIsModelDependentPerRecoveredEvidence() {
        // GetInhibit / UpdateInhibit: QT6 CAN uses bit 4, every other model bit 1.
        assertEquals(4, ViolationInhibit.bit(ViolationInhibitInput.DRIVER_DOOR, KarrUnitModel.QT6_CAN))
        assertEquals(1, ViolationInhibit.bit(ViolationInhibitInput.DRIVER_DOOR, KarrUnitModel.DR1_CAN))
        assertEquals(1, ViolationInhibit.bit(ViolationInhibitInput.DRIVER_DOOR, KarrUnitModel.QT6_RED))
        assertEquals(1, ViolationInhibit.bit(ViolationInhibitInput.DRIVER_DOOR, null))
    }

    @Test
    fun fixedBitsMatchRecoveredMask() {
        val model = KarrUnitModel.DR1_CAN
        assertEquals(0, ViolationInhibit.bit(ViolationInhibitInput.SHOCK, model))
        assertEquals(2, ViolationInhibit.bit(ViolationInhibitInput.HOOD, model))
        assertEquals(3, ViolationInhibit.bit(ViolationInhibitInput.TRUNK, model))
        assertEquals(5, ViolationInhibit.bit(ViolationInhibitInput.FRONT_PASSENGER_DOOR, model))
        assertEquals(6, ViolationInhibit.bit(ViolationInhibitInput.REAR_DRIVER_DOOR, model))
        assertEquals(7, ViolationInhibit.bit(ViolationInhibitInput.REAR_PASSENGER_DOOR, model))
        assertEquals(8, ViolationInhibit.bit(ViolationInhibitInput.TILT, model))
    }

    @Test
    fun payloadIsTwoByteLittleEndianMatchingTheCaller() {
        // Tilt only -> bit 8 -> mask 0x0100 -> LE bytes [0x00, 0x01].
        assertEquals(
            listOf(0x00, 0x01),
            ViolationInhibit.payloadOf(setOf(ViolationInhibitInput.TILT), KarrUnitModel.DR1_CAN),
        )
        // Shock only -> bit 0 -> mask 0x0001 -> [0x01, 0x00].
        assertEquals(
            listOf(0x01, 0x00),
            ViolationInhibit.payloadOf(setOf(ViolationInhibitInput.SHOCK), KarrUnitModel.DR1_CAN),
        )
        assertEquals(
            listOf(0x00, 0x00),
            ViolationInhibit.payloadOf(emptySet(), KarrUnitModel.DR1_CAN),
        )
        assertEquals(ViolationInhibit.MASK_BYTES, ViolationInhibit.payloadOf(emptySet(), null).size)
    }

    @Test
    fun driverDoorPayloadDiffersByModel() {
        // QT6 CAN: driver door bit 4 -> mask 0x0010 -> [0x10, 0x00].
        assertEquals(
            listOf(0x10, 0x00),
            ViolationInhibit.payloadOf(setOf(ViolationInhibitInput.DRIVER_DOOR), KarrUnitModel.QT6_CAN),
        )
        // DR1: driver door bit 1 -> mask 0x0002 -> [0x02, 0x00].
        assertEquals(
            listOf(0x02, 0x00),
            ViolationInhibit.payloadOf(setOf(ViolationInhibitInput.DRIVER_DOOR), KarrUnitModel.DR1_CAN),
        )
    }

    @Test
    fun parseMatchesTheCapturedDecoderValue() {
        // 0x1100 on DR1: tilt (bit 8) inhibited; bit 12 is unmapped. Mirrors the decoder test.
        val mask = 0x1100
        assertEquals(
            setOf(ViolationInhibitInput.TILT),
            ViolationInhibit.parse(mask, KarrUnitModel.DR1_CAN),
        )
        assertEquals(0x1000, ViolationInhibit.unmappedBits(mask, KarrUnitModel.DR1_CAN))
    }

    @Test
    fun driverDoorLabelReflectsModel() {
        assertEquals("Driver door", ViolationInhibitInput.DRIVER_DOOR.label(KarrUnitModel.QT6_CAN))
        assertEquals("Door input", ViolationInhibitInput.DRIVER_DOOR.label(KarrUnitModel.DR1_CAN))
        assertEquals("Tilt sensor", ViolationInhibitInput.TILT.label(KarrUnitModel.DR1_CAN))
    }

    @Test
    fun everyInputRoundTripsWithNoUnmappedBitsForEachModel() {
        KarrUnitModel.known.forEach { model ->
            val all = ViolationInhibitInput.entries.toSet()
            val mask = ViolationInhibit.maskOf(all, model)
            assertEquals("every input parses back on $model", all, ViolationInhibit.parse(mask, model))
            assertEquals("no unmapped bits on $model", 0, ViolationInhibit.unmappedBits(mask, model))
        }
    }
}
