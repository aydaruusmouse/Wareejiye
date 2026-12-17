package com.wareejiye.backend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.principal
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.callloging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.util.Date

const val ADMIN_COOKIE = "hage_admin"
const val BIZ_COOKIE = "tt_business"

fun main(args: Array<String>) {
    val cfg = Config.load()
    if (args.firstOrNull() == "decrypt-backup" && args.size == 3) { Backups.decryptFile(cfg, args[1], args[2]); return }
    Db.init(cfg)
    Backups.lockDownDataDir()
    Backups.schedule(cfg)
    Portal.bootstrap(cfg)
    println("==> Wareejiye admin portal on http://localhost:${cfg.port}  (owner login: ${cfg.ownerUser})")
    embeddedServer(Netty, port = cfg.port, host = "0.0.0.0") { module(cfg) }.start(wait = true)
}

private fun ApplicationCall.actor() = principal<JWTPrincipal>()?.subject ?: "admin"
private fun ApplicationCall.role() = principal<JWTPrincipal>()?.getClaim("role", String::class) ?: "staff"

/** Inclusive local-date range from ?from=&to=, defaulting to today. */
private fun ApplicationCall.period(): Pair<LocalDate, LocalDate> {
    val today = LocalDate.now()
    val f = parameters["from"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
    val t = parameters["to"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: f
    return f to t
}

fun Application.module(cfg: Config) {
    val algorithm = Algorithm.HMAC256(cfg.jwtSecret)
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; encodeDefaults = true }) }
    install(CallLogging)
    install(StatusPages) {
        exception<PortalError> { call, e -> call.respond(HttpStatusCode.BadRequest, mapOf("error" to e.message)) }
        exception<IllegalArgumentException> { call, e -> call.respond(HttpStatusCode.BadRequest, mapOf("error" to e.message)) }
        exception<StepUpNeeded> { call, e -> call.respond(HttpStatusCode.Forbidden, mapOf("error" to e.message, "need_password" to "true")) }
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Request failed", e)
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to "Server error"))
        }
    }
    securityHeaders()
    install(Authentication) {
        jwt("admin") {
            verifier(JWT.require(algorithm).withIssuer("hage-admin").build())
            // The portal sends the token in an HttpOnly cookie (page scripts cannot read it); a Bearer header still works.
            authHeader { call ->
                call.request.cookies[ADMIN_COOKIE]?.let { io.ktor.http.auth.HttpAuthHeader.Single("Bearer", it) }
                    ?: call.request.headers["Authorization"]?.let { h -> runCatching { io.ktor.http.auth.parseAuthorizationHeader(h) }.getOrNull() }
            }
            validate { cred -> JWTPrincipal(cred.payload).takeIf { cred.payload.subject != null && Sessions.valid("admin", it) } }
        }
        // Business portal (/business): its own cookie and issuer, so admin and business sessions never mix.
        jwt("biz") {
            verifier(JWT.require(algorithm).withIssuer("tt-business").build())
            authHeader { call -> call.request.cookies[BIZ_COOKIE]?.let { io.ktor.http.auth.HttpAuthHeader.Single("Bearer", it) } }
            validate { cred -> JWTPrincipal(cred.payload).takeIf { cred.payload.subject != null && cred.payload.getClaim("biz").asString() != null && Sessions.valid("biz", it) } }
            challenge { _, _ -> call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out")) }
        }
    }

    routing {
        staticResources("/", "static", index = "index.html")
        get("/api/health") { call.respond(mapOf("ok" to true)) }

        // ======================= Business phones =======================
        post("/api/app/login") {
            val r = call.receive<AppLoginRequest>()
            val ip = NetRules.clientIp(call)
            LoginGuard.check("app", r.username, ip)
            val res = try { Portal.appLogin(r.username, r.password, r.deviceName) }
                catch (e: PortalError) { LoginGuard.failed("app", r.username, ip); throw e }
            LoginGuard.succeeded("app", r.username)
            call.respond(res)
        }
        post("/api/app/signup") {
            val r = call.receive<SignupRequest>()
            call.respond(Portal.signup(r))
        }
        post("/api/app/sync") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, deviceId) = Portal.deviceBusiness(bearer)
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            call.respond(Portal.sync(businessId, deviceId, call.receive()))
        }

        post("/api/app/change-password") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, _) = Portal.deviceBusiness(bearer)
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            val r = call.receive<ChangePasswordRequest>()
            call.respond(Portal.changePassword(businessId, r.current, r.new))
        }

        get("/api/app/referral") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, _) = Portal.deviceBusiness(bearer)
                ?: return@get call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            call.respond(Referral.mine(businessId))
        }
        post("/api/app/referral/payout") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, _) = Portal.deviceBusiness(bearer)
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            call.respond(Referral.requestPayout(businessId, call.receive()))
        }

        post("/api/app/payment-claim") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, _) = Portal.deviceBusiness(bearer)
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            call.respond(Portal.paymentClaim(businessId, call.receive()))
        }

        // The business phone picks up work from the business portal and reports the result.
        get("/api/app/commands") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, _) = Portal.deviceBusiness(bearer)
                ?: return@get call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            BizPortal.requeueStale(); call.respond(BizPortal.pull(businessId))
        }
        post("/api/app/commands/{id}") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, _) = Portal.deviceBusiness(bearer)
                ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            call.respond(BizPortal.report(businessId, call.parameters["id"]!!, call.receive()))
        }

        // ======================= Business portal (/business) =======================
        post("/api/biz/login") {
            val r = call.receive<LoginRequest>()
            val ip = NetRules.clientIp(call)
            try { LoginGuard.check("biz", r.username, ip) }
            catch (e: PortalError) { return@post call.respond(HttpStatusCode.TooManyRequests, mapOf("error" to e.message)) }
            val res = try { BizPortal.login(r.username, r.password) }
                catch (e: PortalError) { return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to e.message)) }
            val (biz, user, _) = res ?: run { LoginGuard.failed("biz", r.username, ip)
                return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Wrong username or password")) }
            LoginGuard.succeeded("biz", r.username)
            val token = Sessions.token(algorithm, "tt-business", user, mapOf("biz" to biz))
            Portal.audit("biz:$user", "biz.login", biz, "ip $ip"); Alerts.checkIp("biz", user, ip, biz)
            call.response.cookies.append(io.ktor.http.Cookie(BIZ_COOKIE, token, maxAge = (Sessions.IDLE_MS / 1000).toInt(), path = "/", httpOnly = true,
                secure = NetRules.isHttps(call), extensions = mapOf("SameSite" to "Strict")))
            call.respond(BizPortal.me(biz, user))
        }
        post("/api/biz/logout") {
            call.response.cookies.append(io.ktor.http.Cookie(BIZ_COOKIE, "", maxAge = 0, path = "/", httpOnly = true, secure = NetRules.isHttps(call)))
            call.respond(mapOf("ok" to true))
        }
        authenticate("biz") {
            route("/api/biz") {
                intercept(io.ktor.server.application.ApplicationCallPipeline.Call) {
                    val pr = call.principal<JWTPrincipal>()!!; val biz = pr.getClaim("biz", String::class)!!; val user = pr.subject!!
                    Sessions.slide(algorithm, pr, listOf("biz"))?.let { t -> call.response.cookies.append(io.ktor.http.Cookie(BIZ_COOKIE, t,
                        maxAge = Sessions.cookieAge(pr), path = "/", httpOnly = true, secure = NetRules.isHttps(call), extensions = mapOf("SameSite" to "Strict"))) }
                    val have = BizPortal.permsOf(biz, user)
                    if (have.isEmpty()) { call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out")); finish(); return@intercept }
                    val need = BizPortal.permFor(call.request.local.method.value, call.request.local.uri.substringBefore('?'))
                    if (need != null && need.none { it in have }) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "You don't have permission for this")); finish() }
                }
                fun ApplicationCall.biz() = principal<JWTPrincipal>()!!.getClaim("biz", String::class)!!
                fun ApplicationCall.user() = principal<JWTPrincipal>()!!.subject!!
                get("/me") { call.respond(BizPortal.me(call.biz(), call.user())) }
                post("/password") { val b = call.receive<Map<String, String>>()
                    call.respond(BizPortal.changeOwnPassword(call.biz(), call.user(), b["current"].orEmpty(), b["new"].orEmpty())) }
                get("/summary") { call.respond(BizPortal.summary(call.biz())) }
                get("/customers") { call.respond(BizPortal.customers(call.biz())) }
                post("/customers") { call.respond(BizPortal.saveCustomer(call.biz(), call.receive(), call.user(), true)) }
                put("/customers/{phone}") { call.respond(BizPortal.saveCustomer(call.biz(), call.receive<BizCustomerSave>().copy(phone = call.parameters["phone"]!!), call.user(), false)) }
                get("/orders") { call.respond(BizPortal.orders(call.biz())) }
                get("/packages") { call.respond(BizPortal.packages(call.biz())) }
                post("/bundles/send") { call.respond(BizPortal.sendBundle(call.biz(), call.receive(), call.user())) }
                get("/requests") { call.respond(BizPortal.requests(call.biz())) }
                post("/requests/{id}/cancel") { call.respond(BizPortal.cancel(call.biz(), call.parameters["id"]!!, call.user())) }
                get("/users") { call.respond(BizPortal.users(call.biz())) }
                post("/users") { call.respond(BizPortal.createUser(call.biz(), call.receive(), call.user())) }
                put("/users/{id}") { call.respond(BizPortal.updateUser(call.biz(), call.parameters["id"]!!, call.receive(), call.user())) }
                post("/users/{id}/password") { call.respond(BizPortal.setPassword(call.biz(), call.parameters["id"]!!, call.receive<Map<String, String>>()["password"].orEmpty(), call.user())) }
                get("/roles") { call.respond(BizRolesDto(BizPortal.roles(call.biz()), BizPortal.PERMS)) }
                post("/roles") { BizPortal.saveRoles(call.biz(), call.receive(), call.user()); call.respond(BizRolesDto(BizPortal.roles(call.biz()), BizPortal.PERMS)) }
            }
        }

        // ======================= Your payment-collector phone =======================
        post("/api/collector/sms") {
            if (call.request.header("X-Collector-Key") != cfg.collectorKey) {
                return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "bad collector key"))
            }
            call.respond(Portal.collectorSms(call.receive()))
        }

        // ======================= Admin portal =======================
        post("/api/admin/login") {
            val r = call.receive<LoginRequest>()
            if (!NetRules.adminAllowed(call)) return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Not allowed from this network"))
            val ip = NetRules.clientIp(call)
            try { LoginGuard.check("admin", r.username, ip) }
            catch (e: PortalError) { return@post call.respond(HttpStatusCode.TooManyRequests, mapOf("error" to e.message)) }
            val (user, role) = Portal.adminLogin(r.username, r.password)
                ?: run { LoginGuard.failed("admin", r.username, ip)
                    return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Wrong username or password")) }
            // Two-step login: the 6-digit authenticator code is required when it is turned on.
            Portal.adminTotp(user)?.let { secret ->
                if (r.code.isBlank()) return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Enter the 6-digit code", "need_code" to "true"))
                if (!Totp.verify(secret, r.code)) {
                    LoginGuard.failed("admin", r.username, ip)
                    return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Wrong code", "need_code" to "true"))
                }
            }
            LoginGuard.succeeded("admin", r.username)
            val token = Sessions.token(algorithm, "hage-admin", user, mapOf("role" to role))
            Portal.audit(user, "admin.login", null, "ip $ip"); Staff.touchLogin(user); Alerts.checkIp("admin", user, ip)
            call.response.cookies.append(io.ktor.http.Cookie(
                ADMIN_COOKIE, token, maxAge = (Sessions.IDLE_MS / 1000).toInt(), path = "/", httpOnly = true,
                secure = NetRules.isHttps(call), extensions = mapOf("SameSite" to "Strict")))
            call.respond(LoginResponse("", user.replaceFirstChar { it.uppercase() }, role))
        }
        post("/api/admin/logout") {
            call.response.cookies.append(io.ktor.http.Cookie(ADMIN_COOKIE, "", maxAge = 0, path = "/", httpOnly = true,
                secure = NetRules.isHttps(call), extensions = mapOf("SameSite" to "Strict")))
            call.respond(mapOf("ok" to true))
        }

        authenticate("admin") {
            route("/api/admin") {
                // Optional allow-list (HAGE_ADMIN_ALLOW): admin API only from these addresses.
                intercept(io.ktor.server.application.ApplicationCallPipeline.Plugins) {
                    if (!NetRules.adminAllowed(call)) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Not allowed from this network")); finish() }
                }
                // Permissions are read live, so a role change or switching a user off applies at once.
                intercept(io.ktor.server.application.ApplicationCallPipeline.Call) {
                    val need = Staff.permFor(call.request.local.method.value, call.request.local.uri.substringBefore('?'))
                    val have = Staff.permsOf(call.actor())
                    call.principal<JWTPrincipal>()?.let { pr -> Sessions.slide(algorithm, pr, listOf("role"))?.let { t -> call.response.cookies.append(io.ktor.http.Cookie(ADMIN_COOKIE, t,
                        maxAge = Sessions.cookieAge(pr), path = "/", httpOnly = true, secure = NetRules.isHttps(call), extensions = mapOf("SameSite" to "Strict"))) } }
                    if (have.isEmpty()) { call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out")); finish(); return@intercept }
                    if (need != null && need.none { it in have }) {
                        call.respond(HttpStatusCode.Forbidden, mapOf("error" to "You don't have permission for this")); finish()
                    }
                }
                get("/me") { call.respond(Staff.me(call.actor())) }
                post("/password") {
                    val b = call.receive<Map<String, String>>()
                    call.respond(Staff.changeOwnPassword(call.actor(), b["current"].orEmpty(), b["new"].orEmpty()))
                }
                get("/users") { call.respond(Staff.list()) }
                post("/users") { call.respond(Staff.create(call.receive(), call.actor())) }
                put("/users/{id}") { call.respond(Staff.update(call.parameters["id"]!!, call.receive(), call.actor())) }
                post("/users/{id}/password") {
                    call.respond(Staff.setPassword(call.parameters["id"]!!, call.receive<Map<String, String>>()["password"].orEmpty(), call.actor()))
                }
                delete("/users/{id}") { call.respond(Staff.delete(call.parameters["id"]!!, call.actor())) }
                get("/roles") { call.respond(RolesDto(Staff.roles(), Staff.PERMS)) }
                post("/roles") { Staff.saveRoles(call.receive(), call.actor()); Alerts.raise(call.actor(), "roles_changed", "Admin roles were changed"); call.respond(RolesDto(Staff.roles(), Staff.PERMS)) }
                post("/2fa/setup") { call.respond(Portal.totpSetup(call.actor())) }
                post("/2fa/enable") { call.respond(Portal.totpEnable(call.actor(), call.receive<Map<String, String>>()["code"].orEmpty())) }
                post("/2fa/disable") { call.respond(Portal.totpDisable(call.actor(), call.receive<Map<String, String>>()["code"].orEmpty())) }
                get("/overview") { call.respond(Portal.overview()) }
                get("/sales") { val (f, t) = call.period(); call.respond(Portal.salesByBusiness(f, t)) }
                get("/report") {
                    val (f, t) = call.period()
                    call.respond(Reports.build(f, t, call.parameters["business"]?.takeIf { it.isNotBlank() }))
                }

                get("/plans") { call.respond(Portal.plans()) }
                get("/renew-settings") { call.respond(Portal.renewSettings()) }
                post("/renew-settings") {
                    // Only the settings that really change need their own permission (rate / merchant / prices).
                    val v = call.receive<Map<String, String>>(); val cur = Portal.renewSettings(); val have = Staff.permsOf(call.actor())
                    val missing = v.filter { (k, x) -> k in cur && cur[k] != x.trim() }.keys.map(Staff::settingPerm).distinct().filter { it !in have }
                    if (missing.isNotEmpty()) return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "You don't have permission to change this (${missing.joinToString()})"))
                    val changed = v.filterKeys { k -> k in cur && cur[k] != v[k]?.trim() }
                    val money = changed.keys.filter { it == "slsh_per_usd" || it.endsWith("_merchant") || it.endsWith("_ussd") }
                    if (money.isNotEmpty()) { StepUp.verify(call, call.actor())
                        Alerts.raise(call.actor(), "money_settings", money.joinToString { "$it: ${cur[it]} → ${v[it]?.trim()}" }) }
                    call.respond(Portal.saveRenewSettings(changed, call.actor()))
                }
                post("/plans") {
                    val p = call.receive<PlanDto>()
                    if (!Staff.can(call.actor(), if (p.id.isBlank()) "plans.add" else "plans.edit"))
                        return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "You don't have permission for this"))
                    call.respond(Portal.savePlan(p, call.actor()))
                }

                get("/businesses") { call.respond(Portal.businesses()) }
                post("/businesses") { call.respond(Portal.createBusiness(call.receive(), call.actor())) }
                route("/businesses/{id}") {
                    get { call.respond(Portal.business(call.parameters["id"]!!)) }
                    put { call.respond(Portal.updateBusiness(call.parameters["id"]!!, call.receive(), call.actor())) }
                    delete {
                        StepUp.verify(call, call.actor()); Alerts.raise(call.actor(), "business_deleted", "Deleted business ${Portal.business(call.parameters["id"]!!).name}")
                        Portal.deleteBusiness(call.parameters["id"]!!, call.actor()); call.respond(mapOf("ok" to true))
                    }
                    post("/portal-on") { call.respond(Portal.setPortalAccess(call.parameters["id"]!!, true, call.actor())) }
                    post("/portal-off") { call.respond(Portal.setPortalAccess(call.parameters["id"]!!, false, call.actor())) }
                    post("/charge") { call.respond(Portal.charge(call.parameters["id"]!!, call.receive(), call.actor())) }
                    post("/suspend") { call.respond(Portal.setStatus(call.parameters["id"]!!, "suspended", call.actor())) }
                    post("/activate") { call.respond(Portal.setStatus(call.parameters["id"]!!, "active", call.actor())) }
                    post("/reset-password") { call.respond(Portal.resetPassword(call.parameters["id"]!!, call.actor())) }
                    get("/devices") { call.respond(Portal.devices(call.parameters["id"]!!)) }
                    post("/devices/{deviceId}/revoke") {
                        Portal.revokeDevice(call.parameters["id"]!!, call.parameters["deviceId"]!!, call.actor())
                        call.respond(mapOf("ok" to true))
                    }
                    get("/summary") { val (f, t) = call.period(); call.respond(Portal.summary(call.parameters["id"]!!, f, t)) }
                    get("/transactions") {
                        val (f, t) = call.period()
                        call.respond(Portal.transactions(call.parameters["id"]!!, f, t, call.parameters["status"], call.parameters["q"]))
                    }
                    get("/customers") { call.respond(Portal.customers(call.parameters["id"]!!)) }
                    get("/payments") { call.respond(Portal.payments(call.parameters["id"]!!)) }
                    get("/audit") { call.respond(Portal.auditLog(call.parameters["id"]!!)) }
                }

                get("/payments") { call.respond(Portal.payments(unassignedOnly = call.parameters["unassigned"] == "1")) }
                post("/payments") { call.respond(Portal.addPayment(call.receive(), call.actor())) }
                post("/payments/{id}/assign") {
                    val r = call.receive<AssignPaymentRequest>()
                    call.respond(Portal.assignPayment(call.parameters["id"]!!, r.businessId, call.actor()))
                }
                delete("/payments/{id}") {
                    StepUp.verify(call, call.actor()); Alerts.raise(call.actor(), "payment_deleted", "Deleted payment ${call.parameters["id"]}")
                    Portal.deletePayment(call.parameters["id"]!!, call.actor()); call.respond(mapOf("ok" to true))
                }

                get("/audit") { call.respond(Portal.auditLog(null)) }

                // ---- Accounting (books build themselves from payments, billing and referrals) ----
                fun ApplicationCall.q(k: String) = request.queryParameters[k]
                get("/acct/overview") { call.respond(Books.overview()) }
                get("/acct/accounts") { call.respond(Books.accounts()) }
                post("/acct/accounts") { call.respond(Books.saveAccount(call.receive(), call.actor())) }
                get("/acct/journal") { call.respond(Books.journal(call.q("from"), call.q("to"), call.q("q"))) }
                post("/acct/journal") { call.respond(Books.addEntry(call.receive(), call.actor())) }
                post("/acct/journal/{id}/reverse") { call.respond(Books.reverse(call.parameters["id"]!!, call.actor())) }
                get("/acct/ledger") { call.respond(Books.ledger(call.q("account") ?: Books.CASH, call.q("from"), call.q("to"))) }
                get("/acct/trial") { call.respond(Books.trial(call.q("to"))) }
                get("/acct/pl") { call.respond(Books.profitLoss(call.q("from"), call.q("to"))) }
                get("/acct/bs") { call.respond(Books.balanceSheet(call.q("to"))) }
                get("/acct/transfers") { call.respond(Books.transfers()) }
                post("/acct/transfer") { call.respond(Books.transfer(call.receive(), call.actor())) }
                get("/acct/petty") { call.respond(Books.petty()) }
                post("/acct/petty/float") { call.respond(Books.setFloat(call.receive<Map<String, Double>>()["float"] ?: 0.0, call.actor())) }
                get("/acct/recons") { call.respond(Books.recons()) }
                post("/acct/recons") { call.respond(Books.reconcile(call.receive(), call.actor())) }
                post("/acct/close") { StepUp.verify(call, call.actor()); call.respond(Books.close(call.receive<Map<String, String>>()["through"].orEmpty(), call.actor())) }

                // ---- Company expenses (entered by one person, approved by another) ----
                get("/expenses") { call.respond(Books.expenses(call.q("status"))) }
                get("/expenses/summary") { call.respond(Books.expenseSummary()) }
                post("/expenses") { call.respond(Books.addExpense(call.receive(), call.actor())) }
                post("/expenses/{id}/approve") { call.respond(Books.decide(call.parameters["id"]!!, true, "", call.actor())) }
                post("/expenses/{id}/reject") { call.respond(Books.decide(call.parameters["id"]!!, false, call.receive<Map<String, String>>()["reason"].orEmpty(), call.actor())) }
                get("/expenses/{id}/receipt") {
                    val (f, ext) = Books.receipt(call.parameters["id"]!!) ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "No receipt"))
                    val type = if (ext == "pdf") io.ktor.http.ContentType.Application.Pdf else io.ktor.http.ContentType("image", if (ext == "jpg") "jpeg" else ext)
                    call.response.headers.append("Content-Disposition", "inline")
                    call.respondBytes(f.readBytes(), type)
                }
                get("/expenses/recurring") { call.respond(Books.recurring()) }
                post("/expenses/recurring") { call.respond(Books.saveRecurring(null, call.receive(), call.actor())) }
                put("/expenses/recurring/{id}") { call.respond(Books.saveRecurring(call.parameters["id"]!!, call.receive(), call.actor())) }
                post("/expenses/recurring/{id}/toggle") { call.respond(Books.toggleRecurring(call.parameters["id"]!!, call.actor())) }
                get("/alerts") { call.respond(if (Staff.permsOf(call.actor()).contains("users.view")) Alerts.list() else emptyList()) }
                post("/signout-everywhere") { Sessions.revoke("admin", call.actor()); Portal.audit(call.actor(), "admin.signout_all", null, "")
                    call.response.cookies.append(io.ktor.http.Cookie(ADMIN_COOKIE, "", maxAge = 0, path = "/", httpOnly = true, secure = NetRules.isHttps(call)))
                    call.respond(mapOf("ok" to true)) }

                get("/referrals") { call.respond(Referral.overview()) }
                post("/referrals/settings") {
                    Referral.saveSettings(call.receive(), call.actor()); call.respond(Referral.overview())
                }
                post("/referrals/payouts/{id}/paid") { call.respond(Referral.decide(call.parameters["id"]!!, true, call.receive(), call.actor())) }
                post("/referrals/payouts/{id}/reject") { call.respond(Referral.decide(call.parameters["id"]!!, false, call.receive(), call.actor())) }
                post("/businesses/{id}/referrer") {
                    Referral.setReferrer(call.parameters["id"]!!, call.receive<Map<String, String>>()["code"].orEmpty(), call.actor())
                    call.respond(Referral.overview())
                }
            }
        }
    }
}
