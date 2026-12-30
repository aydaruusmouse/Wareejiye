package com.wareejiye.system.data

/**
 * Decides what a sync uploads: only rows that are new or changed since the server last confirmed them, in small batches.
 * (Uploading everything in one request timed out on businesses with thousands of customers and orders.)
 */
object SyncPlan {
    const val BATCH = 150

    /** [key] = "section:id"; [json] = the row as it is sent. */
    class Row(val key: String, val json: String) { val hash: Int = json.hashCode() }

    fun pending(rows: List<Row>, confirmed: Map<String, *>, size: Int = BATCH): List<List<Row>> =
        rows.filter { confirmed[it.key] != it.hash }.chunked(size)

    /** Confirmed keys whose row is no longer on the phone. */
    fun stale(rows: List<Row>, confirmed: Set<String>): Set<String> = confirmed - rows.mapTo(HashSet()) { it.key }
}
