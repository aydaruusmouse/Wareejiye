package com.wareejiye.system.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Phone diagnostic log: the last [MAX] events (waits, stalls, send results, errors). Sent with every sync and shown
 * in the portal under Business > Phone logs, so a problem on a customer's phone can be read without the phone.
 * Never holds PINs: callers pass plain status text only.
 */
object DiagLog {
    private const val PREFS = "wareejiye_diag_log"
    private const val MAX = 300
    private const val TAG = "WareejiyeDiag"
    private val lock = Any()
    private val lastOnce = HashMap<String, String>()

    private fun ctx(): Context = com.wareejiye.system.HageApplication.instance
    private fun p() = ctx().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun info(msg: String) = add("info", msg)
    fun warn(msg: String) = add("warn", msg)
    fun error(msg: String, e: Throwable? = null) =
        add("error", if (e == null) msg else "$msg: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(300)}")

    /** Logs [msg] under [key] only when it differs from the last one logged for that key (no repeats every 3 s). */
    fun once(key: String, level: String, msg: String) {
        synchronized(lock) { if (lastOnce[key] == msg) return; lastOnce[key] = msg }
        add(level, msg)
    }

    fun clearOnce(key: String) = synchronized(lock) { lastOnce.remove(key) }

    private fun add(level: String, msg: String) {
        when (level) { "error" -> Log.e(TAG, msg); "warn" -> Log.w(TAG, msg); else -> Log.i(TAG, msg) }
        runCatching {
            synchronized(lock) {
                val arr = runCatching { JSONArray(p().getString("log", "[]")) }.getOrDefault(JSONArray())
                arr.put(JSONObject().put("id", java.util.UUID.randomUUID().toString()).put("at", Instant.now().toString())
                    .put("level", level).put("message", msg.take(1000)))
                val keep = JSONArray().apply { for (i in maxOf(0, arr.length() - MAX) until arr.length()) put(arr.get(i)) }
                p().edit().putString("log", keep.toString()).apply()
            }
        }
    }

    /** All kept entries, for the sync payload. */
    fun all(): JSONArray = synchronized(lock) { runCatching { JSONArray(p().getString("log", "[]")) }.getOrDefault(JSONArray()) }
}
