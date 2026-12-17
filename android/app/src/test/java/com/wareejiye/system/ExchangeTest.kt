package com.wareejiye.system

import com.wareejiye.system.data.Exchange
import com.wareejiye.system.moduleA.SmsPaymentParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExchangeTest {
    private val rates = listOf(
        Exchange.Rate("USD", 1.0, 49.99, 11500.0),
        Exchange.Rate("USD", 50.0, 0.0, 11600.0),
        Exchange.Rate("SLSH", 10000.0, 0.0, 12000.0),
    )

    @Test fun tenDollarsAt11500() {
        val q = Exchange.quote(rates, "USD", 10.0)!!
        assertEquals(115000.0, q.amount, 0.0); assertEquals("SLSH", q.currency); assertEquals(11500.0, q.rate, 0.0)
    }

    @Test fun higherTierUsesItsRate() = assertEquals(580000.0, Exchange.quote(rates, "USD", 50.0)!!.amount, 0.0)

    @Test fun centsRoundDownToWholeShilling() = assertEquals(28750.0, Exchange.quote(rates, "USD", 2.5)!!.amount, 0.0)

    @Test fun shillingsPayDollarsRoundedDownToCents() {
        val q = Exchange.quote(rates, "SLSH", 125000.0)!!
        assertEquals(10.41, q.amount, 0.0001); assertEquals("USD", q.currency)
    }

    @Test fun noRateNoPayout() {
        assertNull(Exchange.quote(rates, "USD", 0.5))
        assertNull(Exchange.quote(emptyList(), "USD", 10.0))
    }

    @Test fun ussdAmountAndNumber() {
        assertEquals("115000", Exchange.ussdAmount(115000.0, "SLSH"))
        assertEquals("10.5", Exchange.ussdAmount(10.5, "USD"))
        assertEquals("634000000", Exchange.dialNumber("252634000000"))
        assertEquals("634000000", Exchange.dialNumber("634000000"))
    }

    @Test fun reads898DollarPaymentWithTix() {
        val p = SmsPaymentParser.parse("Tix: 16318080183, Waxaad \$10 ka heshay ALI CALI (634411977) Tar: 13/12/26 10:15:02")
        assertEquals("634411977", p.senderNumber); assertEquals(10.0, p.amount, 0.0)
        assertEquals("USD", p.currency); assertEquals("16318080183", p.transactionId)
    }

    @Test fun readsTixraacWording() {
        val p = SmsPaymentParser.parse("[-ZAAD-] Tixraac: 15326537922, Waxaad \$25.5 ka heshay CALI (252634411977)")
        assertEquals("634411977", p.senderNumber); assertEquals(25.5, p.amount, 0.0); assertEquals("15326537922", p.transactionId)
    }

    // Both ways in one entry, with a special rate from $200.
    private val twoWay = listOf(
        Exchange.Rate("USD", 1.0, 199.99, 11400.0, 11700.0),
        Exchange.Rate("USD", 200.0, 0.0, 11500.0, 11600.0),
    )

    @Test fun dollarsUnder200UseNormalRate() = assertEquals(1140000.0, Exchange.quote(twoWay, "USD", 100.0)!!.amount, 0.0)
    @Test fun dollarsFrom200UseSpecialRate() = assertEquals(2300000.0, Exchange.quote(twoWay, "USD", 200.0)!!.amount, 0.0)
    @Test fun shillingsUnder200DollarsUseNormalSellRate() {
        val q = Exchange.quote(twoWay, "SLSH", 117000.0)!!
        assertEquals(10.0, q.amount, 0.0001); assertEquals(11700.0, q.rate, 0.0)
    }
    @Test fun shillingsWorth200DollarsUseSpecialSellRate() {
        val q = Exchange.quote(twoWay, "SLSH", 2320000.0)!!
        assertEquals(200.0, q.amount, 0.0001); assertEquals(11600.0, q.rate, 0.0)
    }
}
