package com.wareejiye.system.data

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Heartbeat of the monitor loop. The loop calls [beat] at each step; the watchdog in HageMonitorService restarts
 * the loop when no beat has come for too long (a frozen loop stops all sending AND stops new SMS becoming orders,
 * and the ON/OFF switch alone could not unfreeze it). Each restart is kept in [events] with the step it froze on.
 */
object LoopHealth {
    @Volatile var step: String = "starting"; private set
    @Volatile private var lastBeat = SystemClock.elapsedRealtime()

    fun beat(s: String) { step = s; lastBeat = SystemClock.elapsedRealtime() }
    fun silentMs(): Long = SystemClock.elapsedRealtime() - lastBeat

    private const val PREFS = "wareejiye_loop_health"

    /** Records a watchdog restart (last 20 kept) so the frozen step can be read back later. */
    fun record(ctx: Context, what: String) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(p.getString("events", "[]")) }.getOrDefault(JSONArray())
        arr.put(JSONObject().put("at", Instant.now().toString()).put("event", what))
        val keep = JSONArray().apply { for (i in maxOf(0, arr.length() - 20) until arr.length()) put(arr.get(i)) }
        p.edit().putString("events", keep.toString()).apply()
        DiagLog.error(what)
    }

    fun events(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("events", "[]").orEmpty()
}
