package com.wareejiye.backend

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction
import org.mindrot.jbcrypt.BCrypt
import java.time.Instant
import java.util.UUID

/*
 * Business portal (/business): each business signs in with its own users, roles and permissions,
 * separate from the Wareejiye admin portal.
 *  - The business owner signs in with the same username/password as the phone app (role "owner").
 *  - The owner (or anyone allowed) creates staff users and roles for that business only.
 *  - Customer changes and "send bundle" requests become commands; the business phone picks them up,
 *    applies them (only the phone can dial USSD) and reports back.
 */

object BizUsers : Table("biz_users") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val username = varchar("username", 64).uniqueIndex()
    val fullName = varchar("full_name", 64).default("")
    val passwordHash = varchar("password_hash", 100)
    val role = varchar("role", 16)
    val active = bool("active").default(true)
    val permOverrides = text("perm_overrides").nullable()
    val createdAt = varchar("created_at", 40)
    val lastLogin = varchar("last_login", 40).nullable()
    override val primaryKey = PrimaryKey(id)
}

/** Work for the business phone: customer.save, bundle.send. */
object BizCommands : Table("biz_commands") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val type = varchar("type", 32)
    val payload = text("payload")
    val status = varchar("status", 16)          // queued | sent | done | failed | cancelled
    val result = text("result").default("")
    val createdBy = varchar("created_by", 64)
    val createdAt = varchar("created_at", 40)
    val updatedAt = varchar("updated_at", 40)
    override val primaryKey = PrimaryKey(id)
}

@Serializable data class BizMe(val name: String, val username: String, val role: String, val roleLabel: String,
                               val businessId: String, val business: String, val perms: List<String>)
@Serializable data class BizUserRow(val id: String, val username: String, val fullName: String, val role: String, val active: Boolean,
                                    val owner: Boolean, val createdAt: String, val lastLogin: String?,
                                    val overrides: Map<String, String>, val effective: List<String>)
@Serializable data class BizRolesDto(val roles: List<RoleDef>, val perms: List<PermDef>)
@Serializable data class BizCustomerSave(val phone: String = "", val name: String = "", val recharge: String = "",
                                         val category: String = "", val notes: String = "")
@Serializable data class BizSendBundle(val phone: String = "", val recharge: String = "", val packageId: String = "", val note: String = "")
@Serializable data class BizCommandRow(val id: String, val type: String, val payload: Map<String, String>, val status: String,
                                       val result: String, val createdBy: String, val createdAt: String, val updatedAt: String)
@Serializable data class BizCustomerRow(val phone: String, val name: String, val recharge: String, val status: String,
                                        val notes: String, val createdAt: String, val orders: Int, val lastOrder: String?, val category: String)
@Serializable data class BizOrderRow(val id: String, val sender: String, val recharge: String, val service: String, val price: Double,
                                     val status: String, val failure: String, val createdAt: String)
@Serializable data class BizPackageRow(val id: String, val service: String, val provider: String, val amount: Double, val dataCost: Double)
@Serializable data class BizSummary(val business: String, val status: String, val expiresAt: String, val customers: Int,
                                    val ordersToday: Int, val salesToday: Double, val successToday: Int, val failedToday: Int,
                                    val pendingCommands: Int, val phoneLastSeen: String?)
@Serializable data class AppCommandResult(val status: String = "done", val result: String = "")

object BizPortal {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun newId() = UUID.randomUUID().toString()
    private fun now() = Instant.now().toString()

