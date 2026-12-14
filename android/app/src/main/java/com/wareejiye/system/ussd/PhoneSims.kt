package com.wareejiye.system.ussd

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.SubscriptionManager

/** A SIM card currently inserted in this phone. */
data class PhoneSim(val slot: Int, val subscriptionId: Int, val carrier: String, val number: String) {
    /** Dropdown label, e.g. "SIM 1 · Somtel · 659227275". */
    val label: String
        get() = listOf("SIM ${slot + 1}", carrier, number).filter { it.isNotBlank() }.joinToString(" · ")
}

object PhoneSims {
    /** Active SIMs in slot order; empty if READ_PHONE_STATE is not granted. */
    @SuppressLint("MissingPermission")
    fun list(context: Context): List<PhoneSim> = try {
        val sm = context.getSystemService(SubscriptionManager::class.java)
        sm?.activeSubscriptionInfoList.orEmpty()
            .sortedBy { it.simSlotIndex }
            .map { info ->
                val number = runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= 33) sm.getPhoneNumber(info.subscriptionId) else info.number
                }.getOrNull().orEmpty()
                PhoneSim(
                    slot = info.simSlotIndex,
                    subscriptionId = info.subscriptionId,
                    carrier = info.carrierName?.toString().orEmpty(),
                    number = number.takeLast(9)
                )
            }
    } catch (_: SecurityException) {
        emptyList()
    }

    fun byLabel(context: Context, label: String): PhoneSim? = list(context).firstOrNull { it.label == label }

    fun bySubscription(context: Context, subId: Int): PhoneSim? = list(context).firstOrNull { it.subscriptionId == subId }
}
