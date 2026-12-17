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

fun main(args: Array<String>) {
    val cfg = Config.load()
    if (args.firstOrNull() == "decrypt-backup" && args.size == 3) { Backups.decryptFile(cfg, args[1], args[2]); return }
    Db.init(cfg)
    Backups.lockDownDataDir()
    Backups.schedule(cfg)
    Portal.bootstrap(cfg)
    println("==> Hage admin portal on http://localhost:${cfg.port}  (owner login: ${cfg.ownerUser})")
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
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Request failed", e)
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to "Server error"))
        }
    }
    install(Authentication) {
        jwt("admin") {
            verifier(JWT.require(algorithm).withIssuer("hage-admin").build())
            // The portal sends the token in an HttpOnly cookie (page scripts cannot read it); a Bearer header still works.
            authHeader { call ->
                call.request.cookies[ADMIN_COOKIE]?.let { io.ktor.http.auth.HttpAuthHeader.Single("Bearer", it) }
                    ?: call.request.headers["Authorization"]?.let { h -> runCatching { io.ktor.http.auth.parseAuthorizationHeader(h) }.getOrNull() }
            }
            validate { cred -> if (cred.payload.subject != null) JWTPrincipal(cred.payload) else null }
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
            val token = JWT.create().withIssuer("hage-admin").withSubject(user).withClaim("role", role)
                .withExpiresAt(Date(System.currentTimeMillis() + 12 * 3600_000L)).sign(algorithm)
            Portal.audit(user, "admin.login", null, "")
            call.response.cookies.append(io.ktor.http.Cookie(
                ADMIN_COOKIE, token, maxAge = 12 * 3600, path = "/", httpOnly = true,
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
                get("/me") { call.respond(mapOf("name" to call.actor().replaceFirstChar { it.uppercase() }, "role" to call.role(),
                    "two_step" to (Portal.adminTotp(call.actor()) != null).toString())) }
                post("/2fa/setup") { call.respond(Portal.totpSetup(call.actor())) }
                post("/2fa/enable") { call.respond(Portal.totpEnable(call.actor(), call.receive<Map<String, String>>()["code"].orEmpty())) }
                post("/2fa/disable") { call.respond(Portal.totpDisable(call.actor(), call.receive<Map<String, String>>()["code"].orEmpty())) }
                get("/overview") { call.respond(Portal.overview()) }
                get("/sales") { val (f, t) = call.period(); call.respond(Portal.salesByBusiness(f, t)) }

                get("/plans") { call.respond(Portal.plans()) }
                get("/rates") { call.respond(Portal.rates()) }
                put("/rates") { call.respond(Portal.saveRates(call.receive<List<RateDto>>(), call.actor())) }
                get("/renew-settings") { call.respond(Portal.renewSettings()) }
                post("/renew-settings") { call.respond(Portal.saveRenewSettings(call.receive(), call.actor())) }
                post("/plans") { call.respond(Portal.savePlan(call.receive(), call.actor())) }

                get("/businesses") { call.respond(Portal.businesses()) }
                post("/businesses") { call.respond(Portal.createBusiness(call.receive(), call.actor())) }
                route("/businesses/{id}") {
                    get { call.respond(Portal.business(call.parameters["id"]!!)) }
                    put { call.respond(Portal.updateBusiness(call.parameters["id"]!!, call.receive(), call.actor())) }
                    delete {
                        if (call.role() != "owner") return@delete call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Owner only"))
                        Portal.deleteBusiness(call.parameters["id"]!!, call.actor()); call.respond(mapOf("ok" to true))
                    }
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
                    if (call.role() != "owner") return@delete call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Owner only"))
                    Portal.deletePayment(call.parameters["id"]!!, call.actor()); call.respond(mapOf("ok" to true))
                }

                get("/audit") { call.respond(Portal.auditLog(null)) }

                get("/referrals") { call.respond(Referral.overview()) }
                post("/referrals/settings") {
                    if (call.role() != "owner") return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Owner only"))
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
