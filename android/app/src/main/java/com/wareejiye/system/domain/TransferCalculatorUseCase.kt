package com.wareejiye.system.domain

import java.math.BigDecimal
import java.math.RoundingMode

object TransferCalculatorUseCase {

    private val TELESOM_MIN_TRANSFER_EXCLUSIVE = BigDecimal("500")

    /** ZAAD / USD (*800#) — below this, skip transfer and keep balance-check loop running. */
    private val MIN_FRACTIONAL_TRANSFER = BigDecimal("0.5")

    /** Inclusive: wallets from $0.10–$0.90 send a fixed [MIN_FRACTIONAL_TRANSFER] (not full sweep). */
    private val SMALL_USD_WALLET_LOW = BigDecimal("0.1")
    private val SMALL_USD_WALLET_HIGH = BigDecimal("0.9")

    enum class CurrencyHint {
        SLSH,
        USD,
        UNKNOWN
    }

    /**
     * Parsed from USSD so we only apply the >500 SLSH rule when the session is shilling-based.
     */
    fun currencyHintFromUssd(ussdText: String): CurrencyHint {
        if (ussdText.isBlank()) return CurrencyHint.UNKNOWN
        val t = ussdText.lowercase()
        val hasSlsh = Regex("(?i)slsh\\s*[\\d,]+").containsMatchIn(ussdText) ||
            (t.contains("slsh") && Regex("\\d").containsMatchIn(ussdText))
        val hasUsd = t.contains(" usd") ||
            Regex("(?i)[\\d,\\s]+\\.?\\d*\\s*usd\\b").containsMatchIn(ussdText) ||
            t.contains("$") ||
            t.contains("dollar")
        return when {
            hasUsd && !hasSlsh -> CurrencyHint.USD
            hasSlsh && !hasUsd -> CurrencyHint.SLSH
            else -> CurrencyHint.UNKNOWN
        }
    }

    /**
     * Resolves the amount to be used for the {AMOUNT} placeholder during transfer.
     * @param configuredSendAmount The explicitly configured amount, if any.
     * @param balanceJustParsed The balance parsed from the current USSD session.
     * @param lastParsedBalance The last known parsed balance from preferences.
     * @param transferReserve The amount to reserve/keep in the wallet.
     * @param ussdContext The raw text from the USSD session to infer currency.
     * @param skipTelesomSlshMinimum When true (e.g. balance checked with *800# / *888#), any
     * positive amount after reserve may transfer; the *222#-style **> 500** SLSH rule is not applied.
     */
    fun resolveTransferAmountForSend(
        configuredSendAmount: String,
        balanceJustParsed: BigDecimal,
        lastParsedBalance: String,
        transferReserve: String,
        ussdContext: String = "",
        skipTelesomSlshMinimum: Boolean = false
    ): BigDecimal {
        val hint = currencyHintFromUssd(ussdContext)
        val configured = configuredSendAmount.trim()
        val reserve = transferReserve.toBigDecimalOrNull()?.coerceAtLeast(BigDecimal.ZERO)
            ?: BigDecimal("100") // DEFAULT_TRANSFER_RESERVE

        if (balanceJustParsed > BigDecimal.ZERO) {
            val sweep = applyTelesomTransferRules(balanceJustParsed, reserve, hint, skipTelesomSlshMinimum)
            if (configured.isNotEmpty()) {
                val bd = configured.toBigDecimalOrNull()
                if (bd != null && bd > BigDecimal.ZERO) {
                    // Tiny “fixed” values (e.g. 4) are often stale; if balance-derived sweep is larger,
                    // prefer sweep (covers small USD wallets as well as SLSH).
                    val ignoreTinyFixed =
                        bd < BigDecimal.TEN &&
                            sweep > BigDecimal.ZERO &&
                            sweep > bd
                    // Configured amount can’t fit the wallet (e.g. balance $1 but field still says 4).
                    val configuredExceedsSweep =
                        sweep > BigDecimal.ZERO && bd > sweep
                    if (!ignoreTinyFixed && !configuredExceedsSweep) {
                        if (!skipTelesomSlshMinimum && hint != CurrencyHint.USD &&
                            bd <= TELESOM_MIN_TRANSFER_EXCLUSIVE
                        ) {
                            return BigDecimal.ZERO
                        }
                        return finalizeTransferAmount(wholeUnitsDown(bd, hint), hint, skipTelesomSlshMinimum)
                    }
                }
            }
            return finalizeTransferAmount(wholeUnitsDown(sweep, hint), hint, skipTelesomSlshMinimum)
        }

        if (configured.isNotEmpty()) {
            val bd = configured.toBigDecimalOrNull()
            if (bd != null && bd > BigDecimal.ZERO) {
                if (!skipTelesomSlshMinimum && hint != CurrencyHint.USD &&
                    bd <= TELESOM_MIN_TRANSFER_EXCLUSIVE
                ) {
                    return BigDecimal.ZERO
                }
                return finalizeTransferAmount(wholeUnitsDown(bd, hint), hint, skipTelesomSlshMinimum)
            }
        }

        val last = lastParsedBalance.toBigDecimalOrNull()
        if (last != null && last > BigDecimal.ZERO) {
            val lastHint = currencyHintFromUssd("")
            return finalizeTransferAmount(
                wholeUnitsDown(
                    applyTelesomTransferRules(
                        last,
                        reserve,
                        lastHint,
                        skipTelesomSlshMinimum
                    ),
                    lastHint
                ),
                lastHint,
                skipTelesomSlshMinimum
            )
        }

        return BigDecimal.ZERO
    }

