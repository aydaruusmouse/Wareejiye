package com.hage.system.data

/** Phone-number format: stored and shown with a leading 0 (e.g. 0634411977); USSD (bundles, ZAAD refunds) dials this format too. */
object Phones {
    private fun digits(p: String) = p.filter { it.isDigit() }

    /** 634411977 / 252634411977 / +252 63 441 1977 → 0634411977. Anything else is returned unchanged. */
    fun local(p: String?): String {
        val raw = p?.trim().orEmpty()
        val d = digits(raw)
        val nine = when {
            d.length == 9 && d[0] != '0' -> d
            d.length == 10 && d[0] == '0' -> d.substring(1)
            d.length == 12 && d.startsWith("252") -> d.substring(3)
            else -> return raw
        }
        return "0$nine"
    }

    /** Number used in USSD (bundles, ZAAD refunds): the same 0-prefixed format as everywhere else. */
    fun dial(p: String): String = local(p)

    /** Rewrites every customer, customer package and blocked number to the 0-prefixed format. Idempotent. */
    suspend fun normalizeAll(db: HageRoomDatabase) {
        db.customerDao().getAll().forEach { c ->
            val phone = local(c.phone); val recharge = local(c.recharge_number)
            if (phone != c.phone || recharge != c.recharge_number) db.customerDao().upsert(c.copy(phone = phone, recharge_number = recharge))
        }
        db.customerPackageDao().getAll().forEach { p ->
            val s = local(p.sender)
            if (s != p.sender) db.customerPackageDao().upsert(p.copy(sender = s))
        }
        db.blockedDao().getAll().forEach { b ->
            val s = local(b.phone)
            if (s != b.phone) db.blockedDao().upsert(b.copy(phone = s))
        }
    }
}
