package com.wareejiye.backend

import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

// ============================== Tables ==============================

/** Chart of accounts. Codes: 1xxx assets, 2xxx liabilities, 3xxx equity, 4xxx income, 5xxx expenses. */
object Accounts : Table("acct_accounts") {
    val code = varchar("code", 8)
    val name = varchar("name", 64)
    val type = varchar("type", 12)          // asset | liability | equity | income | expense
    val system = bool("system").default(false)
    val money = bool("money").default(false) // cash / bank / mobile money: can pay and receive
    val active = bool("active").default(true)
    override val primaryKey = PrimaryKey(code)
}

object JournalEntries : Table("acct_entries") {
    val id = varchar("id", 64)
    val no = integer("no")
    val date = varchar("date", 10)          // yyyy-MM-dd
    val memo = text("memo")
    val kind = varchar("kind", 16)          // auto | manual | expense | transfer | adjust | reversal
    val src = varchar("source", 96).nullable().uniqueIndex()  // auto postings: one per source
    val createdBy = varchar("created_by", 64)
    val createdAt = varchar("created_at", 40)
    val reversedBy = varchar("reversed_by", 64).nullable()
    override val primaryKey = PrimaryKey(id)
}

object JournalLines : Table("acct_lines") {
    val id = varchar("id", 64)
    val entryId = varchar("entry_id", 64).index()
    val account = varchar("account", 8).index()
    val debit = double("debit")
    val credit = double("credit")
    val note = varchar("note", 200).default("")
    override val primaryKey = PrimaryKey(id)
}

object Expenses : Table("company_expenses") {
    val id = varchar("id", 64)
    val no = integer("no")
    val category = varchar("category", 8)   // expense account
    val paidFrom = varchar("paid_from", 8)  // money account
    val description = text("description")
    val amount = double("amount")
    val currency = varchar("currency", 8)
    val amountUsd = double("amount_usd")
    val date = varchar("date", 10)
    val payee = varchar("payee", 128).default("")
    val reference = varchar("reference", 64).default("")
    val receipt = varchar("receipt", 128).default("")   // file name in data/receipts
    val status = varchar("status", 12)      // pending | approved | rejected
    val createdBy = varchar("created_by", 64)
    val createdAt = varchar("created_at", 40)
    val decidedBy = varchar("decided_by", 64).default("")
    val decidedAt = varchar("decided_at", 40).default("")
    val reason = text("reason").default("")
    val recurringId = varchar("recurring_id", 64).default("")
    val entryId = varchar("entry_id", 64).default("")
    override val primaryKey = PrimaryKey(id)
}

object RecurringCosts : Table("company_recurring") {
    val id = varchar("id", 64)
    val name = varchar("name", 128)
    val category = varchar("category", 8)
    val paidFrom = varchar("paid_from", 8)
    val amount = double("amount")
    val currency = varchar("currency", 8)
    val day = integer("day")
    val startMonth = varchar("start_month", 7)   // yyyy-MM
    val payee = varchar("payee", 128).default("")
    val active = bool("active").default(true)
    val lastMonth = varchar("last_month", 7).default("")
    val createdBy = varchar("created_by", 64)
    override val primaryKey = PrimaryKey(id)
}

object Reconciliations : Table("acct_recons") {
    val id = varchar("id", 64)
    val kind = varchar("kind", 12)           // reconcile (bank / mobile) | cashup (cash count)
    val account = varchar("account", 8)
    val date = varchar("date", 10)
    val counted = double("counted")
    val book = double("book")
    val note = text("note").default("")
    val by = varchar("by_user", 64)
    val at = varchar("at", 40)
    val entryId = varchar("entry_id", 64).default("")
    override val primaryKey = PrimaryKey(id)
}

// ============================== DTOs ==============================

@Serializable data class BookAccount(val code: String, val name: String, val type: String, val system: Boolean, val money: Boolean, val active: Boolean, val balance: Double = 0.0)
@Serializable data class LineDto(val account: String, val accountName: String = "", val debit: Double = 0.0, val credit: Double = 0.0, val note: String = "")
@Serializable data class EntryDto(val id: String, val no: Int, val date: String, val memo: String, val kind: String, val createdBy: String,
                                  val reversed: Boolean, val lines: List<LineDto>, val total: Double)
@Serializable data class EntrySave(val date: String, val memo: String, val lines: List<LineDto>)
@Serializable data class LedgerRow(val date: String, val no: Int, val memo: String, val debit: Double, val credit: Double, val balance: Double, val kind: String)
@Serializable data class Ledger(val account: BookAccount, val opening: Double, val rows: List<LedgerRow>, val closing: Double)
@Serializable data class TbRow(val code: String, val name: String, val type: String, val debit: Double, val credit: Double)
@Serializable data class Trial(val rows: List<TbRow>, val debit: Double, val credit: Double)
@Serializable data class PlRow(val code: String, val name: String, val amount: Double)
@Serializable data class ProfitLoss(val income: List<PlRow>, val expenses: List<PlRow>, val totalIncome: Double, val totalExpenses: Double, val profit: Double)
@Serializable data class BalanceSheet(val assets: List<PlRow>, val liabilities: List<PlRow>, val equity: List<PlRow>, val totalAssets: Double, val totalLiabilities: Double, val totalEquity: Double)
@Serializable data class Check(val name: String, val detail: String, val ok: Boolean, val ledger: Double, val records: Double)
@Serializable data class BooksOverview(val money: List<BookAccount>, val checks: List<Check>, val entries: Int, val closedThrough: String)
@Serializable data class ExpenseDto(val id: String, val no: Int, val category: String, val categoryName: String, val paidFrom: String, val paidFromName: String,
                                    val description: String, val amount: Double, val currency: String, val amountUsd: Double, val date: String, val payee: String,
                                    val reference: String, val hasReceipt: Boolean, val status: String, val createdBy: String, val createdAt: String,
                                    val decidedBy: String, val decidedAt: String, val reason: String, val recurring: Boolean)