    val PERMS = listOf(
        PermDef("dashboard.view", "Dashboard", "See the dashboard"),
        PermDef("customers.view", "Customers", "See customers"),
        PermDef("customers.add", "Customers", "Register a new customer"),
        PermDef("customers.edit", "Customers", "Edit a customer"),
        PermDef("customers.export", "Customers", "Download customers (CSV)"),
        PermDef("orders.view", "Orders", "See orders"),
        PermDef("bundles.send", "Orders", "Send a bundle to a customer"),
        PermDef("requests.cancel", "Orders", "Cancel a request the phone has not picked up"),
        PermDef("packages.view", "Packages", "See packages and prices"),
        PermDef("users.view", "Team", "See team users and roles"),
        PermDef("users.add", "Team", "Add a team user"),
        PermDef("users.edit", "Team", "Edit a user's role and permissions, block or unblock them"),
        PermDef("users.password", "Team", "Set another user's password"),
        PermDef("roles.manage", "Team", "Create and change roles"),
    )
    private val ALL = PERMS.map { it.key }
    private val DEFAULT_ROLES = listOf(
        RoleDef("owner", "Owner", ALL, true),
        RoleDef("manager", "Manager", ALL - listOf("roles.manage"), true),
        RoleDef("cashier", "Cashier", listOf("dashboard.view", "customers.view", "customers.add", "orders.view", "bundles.send", "packages.view"), true),
        RoleDef("viewer", "Viewer (read only)", listOf("dashboard.view", "customers.view", "orders.view", "packages.view"), true),
    )
    private fun rolesKey(biz: String) = "biz_roles:$biz"

    // ------------------------------------------------------------------ sign in

    /** Owner = the business's app login; staff = users the business created. Returns (businessId, username, role). */
    fun login(username: String, password: String): Triple<String, String, String>? = transaction {
        val u = username.trim().lowercase()
        val staff = BizUsers.selectAll().where { BizUsers.username eq u }.firstOrNull()
        val (biz, role) = if (staff != null) {
            if (!staff[BizUsers.active] || !BCrypt.checkpw(password, staff[BizUsers.passwordHash])) return@transaction null
            BizUsers.update({ BizUsers.id eq staff[BizUsers.id] }) { it[lastLogin] = now() }
            staff[BizUsers.businessId] to staff[BizUsers.role]
        } else {
            val app = AppUsers.selectAll().where { AppUsers.username eq u }.firstOrNull() ?: return@transaction null
            if (!BCrypt.checkpw(password, app[AppUsers.passwordHash])) return@transaction null
            app[AppUsers.businessId] to "owner"
        }
        val b = Businesses.selectAll().where { Businesses.id eq biz }.firstOrNull() ?: return@transaction null
        if (b[Businesses.status] == "suspended") throw PortalError("This business is suspended — contact Wareejiye")
        if (!b[Businesses.portalAccess]) throw PortalError("The business portal is not switched on for this business — ask Wareejiye")
        Triple(biz, u, role)
    }

    private fun isOwner(biz: String, username: String) =
        AppUsers.selectAll().where { (AppUsers.username eq username) and (AppUsers.businessId eq biz) }.any()

    // ------------------------------------------------------------------ roles & permissions

    fun roles(biz: String): List<RoleDef> = transaction {
        val saved = Settings.selectAll().where { Settings.key eq rolesKey(biz) }.firstOrNull()?.get(Settings.value)
            ?.let { runCatching { json.decodeFromString<List<RoleDef>>(it) }.getOrNull() } ?: emptyList()
        val byName = saved.associateBy { it.name }
        val built = DEFAULT_ROLES.map { d -> if (d.name == "owner") d else byName[d.name]?.copy(label = d.label, builtIn = true) ?: d }
        val custom = saved.filter { s -> DEFAULT_ROLES.none { it.name == s.name } }.map { it.copy(builtIn = false) }
        val counts = BizUsers.selectAll().where { BizUsers.businessId eq biz }.groupBy { it[BizUsers.role] }.mapValues { it.value.size }
        (built + custom).map { r -> r.copy(perms = r.perms.filter { it in ALL }, users = (counts[r.name] ?: 0) + if (r.name == "owner") 1 else 0) }
    }

