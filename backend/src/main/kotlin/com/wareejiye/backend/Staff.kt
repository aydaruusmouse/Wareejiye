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

/** One permission the portal checks. */
@Serializable data class PermDef(val key: String, val group: String, val label: String)
/** A role: a named set of permissions. "owner" always has every permission and cannot be edited. */
@Serializable data class RoleDef(val name: String, val label: String, val perms: List<String>, val builtIn: Boolean = false, val users: Int = 0)
@Serializable data class StaffRow(
    val id: String, val username: String, val fullName: String, val role: String, val active: Boolean,
    val createdAt: String, val lastLogin: String?, val twoStep: Boolean,
    /** Per-user overrides: permission key → "grant" | "deny". */
    val overrides: Map<String, String>, val effective: List<String>,
)
@Serializable data class StaffSave(
    val username: String = "", val fullName: String = "", val role: String = "staff",
    val password: String = "", val active: Boolean = true, val overrides: Map<String, String> = emptyMap(),
)
@Serializable data class RolesSave(val roles: List<RoleDef>)
@Serializable data class RolesDto(val roles: List<RoleDef>, val perms: List<PermDef>)
@Serializable data class MeDto(val name: String, val username: String, val role: String, val roleLabel: String, val two_step: String, val perms: List<String>)

/** Admin portal users, roles and permissions. */
object Staff {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private const val ROLES_KEY = "admin_roles"

    val PERMS = listOf(
        PermDef("dashboard.view", "Dashboard & reports", "See the dashboard"),
        PermDef("reports.view", "Dashboard & reports", "See reports"),
        PermDef("reports.export", "Dashboard & reports", "Download CSV / print"),
        PermDef("businesses.view", "Businesses", "See businesses, their orders and customers"),
        PermDef("businesses.add", "Businesses", "Add a business"),
        PermDef("businesses.edit", "Businesses", "Edit business details"),
        PermDef("businesses.suspend", "Businesses", "Suspend / activate a business"),
        PermDef("businesses.reset_password", "Businesses", "Reset a business's app password"),
        PermDef("businesses.devices", "Businesses", "Sign out a business's phone"),
        PermDef("businesses.referrer", "Businesses", "Set who referred a business"),
        PermDef("businesses.delete", "Businesses", "Delete a business"),
        PermDef("payments.view", "Payments", "See subscription payments"),
        PermDef("payments.add", "Payments", "Record a payment"),
        PermDef("payments.assign", "Payments", "Assign a payment to a business"),
        PermDef("payments.delete", "Payments", "Delete a payment"),
        PermDef("referrals.view", "Referrals", "See referrals and withdrawals"),
        PermDef("referrals.settings", "Referrals", "Change referral rewards and rules"),
        PermDef("referrals.payouts", "Referrals", "Pay or reject withdrawals"),
        PermDef("config.rate", "Configuration", "Change the dollar rate"),
        PermDef("config.merchant", "Configuration", "Change ZAAD / eDahab merchant numbers"),
        PermDef("config.prices", "Configuration", "Change renewal prices, grace and reminders"),
        PermDef("config.ussd", "Configuration", "Change the USSD steps of every business phone"),
        PermDef("plans.add", "Configuration", "Add a plan"),
        PermDef("plans.edit", "Configuration", "Edit a plan"),
        PermDef("expenses.view", "Company expenses", "See company expenses and monthly costs"),
        PermDef("expenses.add", "Company expenses", "Enter an expense or a monthly cost"),
        PermDef("expenses.approve", "Company expenses", "Approve or reject expenses (not your own)"),
        PermDef("accounting.view", "Accounting", "See the books, ledgers and statements"),
        PermDef("accounting.post", "Accounting", "Journal entries, transfers, reconciliation and cash-up"),
        PermDef("accounting.close", "Accounting", "Close a month (no more changes before it)"),
        PermDef("activity.view", "Activity", "See the activity log"),
        PermDef("users.view", "Administration", "See portal users and roles"),
        PermDef("users.add", "Administration", "Add a user"),
        PermDef("users.edit", "Administration", "Edit a user's role, permissions, or switch them off"),
        PermDef("users.password", "Administration", "Set another user's password"),
        PermDef("users.delete", "Administration", "Delete a user"),
        PermDef("roles.manage", "Administration", "Create and change roles"),
    )
    private val ALL = PERMS.map { it.key }