@Serializable data class ExpenseSave(val category: String, val paidFrom: String, val description: String, val amount: Double, val currency: String = "USD",
                                     val date: String, val payee: String = "", val reference: String = "",
                                     val receiptName: String = "", val receiptData: String = "")
@Serializable data class ExpenseSummary(val spentThisMonth: Double, val awaiting: Int, val top: List<PlRow>)
@Serializable data class RecurringDto(val id: String, val name: String, val category: String, val categoryName: String, val paidFrom: String, val paidFromName: String,
                                      val amount: Double, val currency: String, val day: Int, val startMonth: String, val payee: String, val active: Boolean, val lastMonth: String)
@Serializable data class RecurringSave(val name: String, val category: String, val paidFrom: String, val amount: Double, val currency: String = "USD",
                                       val day: Int = 1, val startMonth: String, val payee: String = "")
@Serializable data class TransferSave(val from: String, val to: String, val amount: Double, val currency: String = "USD", val date: String, val note: String = "", val reference: String = "")
@Serializable data class TransferDto(val id: String, val no: Int, val date: String, val from: String, val to: String, val amount: Double, val memo: String, val by: String)
@Serializable data class PettyDto(val account: BookAccount, val float: Double, val spentThisMonth: Double)
@Serializable data class ReconSave(val kind: String = "reconcile", val account: String, val date: String, val counted: Double, val note: String = "", val post: Boolean = true)
@Serializable data class ReconDto(val id: String, val kind: String, val account: String, val accountName: String, val date: String, val counted: Double,
                                  val book: Double, val difference: Double, val note: String, val by: String, val at: String, val posted: Boolean)

// ============================== Books ==============================

object Books {
    private fun newId() = UUID.randomUUID().toString()
    private fun now() = Instant.now().toString()
    private fun today() = LocalDate.now(ZoneId.systemDefault()).toString()
    private fun r2(d: Double) = Math.round(d * 100) / 100.0
    private val receiptsDir get() = File("data/receipts").apply { mkdirs() }

    val CASH = "1000"; val PETTY = "1005"; val BANK = "1010"; val MOBILE = "1020"
    val RECEIVABLE = "1100"; val REF_PAYABLE = "2000"; val EQUITY = "3000"; val INCOME = "4000"
    val REF_EXPENSE = "5060"; val OVER_SHORT = "5095"

    private val DEFAULTS = listOf(
        Triple(CASH, "Cash on hand", "asset") to true, Triple(PETTY, "Petty cash", "asset") to true,
        Triple(BANK, "Bank account", "asset") to true, Triple(MOBILE, "Mobile money (ZAAD / EVC / eDahab)", "asset") to true,
        Triple(RECEIVABLE, "Owed by businesses", "asset") to false,
        Triple(REF_PAYABLE, "Referral wallets owed", "liability") to false,
        Triple(EQUITY, "Owner's equity", "equity") to false,
        Triple(INCOME, "Subscription income", "income") to false,
        Triple("5000", "Salaries", "expense") to false, Triple("5010", "Office rent", "expense") to false,
        Triple("5020", "Electricity & water", "expense") to false, Triple("5030", "Internet & phone", "expense") to false,
        Triple("5040", "Fuel & transport", "expense") to false, Triple("5050", "Marketing", "expense") to false,
        Triple(REF_EXPENSE, "Referral rewards", "expense") to false, Triple("5070", "Server & software", "expense") to false,
        Triple("5080", "Bank & mobile fees", "expense") to false, Triple("5090", "Other expenses", "expense") to false,
        Triple(OVER_SHORT, "Cash over / short", "expense") to false,
    )

    fun init() = transaction {
        SchemaUtils.createMissingTablesAndColumns(Accounts, JournalEntries, JournalLines, Expenses, RecurringCosts, Reconciliations)
        DEFAULTS.forEach { (t, money) ->
            if (Accounts.selectAll().where { Accounts.code eq t.first }.empty())
                Accounts.insert { it[code] = t.first; it[name] = t.second; it[type] = t.third; it[system] = true; it[Accounts.money] = money }
        }
    }

    private fun usd(amount: Double, currency: String) = if (currency.uppercase() == "SLSH") amount / Portal.SLSH_PER_USD else amount
    private fun accountsMap() = Accounts.selectAll().associate { it[Accounts.code] to it }
    private fun acctName(code: String) = Accounts.selectAll().where { Accounts.code eq code }.firstOrNull()?.get(Accounts.name) ?: code
    private fun requireAccount(code: String, money: Boolean? = null, type: String? = null): ResultRow {
        val a = Accounts.selectAll().where { Accounts.code eq code }.firstOrNull() ?: throw PortalError("Account $code not found")
        if (!a[Accounts.active]) throw PortalError("Account ${a[Accounts.name]} is switched off")
        if (money == true && !a[Accounts.money]) throw PortalError("${a[Accounts.name]} is not a cash / bank / mobile account")
        if (type != null && a[Accounts.type] != type) throw PortalError("${a[Accounts.name]} is not an $type account")
        return a
    }

