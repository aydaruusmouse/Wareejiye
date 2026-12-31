package com.wareejiye.system.data.merchant

import android.content.Context
import android.provider.Telephony

/**
 * Finds the mymerchant login code in Telesom's SMS, and reads it from the phone's own inbox so the
 * app can log in without anyone typing it. Ported from the worker's reports-app OtpSms.kt.
 *
 * Money SMS (deposits, receipts, payouts) are never taken for a code: they carry "$", SLSH or the
 * exchange wording, and their long reference numbers are not 4–8 digits. The OTP is never stored.
 */
object MerchantOtp {
    private val NUMBER = Regex("""(?<![\d.,/:+$])(\d{4,8})(?![\d,/:]|\.\d)""")
    private val AFTER_CODE_WORD =
        Regex("""(?i)(?:code|key|otp|furaha|sirta|lambarka sirta|verification)\D{0,24}?(\d{4,8})(?!\d)""")
    private val MONEY = Regex("""(?i)\$|slsh|sarift|ayaad u dirtay|ku shub|tixraac""")

    fun extract(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val text = body.replace('\u00A0', ' ')
        if (MONEY.containsMatchIn(text)) return null
        val numbers = NUMBER.findAll(text).map { it.groupValues[1] }.distinct().toList()
        return when {
            numbers.size == 1 -> numbers[0]
            numbers.isEmpty() -> null
            else -> AFTER_CODE_WORD.find(text)?.groupValues?.get(1)
        }
    }

    /** Newest OTP in the inbox received within [sinceMillis] ms, or null. Needs READ_SMS. */
    fun fromInbox(ctx: Context, sinceMillis: Long): String? {
        val cutoff = System.currentTimeMillis() - sinceMillis
        return runCatching {
            ctx.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} >= ?", arrayOf(cutoff.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cur ->
                val bodyCol = cur.getColumnIndex(Telephony.Sms.BODY)
                while (cur.moveToNext()) {
                    extract(cur.getString(bodyCol))?.let { return it }
                }
            }
            null
        }.getOrNull()
    }
}
