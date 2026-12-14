package com.wareejiye.system

import com.wareejiye.system.data.WalletBalance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletBalanceTest {
    @Test fun dollarBalanceAfterReceive() {
        val b = WalletBalance.parse("Tix: 1631, Waxaad \$10 ka heshay ALI (634411977), Hadhaagaagu waa \$125.50")
        assertEquals(mapOf("USD" to 125.50), b)   // never the $10 received
    }

    @Test fun shillingBalanceAfterSend() {
        val b = WalletBalance.parse("[-ZAAD-] SLSH115,000 ayaad u dirtay ALI (634411977). Haraagaagu waa SLSH1,250,000")
        assertEquals(mapOf("SLSH" to 1250000.0), b)
    }

    @Test fun bothOnOneScreen() {
        val b = WalletBalance.parse("Hadhaagaaga USD: \$40.25\nHadhaagaaga SLSH: SLSH 3,400,000")
        assertEquals(40.25, b["USD"]!!, 0.0); assertEquals(3400000.0, b["SLSH"]!!, 0.0)
    }

    @Test fun englishBalance() = assertEquals(mapOf("USD" to 12.0), WalletBalance.parse("Sent \$5 to 634. Your balance is \$12.00"))

    @Test fun noBalanceWord() = assertTrue(WalletBalance.parse("Waxaad \$10 ka heshay ALI (634411977)").isEmpty())
}