    // ---------------------------------------------------------------- period lock
    fun closedThrough(): String = Portal.setting("books_closed_through")
    private fun openDate(d: String): String { val c = closedThrough(); return if (c.isNotBlank() && d <= c) LocalDate.parse(c).plusDays(1).toString() else d }
    private fun checkOpen(d: String) {
        runCatching { LocalDate.parse(d) }.getOrNull() ?: throw PortalError("Enter a valid date")
        val c = closedThrough(); if (c.isNotBlank() && d <= c) throw PortalError("The books are closed through $c — use a later date")
    }
    fun close(through: String, actor: String): BooksOverview = transaction {
        val d = runCatching { LocalDate.parse(through) }.getOrNull() ?: throw PortalError("Enter a valid date")
        if (d.isAfter(LocalDate.now())) throw PortalError("You can only close a date that has passed")
        val c = closedThrough(); if (c.isNotBlank() && through < c) throw PortalError("Already closed through $c")
        Settings.upsert { it[Settings.key] = "books_closed_through"; it[Settings.value] = through }
        Portal.audit(actor, "books.close", null, "closed through $through"); Alerts.raise(actor, "books_closed", "Books closed through $through")
        overview()
    }

    // ---------------------------------------------------------------- posting
    private fun post(date: String, memo: String, kind: String, lines: List<LineDto>, actor: String, source: String? = null): String {
        val ls = lines.map { it.copy(debit = r2(it.debit), credit = r2(it.credit)) }.filter { it.debit != 0.0 || it.credit != 0.0 }
        if (ls.size < 2) throw PortalError("An entry needs at least two lines")
        if (ls.any { it.debit < 0 || it.credit < 0 || (it.debit > 0 && it.credit > 0) }) throw PortalError("Each line is either a debit or a credit, above 0")
        val d = ls.sumOf { it.debit }; val c = ls.sumOf { it.credit }
        if (Math.abs(d - c) > 0.005) throw PortalError("Debits (${"%.2f".format(d)}) and credits (${"%.2f".format(c)}) must be equal")
        ls.forEach { requireAccount(it.account) }
        val eid = newId(); val no = (JournalEntries.selectAll().maxOfOrNull { it[JournalEntries.no] } ?: 0) + 1
        JournalEntries.insert { it[id] = eid; it[JournalEntries.no] = no; it[JournalEntries.date] = date; it[JournalEntries.memo] = memo.take(500)
            it[JournalEntries.kind] = kind; it[JournalEntries.src] = source; it[createdBy] = actor; it[createdAt] = now() }
        ls.forEach { l -> JournalLines.insert { it[id] = newId(); it[entryId] = eid; it[account] = l.account; it[debit] = l.debit; it[credit] = l.credit; it[note] = l.note.take(200) } }
        return eid
    }
    private fun posted(source: String) = !JournalEntries.selectAll().where { JournalEntries.src eq source }.empty()

    private fun moneyAccountFor(method: String) = when (method.lowercase()) { "cash" -> CASH; "bank" -> BANK; else -> MOBILE }

    /**
     * Builds the books from what already happened: subscription billing, assigned payments, referral rewards and
     * paid withdrawals. Safe to run any time — each source is posted once; deleted payments are reversed.
     * Also creates this month's drafts for monthly costs.
     */
    fun sync() = transaction {
        val sys = "system"
        // Payments (assigned to a business): cash in, the business owes less.
        val pays = Payments.selectAll().where { Payments.businessId.isNotNull() }.toList()
        val payIds = pays.map { it[Payments.id] }.toSet()
        pays.forEach { p ->
            val src = "pay:${p[Payments.id]}"; if (posted(src)) return@forEach
            val amt = r2(usd(p[Payments.amount], p[Payments.currency])); if (amt <= 0) return@forEach
            val name = Businesses.selectAll().where { Businesses.id eq p[Payments.businessId]!! }.firstOrNull()?.get(Businesses.name) ?: "business"
            post(openDate(p[Payments.paidAt].take(10)), "Payment from $name · ${p[Payments.method]} ${p[Payments.amount]} ${p[Payments.currency]}", "auto",
                listOf(LineDto(moneyAccountFor(p[Payments.method]), debit = amt), LineDto(RECEIVABLE, credit = amt)), sys, src)
        }
        // Deleted payments: reverse what was posted.
        JournalEntries.selectAll().where { JournalEntries.src like "pay:%" }.toList().forEach { e ->
            val pid = e[JournalEntries.src]!!.removePrefix("pay:")
            if (pid in payIds || posted("payrev:$pid")) return@forEach
            val lines = JournalLines.selectAll().where { JournalLines.entryId eq e[JournalEntries.id] }
                .map { LineDto(it[JournalLines.account], debit = it[JournalLines.credit], credit = it[JournalLines.debit]) }
            post(openDate(today()), "Payment deleted — reverses entry #${e[JournalEntries.no]}", "reversal", lines, sys, "payrev:$pid")
        }
        // Billing: what each business was billed (plan at registration + renewals) is income and is owed.
        Businesses.selectAll().forEach { b ->
            val bid = b[Businesses.id]
            val ids = JournalEntries.selectAll().where { JournalEntries.src like "bill:$bid:%" }.map { it[JournalEntries.id] }
            val done = if (ids.isEmpty()) 0.0 else JournalLines.selectAll().where { (JournalLines.entryId inList ids) and (JournalLines.account eq RECEIVABLE) }
                .sumOf { it[JournalLines.debit] - it[JournalLines.credit] }
            val diff = r2(b[Businesses.billedUsd] - done); if (Math.abs(diff) < 0.005) return@forEach
            val lines = if (diff > 0) listOf(LineDto(RECEIVABLE, debit = diff), LineDto(INCOME, credit = diff))
                        else listOf(LineDto(INCOME, debit = -diff), LineDto(RECEIVABLE, credit = -diff))
            post(openDate(if (ids.isEmpty()) b[Businesses.createdAt].take(10) else today()), "Billed ${b[Businesses.name]} (subscription)", "auto", lines, sys, "bill:$bid:${ids.size + 1}")
        }
        // Referral rewards earned (an expense we owe) and withdrawals paid out by mobile money.
        ReferralRewards.selectAll().forEach { r ->
            val src = "refrew:${r[ReferralRewards.id]}"; if (posted(src) || r[ReferralRewards.amountUsd] <= 0) return@forEach
            post(openDate(r[ReferralRewards.createdAt].take(10)), "Referral reward", "auto",
                listOf(LineDto(REF_EXPENSE, debit = r[ReferralRewards.amountUsd]), LineDto(REF_PAYABLE, credit = r[ReferralRewards.amountUsd])), sys, src)
        }
        ReferralPayouts.selectAll().where { ReferralPayouts.status eq "paid" }.forEach { r ->
            val src = "refpay:${r[ReferralPayouts.id]}"; if (posted(src)) return@forEach
            post(openDate(r[ReferralPayouts.doneAt].take(10).ifBlank { today() }), "Referral withdrawal paid · ${r[ReferralPayouts.method]} ${r[ReferralPayouts.number]}", "auto",
                listOf(LineDto(REF_PAYABLE, debit = r[ReferralPayouts.amountUsd]), LineDto(MOBILE, credit = r[ReferralPayouts.amountUsd])), sys, src)
        }
        runRecurring()
    }

