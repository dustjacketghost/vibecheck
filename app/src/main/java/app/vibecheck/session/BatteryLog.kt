package app.vibecheck.session

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import app.vibecheck.data.DebugLog

/** Notes the battery when a session starts and ends, so the debug log shows what a session used. */
class BatteryLog(context: Context) {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val startedAt = SystemClock.elapsedRealtime()
    private val percentAtStart = percent()
    private val chargeAtStart = chargeMah()
    private val chargingAtStart = battery.isCharging

    init {
        DebugLog.i("Battery at the start: ${describe(percentAtStart, chargeAtStart, chargingAtStart)}")
    }

    /** [voice] says how much voice commands listened, or that they were off. */
    fun ended(voice: String) {
        val minutes = (SystemClock.elapsedRealtime() - startedAt) / 60_000
        val charge = chargeMah()
        DebugLog.i("Battery at the end: ${describe(percent(), charge, battery.isCharging)}, after $minutes min. $voice")
        if (chargingAtStart || battery.isCharging) {
            DebugLog.i("The phone was charging, so this session doesn't show what it used")
        } else if (charge != null && chargeAtStart != null && minutes > 0) {
            val used = chargeAtStart - charge
            DebugLog.i("Battery used by the whole phone: $used mAh, about ${used * 60 / minutes} mAh an hour")
        }
    }

    private fun describe(percent: Int, charge: Long?, charging: Boolean) =
        "$percent%" + (charge?.let { " ($it mAh)" } ?: "") + if (charging) ", charging" else ""

    private fun percent() = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    /** What's left in the battery, or null on phones that don't say. */
    private fun chargeMah(): Long? =
        battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 }?.div(1000)
}
