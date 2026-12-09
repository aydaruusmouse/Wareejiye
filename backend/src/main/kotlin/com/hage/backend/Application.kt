package com.hage.backend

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

fun main() {
    val cfg = Config.load()
    Db.init(cfg)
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
            validate { cred -> if (cred.payload.subject != null) JWTPrincipal(cred.payload) else null }
        }
    }

    routing {
        staticResources("/", "static", index = "index.html")
        get("/api/health") { call.respond(mapOf("ok" to true)) }

        // ======================= Business phones =======================
        post("/api/app/login") {
            val r = call.receive<AppLoginRequest>()
            val ip = call.request.local.remoteAddress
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
            val ip = call.request.local.remoteAddress
            try { LoginGuard.check("admin", r.username, ip) }
            catch (e: PortalError) { return@post call.respond(HttpStatusCode.TooManyRequests, mapOf("error" to e.message)) }
            val (user, role) = Portal.adminLogin(r.username, r.password)
                ?: run { LoginGuard.failed("admin", r.username, ip)
                    return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Wrong username or password")) }
            LoginGuard.succeeded("admin", r.username)
            val token = JWT.create().withIssuer("hage-admin").withSubject(user).withClaim("role", role)
                .withExpiresAt(Date(System.currentTimeMillis() + 12 * 3600_000L)).sign(algorithm)
            Portal.audit(user, "admin.login", null, "")
            call.respond(LoginResponse(token, user.replaceFirstChar { it.uppercase() }, role))
        }

        authenticate("admin") {
            route("/api/admin") {
                get("/overview") { call.respond(Portal.overview()) }
                get("/sales") { val (f, t) = call.period(); call.respond(Portal.salesByBusiness(f, t)) }

                get("/plans") { call.respond(Portal.plans()) }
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
            }
        }
    }
}