    // ---------------------------------------------------------------- balances & reports
    private fun sums(to: String? = null, from: String? = null): Map<String, Pair<Double, Double>> {
        val ids = JournalEntries.selectAll().filter { e -> (to == null || e[JournalEntries.date] <= to) && (from == null || e[JournalEntries.date] >= from) }
            .map { it[JournalEntries.id] }.toSet()
        return JournalLines.selectAll().filter { it[JournalLines.entryId] in ids }.groupBy { it[JournalLines.account] }
            .mapValues { (_, l) -> l.sumOf { it[JournalLines.debit] } to l.sumOf { it[JournalLines.credit] } }
    }
    /** Natural balance: debit-side for assets and expenses, credit-side for the rest. */
    private fun natural(type: String, d: Double, c: Double) = r2(if (type == "asset" || type == "expense") d - c else c - d)
    private fun dto(a: ResultRow, s: Map<String, Pair<Double, Double>>) = (s[a[Accounts.code]] ?: (0.0 to 0.0)).let { (d, c) ->
        BookAccount(a[Accounts.code], a[Accounts.name], a[Accounts.type], a[Accounts.system], a[Accounts.money], a[Accounts.active], natural(a[Accounts.type], d, c)) }
    private fun balance(code: String): Double = dto(requireAccount(code), sums()).balance

    fun accounts(): List<BookAccount> = transaction { sync(); val s = sums(); Accounts.selectAll().orderBy(Accounts.code).map { dto(it, s) } }

    fun saveAccount(a: BookAccount, actor: String): List<BookAccount> = transaction {
        val code = a.code.trim(); require(code.matches(Regex("\\d{4}"))) { "The code is 4 digits, e.g. 5100" }
        val type = when (code[0]) { '1' -> "asset"; '2' -> "liability"; '3' -> "equity"; '4' -> "income"; '5' -> "expense"; else -> throw PortalError("Codes start with 1–5") }
        require(a.name.isNotBlank()) { "Enter a name" }
        val old = Accounts.selectAll().where { Accounts.code eq code }.firstOrNull()
        if (old == null) Accounts.insert { it[Accounts.code] = code; it[name] = a.name.trim().take(64); it[Accounts.type] = type; it[money] = a.money && type == "asset"; it[active] = true }
        else Accounts.update({ Accounts.code eq code }) { it[name] = a.name.trim().take(64); if (!old[Accounts.system]) { it[active] = a.active; it[money] = a.money && type == "asset" } }
        Portal.audit(actor, "books.account", null, "$code ${a.name}")
        accounts()
    }

    fun overview(): BooksOverview = transaction {
        sync(); val s = sums(); val accts = Accounts.selectAll().orderBy(Accounts.code).toList()
        val d = s.values.sumOf { it.first }; val c = s.values.sumOf { it.second }
        val owed = r2(Businesses.selectAll().sumOf { b -> b[Businesses.billedUsd] - Payments.selectAll().where { Payments.businessId eq b[Businesses.id] }
            .sumOf { usd(it[Payments.amount], it[Payments.currency]) } })
        val wallets = r2(Businesses.selectAll().sumOf { it[Businesses.walletUsd] }) +
            r2(ReferralPayouts.selectAll().where { ReferralPayouts.status eq "requested" }.sumOf { it[ReferralPayouts.amountUsd] })
        val recv = dto(accts.first { it[Accounts.code] == RECEIVABLE }, s).balance
        val pay = dto(accts.first { it[Accounts.code] == REF_PAYABLE }, s).balance
        BooksOverview(
            money = accts.filter { it[Accounts.money] && it[Accounts.active] }.map { dto(it, s) },
            checks = listOf(
                Check("Trial balance balances", "Total debits equal total credits.", Math.abs(d - c) < 0.01, r2(d), r2(c)),
                Check("Owed by businesses = business balances", "Ledger \"Owed by businesses\" against billed − paid of every business (SLSH at today's rate).",
                    Math.abs(recv - owed) < 0.05, recv, owed),
                Check("Referral wallets = wallet records", "Ledger \"Referral wallets owed\" against wallets plus requested withdrawals.",
                    Math.abs(pay - wallets) < 0.05, pay, wallets),
            ),
            entries = JournalEntries.selectAll().count().toInt(), closedThrough = closedThrough())
    }