    fun saveRoles(biz: String, r: RolesSave, actor: String): List<RoleDef> = transaction {
        val names = mutableSetOf<String>()
        val clean = r.roles.filter { it.name != "owner" }.map { x ->
            val name = x.name.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "-").take(16)
            if (name.isBlank()) throw PortalError("Every role needs a name")
            if (!names.add(name)) throw PortalError("Two roles are called \"$name\"")
            x.copy(name = name, label = x.label.trim().ifBlank { name }.take(40), perms = x.perms.filter { it in ALL }.distinct(), users = 0)
        }
        val kept = clean.map { it.name }.toSet() + DEFAULT_ROLES.map { it.name }
        BizUsers.selectAll().where { BizUsers.businessId eq biz }.map { it[BizUsers.role] }.firstOrNull { it !in kept }
            ?.let { throw PortalError("Role \"$it\" still has users — move them to another role first") }
        Settings.upsert { it[key] = rolesKey(biz); it[value] = json.encodeToString(clean) }
        Portal.audit("biz:$actor", "biz.roles.save", biz, clean.joinToString { it.name })
        roles(biz)
    }

    private fun overridesOf(row: ResultRow): Map<String, String> =
        row[BizUsers.permOverrides]?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() } ?: emptyMap()

    private fun effective(role: String, ov: Map<String, String>, roles: List<RoleDef>): List<String> {
        if (role == "owner") return ALL
        val base = roles.firstOrNull { it.name == role }?.perms?.toSet() ?: emptySet()
        return ALL.filter { p -> when (ov[p]) { "grant" -> true; "deny" -> false; else -> p in base } }
    }

    /** Live permissions; empty when the user was removed / switched off or the business is suspended. */
    fun permsOf(biz: String, username: String): Set<String> = transaction {
        val b = Businesses.selectAll().where { Businesses.id eq biz }.firstOrNull() ?: return@transaction emptySet()
        if (b[Businesses.status] == "suspended" || !b[Businesses.portalAccess]) return@transaction emptySet()
        if (isOwner(biz, username)) return@transaction ALL.toSet()
        val row = BizUsers.selectAll().where { (BizUsers.username eq username) and (BizUsers.businessId eq biz) }.firstOrNull()
            ?: return@transaction emptySet()
        if (!row[BizUsers.active]) emptySet() else effective(row[BizUsers.role], overridesOf(row), roles(biz)).toSet()
    }

    fun me(biz: String, username: String): BizMe = transaction {
        val b = Businesses.selectAll().where { Businesses.id eq biz }.first()
        val row = BizUsers.selectAll().where { BizUsers.username eq username }.firstOrNull()
        val role = if (isOwner(biz, username)) "owner" else row?.get(BizUsers.role) ?: "viewer"
        val name = row?.get(BizUsers.fullName)?.takeIf { it.isNotBlank() } ?: b[Businesses.ownerName].takeIf { role == "owner" && it.isNotBlank() } ?: username
        BizMe(name, username, role, roles(biz).firstOrNull { it.name == role }?.label ?: role, biz, b[Businesses.name], permsOf(biz, username).toList())
    }

    fun permFor(method: String, path: String): List<String>? {
        val p = path.substringAfter("/api/biz").trimEnd('/')
        val get = method == "GET"
        return when {
            p == "/me" || p == "/password" -> null
            p == "/summary" -> listOf("dashboard.view")
            p == "/customers" -> if (get) listOf("customers.view") else listOf("customers.add")
            p.startsWith("/customers/") -> listOf("customers.edit")
            p == "/orders" -> listOf("orders.view")
            p == "/packages" -> listOf("packages.view", "bundles.send")
            p == "/bundles/send" -> listOf("bundles.send")
            p == "/requests" -> listOf("orders.view", "customers.view")
            p.startsWith("/requests/") -> listOf("requests.cancel")
            p == "/roles" -> if (get) listOf("users.view") else listOf("roles.manage")
            p == "/users" -> if (get) listOf("users.view") else listOf("users.add")
            p.startsWith("/users/") -> when {
                p.endsWith("/password") -> listOf("users.password")
                method == "DELETE" -> listOf("roles.manage") // team users are blocked, never deleted
                else -> listOf("users.edit")
            }
            else -> listOf("roles.manage")
        }
    }

    // ------------------------------------------------------------------ team users

    fun users(biz: String): List<BizUserRow> = transaction {
        val roles = roles(biz)
        val owners = AppUsers.selectAll().where { AppUsers.businessId eq biz }.map { a ->
            BizUserRow(a[AppUsers.id], a[AppUsers.username], Businesses.selectAll().where { Businesses.id eq biz }.first()[Businesses.ownerName],
                "owner", true, true, "", null, emptyMap(), ALL)
        }
        owners + BizUsers.selectAll().where { BizUsers.businessId eq biz }.orderBy(BizUsers.createdAt).map { r ->
            val ov = overridesOf(r)
            BizUserRow(r[BizUsers.id], r[BizUsers.username], r[BizUsers.fullName], r[BizUsers.role], r[BizUsers.active], false,
                r[BizUsers.createdAt], r[BizUsers.lastLogin], ov, effective(r[BizUsers.role], ov, roles))
        }
    }

    private fun cleanOverrides(o: Map<String, String>) = o.filter { (k, v) -> k in ALL && (v == "grant" || v == "deny") }
    private fun staffRow(biz: String, id: String) =
        BizUsers.selectAll().where { (BizUsers.id eq id) and (BizUsers.businessId eq biz) }.firstOrNull() ?: throw PortalError("User not found")

    fun createUser(biz: String, s: StaffSave, actor: String): List<BizUserRow> = transaction {
        val u = s.username.trim().lowercase()
        if (!Regex("[a-z0-9._-]{3,32}").matches(u)) throw PortalError("Username: 3–32 letters, numbers, dot, dash or underscore")
        if (BizUsers.selectAll().where { BizUsers.username eq u }.any() || AppUsers.selectAll().where { AppUsers.username eq u }.any())
            throw PortalError("That username is taken")
        if (s.role == "owner" || roles(biz).none { it.name == s.role }) throw PortalError("Choose a role")
        LoginGuard.checkPassword(s.password)
        BizUsers.insert {
            it[id] = newId(); it[businessId] = biz; it[username] = u; it[fullName] = s.fullName.trim().take(64)
            it[passwordHash] = BCrypt.hashpw(s.password, BCrypt.gensalt()); it[role] = s.role; it[active] = true
            it[permOverrides] = json.encodeToString(cleanOverrides(s.overrides)); it[createdAt] = now()
        }
        Portal.audit("biz:$actor", "biz.user.create", biz, "$u as ${s.role}")
        users(biz)
    }

    fun updateUser(biz: String, id: String, s: StaffSave, actor: String): List<BizUserRow> = transaction {
        val row = staffRow(biz, id)
        if (row[BizUsers.username] == actor && (s.role != row[BizUsers.role] || !s.active)) throw PortalError("You cannot change your own role or switch yourself off")
        if (s.role == "owner" || roles(biz).none { it.name == s.role }) throw PortalError("Choose a role")
        BizUsers.update({ BizUsers.id eq id }) {
            it[fullName] = s.fullName.trim().take(64); it[role] = s.role; it[active] = s.active
            it[permOverrides] = json.encodeToString(cleanOverrides(s.overrides))
        }
        if (!s.active) Sessions.revoke("biz", row[BizUsers.username])
        Portal.audit("biz:$actor", "biz.user.update", biz, "${row[BizUsers.username]}: ${s.role}${if (s.active) "" else ", off"}")
        users(biz)
    }

    fun setPassword(biz: String, id: String, password: String, actor: String) = transaction {
        val row = staffRow(biz, id); LoginGuard.checkPassword(password)
        BizUsers.update({ BizUsers.id eq id }) { it[passwordHash] = BCrypt.hashpw(password, BCrypt.gensalt()) }
        Sessions.revoke("biz", row[BizUsers.username])
        Portal.audit("biz:$actor", "biz.user.password", biz, row[BizUsers.username]); mapOf("ok" to true)
    }

    fun changeOwnPassword(biz: String, actor: String, current: String, new: String) = transaction {
        val row = BizUsers.selectAll().where { BizUsers.username eq actor }.firstOrNull()
            ?: throw PortalError("The owner's password is the phone app password — change it in the app")
        if (!BCrypt.checkpw(current, row[BizUsers.passwordHash])) throw PortalError("Current password is wrong")
        LoginGuard.checkPassword(new)
        BizUsers.update({ BizUsers.id eq row[BizUsers.id] }) { it[passwordHash] = BCrypt.hashpw(new, BCrypt.gensalt()) }
        Sessions.revoke("biz", actor)
        Portal.audit("biz:$actor", "biz.user.password", biz, "own"); mapOf("ok" to true)
    }

    // ------------------------------------------------------------------ data (copies synced from the phone)

    private fun phoneOk(p: String) = p.filter(Char::isDigit).removePrefix("252").let { if (it.length in 7..10) it else throw PortalError("Enter a valid phone number") }

    fun summary(biz: String): BizSummary = transaction {
        val b = Businesses.selectAll().where { Businesses.id eq biz }.first()
        val today = java.time.LocalDate.now().toString()
        val tx = Transactions.selectAll().where { (Transactions.businessId eq biz) and (Transactions.createdAt greaterEq today) }.toList()
        val ok = tx.filter { it[Transactions.status].equals("Success", true) || it[Transactions.status].equals("Delivered", true) }
        BizSummary(b[Businesses.name], b[Businesses.status], b[Businesses.expiresAt],
            Customers.selectAll().where { Customers.businessId eq biz }.count().toInt(), tx.size, ok.sumOf { it[Transactions.price] }, ok.size,
            tx.count { it[Transactions.status].contains("fail", true) },
            BizCommands.selectAll().where { (BizCommands.businessId eq biz) and (BizCommands.status inList listOf("queued", "sent")) }.count().toInt(),
            Devices.selectAll().where { Devices.businessId eq biz }.mapNotNull { it[Devices.lastSync] }.maxOrNull())
    }

    fun customers(biz: String): List<BizCustomerRow> = transaction {
        val orders = Transactions.selectAll().where { Transactions.businessId eq biz }.groupBy { it[Transactions.sender] }
        val cats = CustomerPackages.selectAll().where { (CustomerPackages.businessId eq biz) and (CustomerPackages.enabled eq true) }
            .groupBy { it[CustomerPackages.sender] }
        Customers.selectAll().where { Customers.businessId eq biz }.orderBy(Customers.createdAt, SortOrder.DESC).map { c ->
            val o = orders[c[Customers.phone]].orEmpty()
            BizCustomerRow(c[Customers.phone], c[Customers.name].orEmpty(), c[Customers.recharge], c[Customers.status], c[Customers.notes],
                c[Customers.createdAt], o.size, o.maxOfOrNull { it[Transactions.createdAt] },
                cats[c[Customers.phone]]?.map { it[CustomerPackages.service] }?.distinct()?.joinToString().orEmpty())
        }
    }

    fun orders(biz: String, limit: Int = 500): List<BizOrderRow> = transaction {
        Transactions.selectAll().where { Transactions.businessId eq biz }.orderBy(Transactions.createdAt, SortOrder.DESC).limit(limit).map {
            BizOrderRow(it[Transactions.id], it[Transactions.sender], it[Transactions.recharge], it[Transactions.service], it[Transactions.price],
                it[Transactions.status], it[Transactions.failureReason].orEmpty(), it[Transactions.createdAt])
        }
    }

    fun packages(biz: String): List<BizPackageRow> = transaction {
        Packages.selectAll().where { (Packages.businessId eq biz) and (Packages.enabled eq true) }.orderBy(Packages.amount).map {
            BizPackageRow(it[Packages.id], it[Packages.service], it[Packages.provider], it[Packages.amount], it[Packages.dataCost])
        }
    }

    // ------------------------------------------------------------------ requests for the phone

    private fun queue(biz: String, type: String, payload: Map<String, String>, actor: String): BizCommandRow = transaction {
        val id = newId(); val t = now()
        BizCommands.insert {
            it[BizCommands.id] = id; it[businessId] = biz; it[BizCommands.type] = type; it[BizCommands.payload] = json.encodeToString(payload)
            it[status] = "queued"; it[createdBy] = actor; it[createdAt] = t; it[updatedAt] = t
        }
        Portal.audit("biz:$actor", "biz.$type", biz, payload.entries.joinToString { "${it.key}=${it.value}" })
        BizCommandRow(id, type, payload, "queued", "", actor, t, t)
    }

    fun saveCustomer(biz: String, c: BizCustomerSave, actor: String, isNew: Boolean): BizCommandRow {
        val phone = phoneOk(c.phone)
        val recharge = if (c.recharge.isBlank()) phone else phoneOk(c.recharge)
        if (isNew && transaction { Customers.selectAll().where { (Customers.businessId eq biz) and (Customers.phone eq phone) }.any() })
            throw PortalError("This customer is already registered")
        return queue(biz, "customer.save", mapOf("phone" to phone, "name" to c.name.trim().take(80), "recharge" to recharge,
            "category" to c.category.trim(), "notes" to c.notes.trim().take(300)), actor)
    }

    fun sendBundle(biz: String, s: BizSendBundle, actor: String): BizCommandRow {
        val phone = phoneOk(s.phone); val recharge = if (s.recharge.isBlank()) phone else phoneOk(s.recharge)
        val pkg = transaction { Packages.selectAll().where { (Packages.id eq s.packageId) and (Packages.businessId eq biz) }.firstOrNull() }
            ?: throw PortalError("Choose a package")
        return queue(biz, "bundle.send", mapOf("phone" to phone, "recharge" to recharge, "package_id" to s.packageId,
            "service" to pkg[Packages.service], "amount" to pkg[Packages.amount].toString(), "note" to s.note.trim().take(200)), actor)
    }

    private fun rowOf(it: ResultRow) = BizCommandRow(it[BizCommands.id], it[BizCommands.type],
        runCatching { json.decodeFromString<Map<String, String>>(it[BizCommands.payload]) }.getOrDefault(emptyMap()),
        it[BizCommands.status], it[BizCommands.result], it[BizCommands.createdBy], it[BizCommands.createdAt], it[BizCommands.updatedAt])

    fun requests(biz: String): List<BizCommandRow> = transaction {
        BizCommands.selectAll().where { BizCommands.businessId eq biz }.orderBy(BizCommands.createdAt, SortOrder.DESC).limit(300).map(::rowOf)
    }

    fun cancel(biz: String, id: String, actor: String) = transaction {
        val n = BizCommands.update({ (BizCommands.id eq id) and (BizCommands.businessId eq biz) and (BizCommands.status eq "queued") }) {
            it[status] = "cancelled"; it[updatedAt] = now()
        }
        if (n == 0) throw PortalError("Only requests the phone has not picked up can be cancelled")
        Portal.audit("biz:$actor", "biz.request.cancel", biz, id); mapOf("ok" to true)
    }

    // ------------------------------------------------------------------ the phone's side

    /** The phone asks for work: queued requests are handed out once (status → sent). */
    fun pull(biz: String): List<BizCommandRow> = transaction {
        val rows = BizCommands.selectAll().where { (BizCommands.businessId eq biz) and (BizCommands.status eq "queued") }
            .orderBy(BizCommands.createdAt).limit(20).map(::rowOf)
        if (rows.isNotEmpty()) BizCommands.update({ BizCommands.id inList rows.map { it.id } }) { it[status] = "sent"; it[updatedAt] = now() }
        rows.map { it.copy(status = "sent") }
    }

    fun report(biz: String, id: String, r: AppCommandResult) = transaction {
        val st = if (r.status == "failed") "failed" else "done"
        BizCommands.update({ (BizCommands.id eq id) and (BizCommands.businessId eq biz) }) { it[status] = st; it[result] = r.result.take(500); it[updatedAt] = now() }
        mapOf("ok" to true)
    }

    /** Requests handed to a phone that never answered go back to the queue after 10 minutes. */
    fun requeueStale() = transaction {
        val cutoff = Instant.now().minusSeconds(600).toString()
        BizCommands.update({ (BizCommands.status eq "sent") and (BizCommands.updatedAt less cutoff) }) { it[status] = "queued" }
    }
}