    /** Old combined permissions (before the split) → the separate permissions they stood for. */
    private val LEGACY = mapOf(
        "reports.view" to listOf("reports.view", "reports.export"),
        "businesses.edit" to listOf("businesses.add", "businesses.edit", "businesses.suspend", "businesses.reset_password", "businesses.devices", "businesses.referrer"),
        "payments.edit" to listOf("payments.add", "payments.assign"),
        "referrals.manage" to listOf("referrals.settings", "referrals.payouts"),
        "config.manage" to listOf("config.rate", "config.merchant", "config.prices"),
        "plans.manage" to listOf("plans.add", "plans.edit"),
        "users.manage" to listOf("users.view", "users.add", "users.edit", "users.password", "users.delete", "roles.manage"),
    )
    private const val SPLIT_MARK = "_split_v2"
    /** Saved lists from before the split are expanded once; new lists carry SPLIT_MARK. */
    private fun upgrade(perms: List<String>): List<String> =
        if (SPLIT_MARK in perms) perms - SPLIT_MARK else perms.flatMap { LEGACY[it] ?: listOf(it) }.distinct()
    private fun upgradeOverrides(o: Map<String, String>): Map<String, String> =
        if (o.containsKey(SPLIT_MARK)) o - SPLIT_MARK else o.flatMap { (k, v) -> (LEGACY[k] ?: listOf(k)).map { it to v } }.toMap()

    private val ADMIN_ONLY = listOf("users.add", "users.edit", "users.password", "users.delete", "roles.manage")
    private val DEFAULT_ROLES = listOf(
        RoleDef("owner", "Owner", ALL, true),
        RoleDef("admin", "Administrator", ALL - ADMIN_ONLY.toSet(), true),
        RoleDef("staff", "Staff", listOf("dashboard.view", "reports.view", "reports.export", "businesses.view", "businesses.add", "businesses.edit",
            "businesses.suspend", "businesses.reset_password", "businesses.devices", "businesses.referrer",
            "payments.view", "payments.add", "payments.assign", "referrals.view", "activity.view"), true),
        RoleDef("finance", "Finance", listOf("dashboard.view", "reports.view", "reports.export", "businesses.view", "payments.view",
            "payments.add", "payments.assign", "referrals.view", "referrals.settings", "referrals.payouts",
            "expenses.view", "expenses.add", "expenses.approve", "accounting.view", "accounting.post", "accounting.close"), true),
        RoleDef("viewer", "Viewer (read only)", listOf("dashboard.view", "reports.view", "businesses.view", "payments.view",
            "referrals.view", "activity.view", "expenses.view", "accounting.view"), true),
    )
    private fun newId() = UUID.randomUUID().toString()
    private fun now() = Instant.now().toString()

    // ---------------------------------------------------------------- roles

    fun roles(): List<RoleDef> = transaction {
        val saved = Settings.selectAll().where { Settings.key eq ROLES_KEY }.firstOrNull()?.get(Settings.value)
            ?.let { runCatching { json.decodeFromString<List<RoleDef>>(it) }.getOrNull() }?.map { it.copy(perms = upgrade(it.perms)) }
        val byName = (saved ?: emptyList()).associateBy { it.name }
        // Built-in roles always exist (their permissions can be changed, except owner); custom ones follow.
        val built = DEFAULT_ROLES.map { d -> if (d.name == "owner") d else byName[d.name]?.copy(label = d.label, builtIn = true) ?: d }
        val custom = (saved ?: emptyList()).filter { s -> DEFAULT_ROLES.none { it.name == s.name } }.map { it.copy(builtIn = false) }
        val counts = Admins.selectAll().groupBy { it[Admins.role] }.mapValues { it.value.size }
        (built + custom).map { r -> r.copy(perms = r.perms.filter { it in ALL }, users = counts[r.name] ?: 0) }
    }