    fun journal(from: String?, to: String?, q: String?): List<EntryDto> = transaction {
        sync(); val names = accountsMap().mapValues { it.value[Accounts.name] }
        val es = JournalEntries.selectAll().filter { e -> (from.isNullOrBlank() || e[JournalEntries.date] >= from) && (to.isNullOrBlank() || e[JournalEntries.date] <= to) }
            .sortedWith(compareByDescending<ResultRow> { it[JournalEntries.date] }.thenByDescending { it[JournalEntries.no] }).take(1000)
        val lines = JournalLines.selectAll().where { JournalLines.entryId inList es.map { it[JournalEntries.id] } }.groupBy { it[JournalLines.entryId] }
        es.map { e -> val ls = lines[e[JournalEntries.id]].orEmpty().map { LineDto(it[JournalLines.account], names[it[JournalLines.account]].orEmpty(), it[JournalLines.debit], it[JournalLines.credit], it[JournalLines.note]) }
            EntryDto(e[JournalEntries.id], e[JournalEntries.no], e[JournalEntries.date], e[JournalEntries.memo], e[JournalEntries.kind], e[JournalEntries.createdBy],
                e[JournalEntries.reversedBy] != null, ls, r2(ls.sumOf { it.debit })) }
            .filter { e -> q.isNullOrBlank() || (e.memo + " " + e.no + " " + e.lines.joinToString { it.accountName }).contains(q, ignoreCase = true) }
    }

    fun addEntry(r: EntrySave, actor: String): EntryDto = transaction {
        checkOpen(r.date); if (r.memo.isBlank()) throw PortalError("Write what the entry is for")
        val id = post(r.date, r.memo.trim(), "manual", r.lines, actor)
        Portal.audit(actor, "books.entry", null, r.memo.take(120)); journal(null, null, null).first { it.id == id }
    }

    fun reverse(id: String, actor: String): EntryDto = transaction {
        val e = JournalEntries.selectAll().where { JournalEntries.id eq id }.firstOrNull() ?: throw PortalError("Entry not found")
        if (e[JournalEntries.kind] == "auto" || e[JournalEntries.kind] == "reversal") throw PortalError("Automatic entries follow their records — change the payment or business instead")
        if (e[JournalEntries.kind] == "expense") throw PortalError("Expenses are reversed from the expense itself")
        if (e[JournalEntries.reversedBy] != null) throw PortalError("Already reversed")
        val lines = JournalLines.selectAll().where { JournalLines.entryId eq id }.map { LineDto(it[JournalLines.account], debit = it[JournalLines.credit], credit = it[JournalLines.debit], note = it[JournalLines.note]) }
        val rid = post(openDate(today()), "Reversal of entry #${e[JournalEntries.no]} — ${e[JournalEntries.memo]}", "reversal", lines, actor)
        JournalEntries.update({ JournalEntries.id eq id }) { it[reversedBy] = rid }
        Portal.audit(actor, "books.reverse", null, "#${e[JournalEntries.no]}"); journal(null, null, null).first { it.id == rid }
    }

    fun ledger(code: String, from: String?, to: String?): Ledger = transaction {
        sync(); val a = requireAccount(code); val type = a[Accounts.type]
        val es = JournalEntries.selectAll().associateBy { it[JournalEntries.id] }
        val lines = JournalLines.selectAll().where { JournalLines.account eq code }.mapNotNull { l -> es[l[JournalLines.entryId]]?.let { it to l } }
            .sortedWith(compareBy({ it.first[JournalEntries.date] }, { it.first[JournalEntries.no] }))
        val before = lines.filter { !from.isNullOrBlank() && it.first[JournalEntries.date] < from }
        var bal = natural(type, before.sumOf { it.second[JournalLines.debit] }, before.sumOf { it.second[JournalLines.credit] }); val opening = bal
        val rows = lines.filter { (from.isNullOrBlank() || it.first[JournalEntries.date] >= from) && (to.isNullOrBlank() || it.first[JournalEntries.date] <= to) }.map { (e, l) ->
            bal = r2(bal + natural(type, l[JournalLines.debit], l[JournalLines.credit]))
            LedgerRow(e[JournalEntries.date], e[JournalEntries.no], e[JournalEntries.memo], l[JournalLines.debit], l[JournalLines.credit], bal, e[JournalEntries.kind]) }
        Ledger(dto(a, sums()), opening, rows, bal)
    }

    fun trial(to: String?): Trial = transaction {
        sync(); val s = sums(to?.ifBlank { null })
        val rows = Accounts.selectAll().orderBy(Accounts.code).mapNotNull { a -> val (d, c) = s[a[Accounts.code]] ?: return@mapNotNull null
            val net = r2(d - c); if (net == 0.0) null else TbRow(a[Accounts.code], a[Accounts.name], a[Accounts.type], if (net > 0) net else 0.0, if (net < 0) -net else 0.0) }
        Trial(rows, r2(rows.sumOf { it.debit }), r2(rows.sumOf { it.credit }))
    }

