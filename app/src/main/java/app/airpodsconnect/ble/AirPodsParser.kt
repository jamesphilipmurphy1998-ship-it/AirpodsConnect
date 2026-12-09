package app.airpodsconnect.ble

/** Battery reading for one component (left pod, right pod or case). */
data class PodBattery(val percent: Int?, val charging: Boolean)

enum class AirPodsModel(val id: Int, val label: String) {
    AIRPODS_1(0x0220, "AirPods (1st gen)"),
    AIRPODS_2(0x0F20, "AirPods (2nd gen)"),
    AIRPODS_3(0x1320, "AirPods (3rd gen)"),
    AIRPODS_4(0x1920, "AirPods 4"),
    AIRPODS_4_ANC(0x1B20, "AirPods 4 (ANC)"),
    AIRPODS_PRO(0x0E20, "AirPods Pro"),
    AIRPODS_PRO_2(0x1420, "AirPods Pro 2"),
    AIRPODS_PRO_2_USBC(0x2420, "AirPods Pro 2 (USB-C)"),
    AIRPODS_PRO_3(0x2720, "AirPods Pro 3"),
    AIRPODS_MAX(0x0A20, "AirPods Max"),
    AIRPODS_MAX_USBC(0x1F20, "AirPods Max (USB-C)"),
    UNKNOWN(-1, "AirPods");

    /** Rough family used to match an advert against a paired device's name. */
    val family: String?
        get() = when (this) {
            UNKNOWN -> null
            AIRPODS_MAX, AIRPODS_MAX_USBC -> "max"
            AIRPODS_PRO, AIRPODS_PRO_2, AIRPODS_PRO_2_USBC, AIRPODS_PRO_3 -> "pro"
            else -> "base"
        }

    companion object {
        fun fromId(id: Int): AirPodsModel = entries.firstOrNull { it.id == id } ?: UNKNOWN
    }
}

data class AirPodsState(
    val address: String,
    val model: AirPodsModel,
    val left: PodBattery,
    val right: PodBattery,
    val case: PodBattery,
    val rssi: Int,
    val seenAtMillis: Long,
    val raw: String = "",
    /** Lid bit from the advert: byte 8, 0x08 set = closed. */
    val lidOpen: Boolean = true,
    /** Low 3 bits of byte 8 increment each time the lid is opened. */
    val lidCounter: Int = 0,
)

/**
 * Decodes Apple's "proximity pairing" BLE advertisement (manufacturer id 0x004C, type 0x07)
 * that AirPods broadcast when the case lid is open or the buds are in use.
 *
 * The format is undocumented by Apple; this follows the community-reverse-engineered layout
 * (OpenPods / LibrePods). Left/right assignment is best effort.
 */
object AirPodsParser {
    const val APPLE_COMPANY_ID = 0x004C
    private const val PROXIMITY_TYPE = 0x07
    private const val MIN_LENGTH = 9

    /** [data] is the manufacturer payload *without* the 2-byte company id. */
    fun parse(data: ByteArray, rssi: Int, address: String, nowMillis: Long): AirPodsState? {
        if (data.size < MIN_LENGTH) return null
        if (data[0].u() != PROXIMITY_TYPE) return null

        val model = AirPodsModel.fromId((data[3].u() shl 8) or data[4].u())
        val status = data[5].u()
        val pods = data[6].u()
        val chargeAndCase = data[7].u()

        // When bit 0x20 of the status byte is clear the advertised pod order is swapped.
        val flipped = (status and 0x20) == 0
        val highPct = battery(pods shr 4)
        val lowPct = battery(pods and 0x0F)
        val chargeFlags = chargeAndCase shr 4
        val highCharging = chargeFlags and 0x01 != 0
        val lowCharging = chargeFlags and 0x02 != 0

        val high = PodBattery(highPct, highCharging)
        val low = PodBattery(lowPct, lowCharging)
        val case = PodBattery(battery(chargeAndCase and 0x0F), chargeFlags and 0x04 != 0)

        return AirPodsState(
            address = address,
            model = model,
            left = if (flipped) low else high,
            right = if (flipped) high else low,
            case = case,
            rssi = rssi,
            seenAtMillis = nowMillis,
            raw = data.joinToString("") { "%02x".format(it) },
            lidOpen = (data[8].u() and 0x08) == 0,
            lidCounter = data[8].u() and 0x07,
        )
    }

    /** Nibble 0..10 = 0..100 %, 0xF = unknown / not present. */
    private fun battery(nibble: Int): Int? = if (nibble in 0..10) nibble * 10 else null

    private fun Byte.u(): Int = toInt() and 0xFF
}
