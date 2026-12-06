package de.olidoh.akkuextend.charge

/**
 * Kernel-Schalter, über die sich das Laden abschalten lässt. Welche es gibt, hängt vom Gerät ab.
 *
 * SWITCH: Schreiben von [chargeOff] stoppt das Laden, [chargeOn] erlaubt es wieder.
 * LIMIT: Der Kernel begrenzt selbst; in [path] kommt das Limit, in [startPath] der Wert zum Weiterladen.
 */
data class ChargeNode(
    val id: String,
    val label: String,
    val path: String,
    val chargeOn: String,
    val chargeOff: String,
    val kind: Kind = Kind.SWITCH,
    val startPath: String? = null,
    val startDefault: String = "0",
) {
    enum class Kind { SWITCH, LIMIT }
}

object ChargeNodes {
    private const val PS = "/sys/class/power_supply/battery"

    /** In der Reihenfolge, in der sie bevorzugt werden. */
    val all = listOf(
        ChargeNode("google_stop_level", "Google Pixel: Ladegrenze", "/sys/devices/platform/google,charger/charge_stop_level",
            chargeOn = "100", chargeOff = "", kind = ChargeNode.Kind.LIMIT,
            startPath = "/sys/devices/platform/google,charger/charge_start_level"),
        ChargeNode("input_suspend", "Eingang trennen (input_suspend)", "$PS/input_suspend", "0", "1"),
        ChargeNode("charging_enabled", "charging_enabled", "$PS/charging_enabled", "1", "0"),
        ChargeNode("battery_charging_enabled", "battery_charging_enabled", "$PS/battery_charging_enabled", "1", "0"),
        ChargeNode("samsung_slate", "Samsung (batt_slate_mode)", "$PS/batt_slate_mode", "0", "1"),
        ChargeNode("samsung_store", "Samsung (store_mode)", "$PS/store_mode", "0", "1"),
        ChargeNode("oneplus", "OnePlus (op_disable_charge)", "$PS/op_disable_charge", "0", "1"),
        ChargeNode("motorola", "Motorola (mmi_charging_enable)", "$PS/mmi_charging_enable", "1", "0"),
        ChargeNode("charge_disable", "charge_disable", "$PS/charge_disable", "0", "1"),
        ChargeNode("stop_charging_enable", "stop_charging_enable", "$PS/stop_charging_enable", "0", "1"),
        ChargeNode("huawei", "Huawei (enable_charger)", "/sys/class/hw_power/charger/charge_data/enable_charger", "1", "0"),
        ChargeNode("mediatek", "MediaTek (mtk_battery_cmd)", "/proc/mtk_battery_cmd/current_cmd", "0 0", "0 1"),
        ChargeNode("end_threshold", "Ladegrenze (charge_control_end_threshold)", "$PS/charge_control_end_threshold",
            chargeOn = "100", chargeOff = "", kind = ChargeNode.Kind.LIMIT,
            startPath = "$PS/charge_control_start_threshold"),
    )

    fun byId(id: String?): ChargeNode? = all.firstOrNull { it.id == id }
}