    fun profitLoss(from: String?, to: String?): ProfitLoss = transaction {
        sync(); val s = sums(to?.ifBlank { null }, from?.ifBlank { null }); val accts = Accounts.selectAll().orderBy(Accounts.code).toList()
        fun rows(t: String) = accts.filter { it[Accounts.type] == t }.map { PlRow(it[Accounts.code], it[Accounts.name], dto(it, s).balance) }.filter { it.amount != 0.0 }
        val inc = rows("income"); val exp = rows("expense")
        ProfitLoss(inc, exp, r2(inc.sumOf { it.amount }), r2(exp.sumOf { it.amount }), r2(inc.sumOf { it.amount } - exp.sumOf { it.amount }))
    }

    fun balanceSheet(to: String?): BalanceSheet = transaction {
        sync(); val s = sums(to?.ifBlank { null }); val accts = Accounts.selectAll().orderBy(Accounts.code).toList()
        fun rows(t: String) = accts.filter { it[Accounts.type] == t }.map { PlRow(it[Accounts.code], it[Accounts.name], dto(it, s).balance) }.filter { it.amount != 0.0 }
        val profit = accts.filter { it[Accounts.type] == "income" }.sumOf { dto(it, s).balance } - accts.filter { it[Accounts.type] == "expense" }.sumOf { dto(it, s).balance }
        val eq = rows("equity") + PlRow("", "Profit to date (not yet moved to equity)", r2(profit))
        val a = rows("asset"); val l = rows("liability")
        BalanceSheet(a, l, eq.filter { it.amount != 0.0 }, r2(a.sumOf { it.amount }), r2(l.sumOf { it.amount }), r2(eq.sumOf { it.amount }))
    }

    // ---------------------------------------------------------------- transfers & petty cash
    fun transfer(t: TransferSave, actor: String): TransferDto = transaction {
        checkOpen(t.date); if (t.from == t.to) throw PortalError("Choose two different accounts")
        requireAccount(t.from, money = true); requireAccount(t.to, money = true)
        val amt = r2(usd(t.amount, t.currency)); if (amt <= 0) throw PortalError("Amount must be above 0")
        val memo = "Transfer ${acctName(t.from)} → ${acctName(t.to)}" + (if (t.note.isNotBlank()) " · ${t.note}" else "") + (if (t.reference.isNotBlank()) " · ref ${t.reference}" else "")
        val id = post(t.date, memo, "transfer", listOf(LineDto(t.to, debit = amt), LineDto(t.from, credit = amt)), actor)
        Portal.audit(actor, "books.transfer", null, memo); transfers().first { it.id == id }
    }

    fun transfers(): List<TransferDto> = transaction {
        JournalEntries.selectAll().where { JournalEntries.kind eq "transfer" }.orderBy(JournalEntries.no, SortOrder.DESC).limit(300).map { e ->
            val ls = JournalLines.selectAll().where { JournalLines.entryId eq e[JournalEntries.id] }.toList()
            TransferDto(e[JournalEntries.id], e[JournalEntries.no], e[JournalEntries.date], acctName(ls.first { it[JournalLines.credit] > 0 }[JournalLines.account]),
                acctName(ls.first { it[JournalLines.debit] > 0 }[JournalLines.account]), ls.sumOf { it[JournalLines.debit] }, e[JournalEntries.memo], e[JournalEntries.createdBy]) }
    }

    fun petty(): PettyDto = transaction {
        sync(); val month = YearMonth.now().toString()
        val spent = Expenses.selectAll().where { (Expenses.paidFrom eq PETTY) and (Expenses.status eq "approved") }.filter { it[Expenses.date].startsWith(month) }.sumOf { it[Expenses.amountUsd] }
        PettyDto(dto(requireAccount(PETTY), sums()), Portal.setting("petty_float").toDoubleOrNull() ?: 0.0, r2(spent))
    }
    fun setFloat(v: Double, actor: String): PettyDto = transaction {
        if (v < 0) throw PortalError("The float cannot be below 0")
        Settings.upsert { it[Settings.key] = "petty_float"; it[Settings.value] = v.toString() }; Portal.audit(actor, "books.petty_float", null, "$v"); petty()
    }

