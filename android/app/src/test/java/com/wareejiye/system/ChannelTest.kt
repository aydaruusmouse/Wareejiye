package com.wareejiye.system

import com.wareejiye.system.data.WalletBalance
import com.wareejiye.system.moduleA.Currency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelTest {
    @Test fun channels() {
        assertEquals("SLSH", Currency.ofChannel("222")); assertEquals("USD", Currency.ofChannel("898"))
        assertNull(Currency.ofChannel("eMoney"))
    }

    // A small shilling balance must not be guessed as dollars, nor a big dollar balance as shillings.
    @Test fun balanceCurrencyFromChannel() {
        assertEquals(mapOf("SLSH" to 50.0), WalletBalance.parse("Haraagaagu waa 50", "SLSH"))
        assertEquals(mapOf("USD" to 2500.0), WalletBalance.parse("Hadhaagaagu waa 2,500", "USD"))
    }
}