    /**
     * *800# / *888# and USD wallets: do not attempt transfers below [MIN_FRACTIONAL_TRANSFER]
     * (carrier rejects tiny amounts; caller should skip send and re-check balance).
     */
    private fun finalizeTransferAmount(
        amt: BigDecimal,
        hint: CurrencyHint,
        skipTelesomSlshMinimum: Boolean
    ): BigDecimal {
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (!usesFractionalMinimum(hint, skipTelesomSlshMinimum, amt)) return amt
        return if (amt < MIN_FRACTIONAL_TRANSFER) BigDecimal.ZERO else amt
    }

    private fun usesFractionalMinimum(
        hint: CurrencyHint,
        skipTelesomSlshMinimum: Boolean,
        amt: BigDecimal
    ): Boolean {
        if (skipTelesomSlshMinimum || hint == CurrencyHint.USD) return true
        return hint == CurrencyHint.UNKNOWN && amt < BigDecimal.ONE
    }

    /**
     * USSD `{AMOUNT}` is usually whole units (1.2 → 1). For **USD** (or UNKNOWN) amounts strictly
     * below 1 unit, keep two decimal places when the amount is at least [MIN_FRACTIONAL_TRANSFER].
     */
    private fun wholeUnitsDown(amt: BigDecimal, hint: CurrencyHint): BigDecimal {
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (amt < BigDecimal.ONE && (hint == CurrencyHint.USD || hint == CurrencyHint.UNKNOWN)) {
            return amt.setScale(2, RoundingMode.DOWN)
        }
        return amt.setScale(0, RoundingMode.DOWN)
    }

    /**
     * Leave [reserve] in wallet. For **SLSH**, enforce Telesom **> 500** and no full sweep where
     * applicable. For **USD**, only enforce positive amount after reserve.
     */
    private fun applyTelesomTransferRules(
        balance: BigDecimal,
        reserve: BigDecimal,
        currency: CurrencyHint,
        skipSlshMinimum: Boolean
    ): BigDecimal {
        // SLSH wallets are whole-shilling; USD / *800# ZAAD wallet lines use $ and cents — do not floor
        // balance to 0 before subtracting reserve or "reserve >= balance" never fires for sub-$1 wallets.
        val fractional = currency == CurrencyHint.USD || skipSlshMinimum
        val balW = if (fractional) {
            balance.setScale(6, RoundingMode.DOWN)
        } else {
            balance.setScale(0, RoundingMode.DOWN)
        }
        val resW = if (fractional) {
            reserve.setScale(6, RoundingMode.DOWN)
        } else {
            reserve.setScale(0, RoundingMode.DOWN)
        }
        var amt = balW.subtract(resW).stripTrailingZeros()
        if (skipSlshMinimum && amt <= BigDecimal.ZERO && balance > BigDecimal.ZERO && resW >= balW) {
            // *800# / *888#: default reserve (e.g. 100) often exceeds the whole wallet — send all of it.
            amt = balW
        }
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (currency == CurrencyHint.USD || skipSlshMinimum) {
            return applyFractionalUsdWalletBand(balance, amt)
        }
        // SLSH + UNKNOWN: Telesom shilling minimum (>500)
        val balWhole = balance.setScale(0, RoundingMode.DOWN)
        if (amt <= TELESOM_MIN_TRANSFER_EXCLUSIVE && balWhole > TELESOM_MIN_TRANSFER_EXCLUSIVE) {
            val bumped = TELESOM_MIN_TRANSFER_EXCLUSIVE.add(BigDecimal.ONE) // 501
            val maxSend = balWhole.subtract(BigDecimal.ONE).max(BigDecimal.ZERO)
            if (bumped <= maxSend) amt = bumped.min(maxSend)
        }
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (amt <= TELESOM_MIN_TRANSFER_EXCLUSIVE) return BigDecimal.ZERO
        return amt
    }

    /**
     * *800# / USD: balance must be at least [MIN_FRACTIONAL_TRANSFER] to attempt a transfer.
     * Balance in [SMALL_USD_WALLET_LOW, SMALL_USD_WALLET_HIGH] sends exactly $0.50 (carrier minimum),
     * not the whole wallet (e.g. $0.73 → $0.50, not $0.73).
     */
    private fun applyFractionalUsdWalletBand(balance: BigDecimal, sweepAmt: BigDecimal): BigDecimal {
        val bal = balance.setScale(2, RoundingMode.DOWN)
        if (bal < MIN_FRACTIONAL_TRANSFER) return BigDecimal.ZERO
        if (bal >= SMALL_USD_WALLET_LOW && bal <= SMALL_USD_WALLET_HIGH) {
            return MIN_FRACTIONAL_TRANSFER
        }
        val capped = sweepAmt.min(bal).setScale(2, RoundingMode.DOWN)
        return if (capped < MIN_FRACTIONAL_TRANSFER) BigDecimal.ZERO else capped
    }
}