    // ---------------------------------------------------------------- reconciliation / cash-up
    fun recons(): List<ReconDto> = transaction {
        Reconciliations.selectAll().orderBy(Reconciliations.at, SortOrder.DESC).limit(200).map {
            ReconDto(it[Reconciliations.id], it[Reconciliations.kind], it[Reconciliations.account], acctName(it[Reconciliations.account]), it[Reconciliations.date],
                it[Reconciliations.counted], it[Reconciliations.book], r2(it[Reconciliations.counted] - it[Reconciliations.book]), it[Reconciliations.note],
                it[Reconciliations.by], it[Reconciliations.at], it[Reconciliations.entryId].isNotBlank()) }
    }
    fun reconcile(r: ReconSave, actor: String): List<ReconDto> = transaction {
        checkOpen(r.date); requireAccount(r.account, money = true); sync()
        val a = requireAccount(r.account); val book = ledger(r.account, null, r.date).closing; val diff = r2(r.counted - book)
        var eid = ""
        if (r.post && Math.abs(diff) >= 0.01) {
            if (r.note.isBlank()) throw PortalError("Write why the amounts differ before posting the difference")
            val lines = if (diff > 0) listOf(LineDto(r.account, debit = diff), LineDto(OVER_SHORT, credit = diff)) else listOf(LineDto(OVER_SHORT, debit = -diff), LineDto(r.account, credit = -diff))
            eid = post(r.date, "${if (r.kind == "cashup") "Cash-up" else "Reconciliation"} difference · ${a[Accounts.name]} · ${r.note}", "adjust", lines, actor)
        }
        Reconciliations.insert { it[id] = newId(); it[kind] = if (r.kind == "cashup") "cashup" else "reconcile"; it[account] = r.account; it[date] = r.date
            it[counted] = r2(r.counted); it[Reconciliations.book] = book; it[note] = r.note; it[by] = actor; it[at] = now(); it[entryId] = eid }
        Portal.audit(actor, "books.${r.kind}", null, "${a[Accounts.name]}: counted ${r.counted}, books $book")
        if (Math.abs(diff) >= 1) Alerts.raise(actor, "cash_difference", "${a[Accounts.name]}: counted ${"%.2f".format(r.counted)}, books ${"%.2f".format(book)}")
        recons()
    }

    // ---------------------------------------------------------------- company expenses
    private fun ExpRow(it: ResultRow, names: Map<String, String>) = ExpenseDto(it[Expenses.id], it[Expenses.no], it[Expenses.category], names[it[Expenses.category]].orEmpty(),
        it[Expenses.paidFrom], names[it[Expenses.paidFrom]].orEmpty(), it[Expenses.description], it[Expenses.amount], it[Expenses.currency], it[Expenses.amountUsd],
        it[Expenses.date], it[Expenses.payee], it[Expenses.reference], it[Expenses.receipt].isNotBlank(), it[Expenses.status], it[Expenses.createdBy], it[Expenses.createdAt],
        it[Expenses.decidedBy], it[Expenses.decidedAt], it[Expenses.reason], it[Expenses.recurringId].isNotBlank())

    fun expenses(status: String?): List<ExpenseDto> = transaction {
        runRecurring(); val names = accountsMap().mapValues { it.value[Accounts.name] }
        Expenses.selectAll().filter { status.isNullOrBlank() || status == "all" || it[Expenses.status] == status }
            .sortedWith(compareByDescending<ResultRow> { it[Expenses.date] }.thenByDescending { it[Expenses.no] }).take(1000).map { ExpRow(it, names) }
    }

    fun expenseSummary(): ExpenseSummary = transaction {
        runRecurring(); val month = YearMonth.now().toString(); val names = accountsMap().mapValues { it.value[Accounts.name] }
        val approved = Expenses.selectAll().where { Expenses.status eq "approved" }.filter { it[Expenses.date].startsWith(month) }
        ExpenseSummary(r2(approved.sumOf { it[Expenses.amountUsd] }), Expenses.selectAll().where { Expenses.status eq "pending" }.count().toInt(),
            approved.groupBy { it[Expenses.category] }.map { (k, v) -> PlRow(k, names[k].orEmpty(), r2(v.sumOf { it[Expenses.amountUsd] })) }.sortedByDescending { it.amount }.take(5))
    }

    private val SAFE_EXT = setOf("jpg", "jpeg", "png", "webp", "pdf")
    fun addExpense(r: ExpenseSave, actor: String, recurringId: String = ""): ExpenseDto = transaction {
        requireAccount(r.category, type = "expense"); requireAccount(r.paidFrom, money = true)
        if (r.description.isBlank()) throw PortalError("Write what the expense is for")
        if (r.amount <= 0) throw PortalError("Amount must be above 0")
        runCatching { LocalDate.parse(r.date) }.getOrNull() ?: throw PortalError("Enter a valid date")
        val eid = newId(); var file = ""
        if (r.receiptData.isNotBlank()) {
            val ext = r.receiptName.substringAfterLast('.', "").lowercase()
            if (ext !in SAFE_EXT) throw PortalError("Receipt must be a photo (JPG, PNG, WEBP) or a PDF")
            val bytes = runCatching { java.util.Base64.getDecoder().decode(r.receiptData.substringAfter("base64,")) }.getOrNull() ?: throw PortalError("Could not read the receipt file")
            if (bytes.size > 5 * 1024 * 1024) throw PortalError("Receipt is larger than 5 MB")
            file = "$eid.$ext"; File(receiptsDir, file).writeBytes(bytes)
        }
        val no = (Expenses.selectAll().maxOfOrNull { it[Expenses.no] } ?: 0) + 1
        Expenses.insert { it[id] = eid; it[Expenses.no] = no; it[category] = r.category; it[paidFrom] = r.paidFrom; it[description] = r.description.trim()
            it[amount] = r.amount; it[currency] = r.currency.uppercase(); it[amountUsd] = r2(usd(r.amount, r.currency)); it[date] = r.date
            it[payee] = r.payee.trim(); it[reference] = r.reference.trim(); it[receipt] = file; it[status] = "pending"
            it[createdBy] = actor; it[createdAt] = now(); it[Expenses.recurringId] = recurringId }
        Portal.audit(actor, "expense.add", null, "#$no ${r.description.take(80)} ${r.amount} ${r.currency}")
        expenses("all").first { it.id == eid }
    }

