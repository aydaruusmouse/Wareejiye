package com.wareejiye.system.moduleA

object Currency {
    /** The channel decides the currency: 222 = Shilling (SLSH), 898 = Dollar (USD). Null for any other sender. */
    fun ofChannel(sender: String): String? = when (sender.filter { it.isDigit() }) {
        "222" -> "SLSH"
        "898" -> "USD"
        else -> null
    }

    /** When the SMS doesn't say: amounts of 100 or more are Somaliland shillings, smaller ones are dollars. */
    fun guess(amount: Double) = if (amount >= 100) "SLSH" else "USD"
}
