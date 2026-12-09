package app.airpodsconnect.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirPodsParserTest {

    private fun payload(status: Int, pods: Int, chargeAndCase: Int, model: Int = 0x1420) =
        byteArrayOf(
            0x07, 0x19, 0x01,
            (model shr 8).toByte(), model.toByte(),
            status.toByte(), pods.toByte(), chargeAndCase.toByte(),
            0x00, 0x00,
        )

    @Test
    fun parsesBatteryAndModel() {
        // status bit 0x20 set -> not flipped: high nibble = left (80%), low = right (50%), case 100%
        val s = AirPodsParser.parse(payload(0x20, 0x85, 0x0A), -50, "AA:BB", 0)!!
        assertEquals(AirPodsModel.AIRPODS_PRO_2, s.model)
        assertEquals(80, s.left.percent)
        assertEquals(50, s.right.percent)
        assertEquals(100, s.case.percent)
    }

    @Test
    fun flippedSwapsPods() {
        val s = AirPodsParser.parse(payload(0x00, 0x85, 0x0A), -50, "AA:BB", 0)!!
        assertEquals(50, s.left.percent)
        assertEquals(80, s.right.percent)
    }

    @Test
    fun unknownNibbleIsNull() {
        val s = AirPodsParser.parse(payload(0x20, 0xF5, 0x0F), -50, "AA:BB", 0)!!
        assertNull(s.left.percent)
        assertEquals(50, s.right.percent)
        assertNull(s.case.percent)
    }

    @Test
    fun chargingFlags() {
        // flags nibble 0x5 = high pod (0x1) + case (0x4)
        val s = AirPodsParser.parse(payload(0x20, 0x55, 0x55), -50, "AA:BB", 0)!!
        assertTrue(s.left.charging)
        assertFalse(s.right.charging)
        assertTrue(s.case.charging)
    }

    @Test
    fun rejectsOtherAppleMessages() {
        assertNull(AirPodsParser.parse(byteArrayOf(0x10, 0x05, 0, 0, 0, 0, 0, 0, 0, 0), -50, "x", 0))
        assertNull(AirPodsParser.parse(byteArrayOf(0x07, 0x19), -50, "x", 0))
    }

    @Test
    fun lidBit() {
        fun adv(b8: Int) = byteArrayOf(0x07, 0x19, 0x01, 0x27, 0x20, 0x25, 0x54, 0xB1.toByte(), b8.toByte(), 0)
        val open = AirPodsParser.parse(adv(0x52), -40, "x", 0)!!
        assertTrue(open.lidOpen); assertEquals(2, open.lidCounter)
        val closed = AirPodsParser.parse(adv(0x5A), -40, "x", 0)!!
        assertFalse(closed.lidOpen); assertEquals(2, closed.lidCounter)
    }
}