    fun saveRoles(r: RolesSave, actor: String): List<RoleDef> = transaction {
        val names = mutableSetOf<String>()
        val clean = r.roles.filter { it.name != "owner" }.map { x ->
            val name = x.name.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "-").take(16)
            if (name.isBlank()) throw PortalError("Every role needs a name")
            if (!names.add(name)) throw PortalError("Two roles are called \"$name\"")
            x.copy(name = name, label = x.label.trim().ifBlank { name }.take(40), perms = x.perms.filter { it in ALL }.distinct(), users = 0)
        }
        val kept = clean.map { it.name }.toSet() + DEFAULT_ROLES.map { it.name }
        val inUse = Admins.selectAll().map { it[Admins.role] }.filter { it !in kept }
        if (inUse.isNotEmpty()) throw PortalError("Role \"${inUse.first()}\" still has users — move them to another role first")
        Settings.upsert { it[key] = ROLES_KEY; it[value] = json.encodeToString(clean.map { it.copy(perms = it.perms + SPLIT_MARK) }) }
        Portal.audit(actor, "roles.save", null, clean.joinToString { "${it.name}(${it.perms.size})" })
        roles()
    }

    // ---------------------------------------------------------------- permissions

    private fun overridesOf(row: ResultRow): Map<String, String> =
        row[Admins.permOverrides]?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }?.let(::upgradeOverrides) ?: emptyMap()

    private fun effective(role: String, overrides: Map<String, String>, roles: List<RoleDef>): List<String> {
        if (role == "owner") return ALL
        val base = roles.firstOrNull { it.name == role }?.perms?.toSet() ?: emptySet()
        return ALL.filter { p -> when (overrides[p]) { "grant" -> true; "deny" -> false; else -> p in base } }
    }

    /** Live permissions of a signed-in admin (empty when the user was removed or switched off). */
    fun permsOf(username: String): Set<String> = transaction {
        val row = Admins.selectAll().where { Admins.username eq username }.firstOrNull() ?: return@transaction emptySet()
        if (!row[Admins.active]) emptySet() else effective(row[Admins.role], overridesOf(row), roles()).toSet()
    }

    fun can(username: String, perm: String) = perm in permsOf(username)

    fun me(username: String): MeDto = transaction {
        val row = Admins.selectAll().where { Admins.username eq username }.first()
        val roles = roles()
        MeDto(row[Admins.fullName]?.takeIf { it.isNotBlank() } ?: username.replaceFirstChar { it.uppercase() }, username,
            row[Admins.role], roles.firstOrNull { it.name == row[Admins.role] }?.label ?: row[Admins.role],
            (row[Admins.totpSecret] != null).toString(), effective(row[Admins.role], overridesOf(row), roles))
    }

    /** Which permission an admin API call needs (null = any signed-in admin). */
    fun permFor(method: String, path: String): List<String>? {
        val p = path.substringAfter("/api/admin").trimEnd('/')
        val get = method == "GET"
        return when {
            p == "/me" || p.startsWith("/2fa") || p == "/password" || p == "/alerts" || p == "/signout-everywhere" -> null
            p == "/overview" || p == "/sales" -> listOf("dashboard.view")
            p == "/report" -> listOf("dashboard.view", "reports.view")
            // Add vs edit (plans) and which settings changed (renew-settings) are checked again in the route.
            p == "/plans" -> if (get) null else listOf("plans.add", "plans.edit")
            p == "/renew-settings" -> if (get) null else listOf("config.rate", "config.merchant", "config.prices")
            p == "/ussd-steps" -> if (get) null else listOf("config.ussd")
            p == "/roles" -> if (get) listOf("users.view") else listOf("roles.manage")
            p == "/users" -> if (get) listOf("users.view") else listOf("users.add")
            p.startsWith("/users/") -> when {
                p.endsWith("/password") -> listOf("users.password")
                method == "DELETE" -> listOf("users.delete")
                else -> listOf("users.edit")
            }
            p.startsWith("/businesses") -> when {
                get -> listOf("businesses.view")
                p.endsWith("/referrer") -> listOf("businesses.referrer")
                p.endsWith("/suspend") || p.endsWith("/activate") -> listOf("businesses.suspend")
                p.endsWith("/charge") -> listOf("payments.add")
                p.endsWith("/portal-on") || p.endsWith("/portal-off") -> listOf("businesses.edit")
                p.endsWith("/reset-password") -> listOf("businesses.reset_password")
                p.endsWith("/revoke") -> listOf("businesses.devices")
                method == "DELETE" -> listOf("businesses.delete")
                p == "/businesses" -> listOf("businesses.add")
                else -> listOf("businesses.edit")
            }
            p.startsWith("/payments") -> when {
                get -> listOf("payments.view", "businesses.view")
                method == "DELETE" -> listOf("payments.delete")
                p.endsWith("/assign") -> listOf("payments.assign")
                else -> listOf("payments.add")
            }
            p == "/audit" -> listOf("activity.view")
            p.startsWith("/acct/close") -> if (get) listOf("accounting.view") else listOf("accounting.close")
            p.startsWith("/acct") -> if (get) listOf("accounting.view") else listOf("accounting.post")
            p.startsWith("/expenses") -> when {
                get -> listOf("expenses.view")
                p.endsWith("/approve") || p.endsWith("/reject") -> listOf("expenses.approve")
                else -> listOf("expenses.add")
            }
            p.startsWith("/referrals/payouts") -> listOf("referrals.payouts")
            p.startsWith("/referrals") -> if (get) listOf("referrals.view") else listOf("referrals.settings")
            else -> listOf("roles.manage") // anything new is locked until mapped
        }
    }

    /** Which permission each renewal/configuration setting needs. */
    fun settingPerm(key: String) = when {
        key == "slsh_per_usd" -> "config.rate"
        key.startsWith("support_") -> "config.merchant"
        key.endsWith("_merchant") || key.endsWith("_ussd") -> "config.merchant"
        else -> "config.prices"
    }

    // ---------------------------------------------------------------- users

    fun list(): List<StaffRow> = transaction {
        val roles = roles()
        Admins.selectAll().orderBy(Admins.createdAt).map { r ->
            val ov = overridesOf(r)
            StaffRow(r[Admins.id], r[Admins.username], r[Admins.fullName].orEmpty(), r[Admins.role], r[Admins.active],
                r[Admins.createdAt], r[Admins.lastLogin], r[Admins.totpSecret] != null, ov, effective(r[Admins.role], ov, roles))
        }
    }

    private fun activeOwners() = Admins.selectAll().where { (Admins.role eq "owner") and (Admins.active eq true) }.count()

    private fun checkRole(role: String, actor: String) {
        if (roles().none { it.name == role }) throw PortalError("Unknown role")
        if (role == "owner" && Admins.selectAll().where { Admins.username eq actor }.first()[Admins.role] != "owner")
            throw PortalError("Only an owner can make another owner")
    }

    fun create(s: StaffSave, actor: String): StaffRow = transaction {
        val u = s.username.trim().lowercase()
        if (!Regex("[a-z0-9._-]{3,32}").matches(u)) throw PortalError("Username: 3–32 letters, numbers, dot, dash or underscore")
        if (Admins.selectAll().where { Admins.username eq u }.any()) throw PortalError("That username is taken")
        checkRole(s.role, actor)
        LoginGuard.checkPassword(s.password)
        Admins.insert {
            it[id] = newId(); it[username] = u; it[fullName] = s.fullName.trim().take(64)
            it[passwordHash] = BCrypt.hashpw(s.password, BCrypt.gensalt()); it[role] = s.role; it[createdAt] = now()
            it[active] = s.active; it[permOverrides] = json.encodeToString(cleanOverrides(s.overrides) + (SPLIT_MARK to "grant"))
        }
        Portal.audit(actor, "user.create", null, "$u as ${s.role}")
        list().first { it.username == u }
    }

    private fun cleanOverrides(o: Map<String, String>) = o.filter { (k, v) -> k in ALL && (v == "grant" || v == "deny") }

    fun update(id: String, s: StaffSave, actor: String): StaffRow = transaction {
        val row = Admins.selectAll().where { Admins.id eq id }.firstOrNull() ?: throw PortalError("User not found")
        val self = row[Admins.username] == actor
        if (row[Admins.role] == "owner" && Admins.selectAll().where { Admins.username eq actor }.first()[Admins.role] != "owner")
            throw PortalError("Only an owner can change an owner")
        if (s.role != row[Admins.role]) checkRole(s.role, actor)
        if (self && (s.role != row[Admins.role] || !s.active)) throw PortalError("You cannot change your own role or switch yourself off")
        val losingOwner = row[Admins.role] == "owner" && row[Admins.active] && (s.role != "owner" || !s.active)
        if (losingOwner && activeOwners() <= 1) throw PortalError("Keep at least one active owner")
        Admins.update({ Admins.id eq id }) {
            it[fullName] = s.fullName.trim().take(64); it[role] = s.role; it[active] = s.active
            it[permOverrides] = json.encodeToString(cleanOverrides(s.overrides) + (SPLIT_MARK to "grant"))
        }
        if (!s.active) Sessions.revoke("admin", row[Admins.username])
        if (s.role != row[Admins.role]) Alerts.raise(actor, "role_change", "${row[Admins.username]}: ${row[Admins.role]} → ${s.role}")
        Portal.audit(actor, "user.update", null, "${row[Admins.username]}: ${s.role}${if (s.active) "" else ", off"}, ${cleanOverrides(s.overrides).size} overrides")
        list().first { it.id == id }
    }

    fun setPassword(id: String, password: String, actor: String) = transaction {
        val row = Admins.selectAll().where { Admins.id eq id }.firstOrNull() ?: throw PortalError("User not found")
        if (row[Admins.role] == "owner" && row[Admins.username] != actor &&
            Admins.selectAll().where { Admins.username eq actor }.first()[Admins.role] != "owner")
            throw PortalError("Only an owner can change an owner's password")
        LoginGuard.checkPassword(password)
        Admins.update({ Admins.id eq id }) { it[passwordHash] = BCrypt.hashpw(password, BCrypt.gensalt()) }
        Sessions.revoke("admin", row[Admins.username])
        Portal.audit(actor, "user.password", null, row[Admins.username])
        mapOf("ok" to true)
    }

    /** Signed-in admin changes their own password (needs the current one). */
    fun changeOwnPassword(actor: String, current: String, new: String) = transaction {
        val row = Admins.selectAll().where { Admins.username eq actor }.first()
        if (!BCrypt.checkpw(current, row[Admins.passwordHash])) throw PortalError("Current password is wrong")
        LoginGuard.checkPassword(new)
        Admins.update({ Admins.username eq actor }) { it[passwordHash] = BCrypt.hashpw(new, BCrypt.gensalt()) }
        Sessions.revoke("admin", actor)
        Portal.audit(actor, "user.password", null, "own")
        mapOf("ok" to true)
    }

    fun delete(id: String, actor: String) = transaction {
        val row = Admins.selectAll().where { Admins.id eq id }.firstOrNull() ?: throw PortalError("User not found")
        if (row[Admins.username] == actor) throw PortalError("You cannot delete yourself")
        if (row[Admins.role] == "owner") {
            if (Admins.selectAll().where { Admins.username eq actor }.first()[Admins.role] != "owner") throw PortalError("Only an owner can delete an owner")
            if (row[Admins.active] && activeOwners() <= 1) throw PortalError("Keep at least one active owner")
        }
        Admins.deleteWhere { Admins.id eq id }
        Sessions.revoke("admin", row[Admins.username]); Alerts.raise(actor, "user_deleted", row[Admins.username])
        Portal.audit(actor, "user.delete", null, row[Admins.username])
        mapOf("ok" to true)
    }

    fun touchLogin(username: String) = transaction { Admins.update({ Admins.username eq username }) { it[lastLogin] = now() } }
}