    /** A second person approves: the expense is posted (expense account up, money account down). */
    fun decide(id: String, approve: Boolean, reason: String, actor: String): ExpenseDto = transaction {
        val e = Expenses.selectAll().where { Expenses.id eq id }.firstOrNull() ?: throw PortalError("Expense not found")
        if (e[Expenses.status] != "pending") throw PortalError("This expense was already ${e[Expenses.status]}")
        if (e[Expenses.createdBy] == actor && e[Expenses.createdBy] != "system") throw PortalError("Someone else must approve an expense you entered")
        var entry = ""
        if (approve) {
            val date = openDate(e[Expenses.date]); val amt = e[Expenses.amountUsd]
            entry = post(date, "Expense #${e[Expenses.no]} · ${e[Expenses.description]}" + (if (e[Expenses.payee].isNotBlank()) " · ${e[Expenses.payee]}" else ""), "expense",
                listOf(LineDto(e[Expenses.category], debit = amt), LineDto(e[Expenses.paidFrom], credit = amt)), actor, "exp:$id")
        } else if (reason.isBlank()) throw PortalError("Write why it is rejected")
        Expenses.update({ Expenses.id eq id }) { it[status] = if (approve) "approved" else "rejected"; it[decidedBy] = actor; it[decidedAt] = now(); it[Expenses.reason] = reason; it[entryId] = entry }
        Portal.audit(actor, if (approve) "expense.approve" else "expense.reject", null, "#${e[Expenses.no]} ${e[Expenses.amount]} ${e[Expenses.currency]}")
        expenses("all").first { it.id == id }
    }

    fun receipt(id: String): Pair<File, String>? = transaction {
        val f = Expenses.selectAll().where { Expenses.id eq id }.firstOrNull()?.get(Expenses.receipt)?.takeIf { it.isNotBlank() } ?: return@transaction null
        File(receiptsDir, f).takeIf { it.exists() }?.let { it to f.substringAfterLast('.') }
    }

    // ---------------------------------------------------------------- monthly costs
    fun recurring(): List<RecurringDto> = transaction {
        val names = accountsMap().mapValues { it.value[Accounts.name] }
        RecurringCosts.selectAll().orderBy(RecurringCosts.name).map { RecurringDto(it[RecurringCosts.id], it[RecurringCosts.name], it[RecurringCosts.category], names[it[RecurringCosts.category]].orEmpty(),
            it[RecurringCosts.paidFrom], names[it[RecurringCosts.paidFrom]].orEmpty(), it[RecurringCosts.amount], it[RecurringCosts.currency], it[RecurringCosts.day],
            it[RecurringCosts.startMonth], it[RecurringCosts.payee], it[RecurringCosts.active], it[RecurringCosts.lastMonth]) }
    }
    fun saveRecurring(id: String?, r: RecurringSave, actor: String): List<RecurringDto> = transaction {
        requireAccount(r.category, type = "expense"); requireAccount(r.paidFrom, money = true)
        if (r.name.isBlank() || r.amount <= 0) throw PortalError("Enter a name and an amount above 0")
        val start = runCatching { YearMonth.parse(r.startMonth) }.getOrNull() ?: throw PortalError("Choose the starting month")
        val day = r.day.coerceIn(1, 28)
        if (id == null) RecurringCosts.insert { it[RecurringCosts.id] = newId(); it[name] = r.name.trim(); it[category] = r.category; it[paidFrom] = r.paidFrom; it[amount] = r.amount
            it[currency] = r.currency.uppercase(); it[RecurringCosts.day] = day; it[startMonth] = start.toString(); it[payee] = r.payee.trim(); it[createdBy] = actor }
        else RecurringCosts.update({ RecurringCosts.id eq id }) { it[name] = r.name.trim(); it[category] = r.category; it[paidFrom] = r.paidFrom; it[amount] = r.amount
            it[currency] = r.currency.uppercase(); it[RecurringCosts.day] = day; it[startMonth] = start.toString(); it[payee] = r.payee.trim() }
        Portal.audit(actor, "expense.recurring", null, r.name); runRecurring(); recurring()
    }
    fun toggleRecurring(id: String, actor: String): List<RecurringDto> = transaction {
        val r = RecurringCosts.selectAll().where { RecurringCosts.id eq id }.firstOrNull() ?: throw PortalError("Not found")
        RecurringCosts.update({ RecurringCosts.id eq id }) { it[active] = !r[RecurringCosts.active] }
        Portal.audit(actor, "expense.recurring_toggle", null, r[RecurringCosts.name]); recurring()
    }
    /** On or after the chosen day, this month's draft expense is created (once) and waits for approval. */
    fun runRecurring() = transaction {
        val today = LocalDate.now(); val month = YearMonth.now().toString()
        RecurringCosts.selectAll().where { RecurringCosts.active eq true }.forEach { r ->
            if (r[RecurringCosts.lastMonth] >= month || r[RecurringCosts.startMonth] > month || today.dayOfMonth < r[RecurringCosts.day]) return@forEach
            addExpense(ExpenseSave(r[RecurringCosts.category], r[RecurringCosts.paidFrom], "${r[RecurringCosts.name]} — ${YearMonth.now().month.name.lowercase().replaceFirstChar { it.uppercase() }} ${today.year}",
                r[RecurringCosts.amount], r[RecurringCosts.currency], YearMonth.now().atDay(r[RecurringCosts.day]).toString(), r[RecurringCosts.payee]), "system", r[RecurringCosts.id])
            RecurringCosts.update({ RecurringCosts.id eq r[RecurringCosts.id] }) { it[lastMonth] = month }
        }
    }
}
