package com.hage.system.moduleA

object Currency {
    /** When the SMS doesn't say: amounts of 100 or more are Somaliland shillings, smaller ones are dollars. */
    fun guess(amount: Double) = if (amount >= 100) "SLSH" else "USD"
}
