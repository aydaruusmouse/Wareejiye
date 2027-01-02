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
import io.ktor.server.http.content.staticFiles
import io.ktor.server.http.content.staticResources
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.content.streamProvider
import io.ktor.server.request.receiveMultipart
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

fun main(args: Array<String>) {
    val cfg = Config.load()
    if (args.firstOrNull() == "decrypt-backup" && args.size == 3) { Backups.decryptFile(cfg, args[1], args[2]); return }
    Db.init(cfg)
    Backups.lockDownDataDir()
    Backups.schedule(cfg)
    Portal.bootstrap(cfg)
    com.wareejiye.backend.merchant.MerchantSessions.start(cfg)   // hold each business's Telesom session live
    println("==> Wareejiye admin portal on http://localhost:${cfg.port}  (owner login: ${cfg.ownerUser})")
    embeddedServer(Netty, port = cfg.port, host = "0.0.0.0") { module(cfg) }.start(wait = true)
}

private fun ApplicationCall.bearer() = request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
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
    }

    routing {
        staticResources("/", "static", index = "index.html")
        // Signed APKs for in-app self-update, hosted on the server (one current build per flavor).
        staticFiles("/downloads", AppDist.downloadsDir)
        get("/api/health") { call.respond(mapOf("ok" to true)) }
        // Public: the phone asks "what's the latest build for my brand?" (works even when signed out).
        get("/api/app/latest") {
            val flavor = call.parameters["flavor"].orEmpty().ifBlank { "wareejiye" }
            call.respond(AppDist.latest(flavor) ?: AppReleaseDto(flavor = flavor))
        }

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

        // A reinstalled phone restores its own order history (completed records; never re-dialled).
        get("/api/app/orders") {
            val bearer = call.request.header("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val (businessId, _) = Portal.deviceBusiness(bearer)
                ?: return@get call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
            call.respond(Portal.ordersForApp(businessId))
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

        // ======================= Merchant portal session (held on the server) =======================
        // The phone enters credentials once, then only relays the OTP SMS and reads status/report.
        route("/api/app/merchant") {
            post("/creds") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                val dto = call.receive<com.wareejiye.backend.merchant.MerchantCredsDto>()
                // The login is always saved; a mode this business may not use is saved as SMS instead.
                com.wareejiye.backend.merchant.MerchantSessions.setCreds(businessId, if (Portal.sourceAllowed(businessId, dto.inSource)) dto else dto.copy(inSource = "SMS"))
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(businessId))
            }
            post("/otp") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                com.wareejiye.backend.merchant.MerchantSessions.offerOtp(businessId, call.receive())
                call.respond(mapOf("ok" to true))
            }
            post("/mode") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                val dto = call.receive<com.wareejiye.backend.merchant.MerchantModeDto>()
                if (!Portal.onlineAllowed(businessId, dto.mode)) return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "This mode is not allowed for this business"))
                com.wareejiye.backend.merchant.MerchantSessions.setMode(businessId, dto.mode)
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(businessId))
            }
            post("/insource") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                val dto = call.receive<com.wareejiye.backend.merchant.MerchantInSourceDto>()
                if (!Portal.sourceAllowed(businessId, dto.inSource)) return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "This mode is not allowed for this business"))
                com.wareejiye.backend.merchant.MerchantSessions.setInSource(businessId, dto.inSource)
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(businessId))
            }
            // Reconnect using the login already saved on the server — no username/password re-entry.
            post("/reconnect") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.reconnect(businessId))
            }
            // Phone-triggered dry-run of a real payout (sendMode=DRYRUN): no b2p/b2b, no money moves.
            post("/drysend") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                val dto = call.receive<com.wareejiye.backend.merchant.MerchantDrySendDto>()
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.dryRunSend(businessId, dto.mobile, dto.amount, dto.type, dto.orderId))
            }
            // LIVE shilling send (sendMode=LIVE): real b2p/b2b, idempotent per order, timeout = UNKNOWN (never resent).
            // The PIN is the phone's AdminPin, sent per request; it is used transiently and never stored or logged.
            post("/send") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                val dto = call.receive<com.wareejiye.backend.merchant.MerchantLiveSendDto>()
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.send(businessId, dto.orderId, dto.mobile, dto.amount, dto.type, dto.pin))
            }
            post("/heartbeat") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.heartbeat(businessId, call.receive()))
            }
            get("/status") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@get call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(businessId))
            }
            get("/report") {
                val (businessId, _) = Portal.deviceBusiness(call.bearer())
                    ?: return@get call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Signed out — log in again"))
                val start = call.parameters["start"] ?: LocalDate.now().toString()
                val end = call.parameters["end"] ?: start
                val currency = call.parameters["currency"].orEmpty()   // blank = payout leg; 840 = dollar-in leg
                call.respond(com.wareejiye.backend.merchant.MerchantSessions.report(businessId, currency, start, end))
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
                // ---- App releases: host a signed APK per flavor for in-app self-update ----
                get("/app-releases") { call.respond(AppDist.all()) }
                post("/app-release") {
                    val parts = call.receiveMultipart()
                    var flavor = ""; var versionCode = 0; var versionName = ""; var notes = ""; var mandatory = false
                    var bytes: ByteArray? = null
                    parts.forEachPart { part ->
                        when (part) {
                            is PartData.FormItem -> when (part.name) {
                                "flavor" -> flavor = part.value
                                "version_code" -> versionCode = part.value.trim().toIntOrNull() ?: 0
                                "version_name" -> versionName = part.value.trim()
                                "notes" -> notes = part.value
                                "mandatory" -> mandatory = part.value == "true" || part.value == "1"
                            }
                            is PartData.FileItem -> bytes = part.streamProvider().readBytes()
                            else -> {}
                        }
                        part.dispose()
                    }
                    val data = bytes
                    if (data == null || data.isEmpty() || versionCode <= 0 || flavor.isBlank())
                        return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Need flavor, a version code, and an APK file"))
                    val dto = AppDist.publish(flavor, versionCode, versionName, data, notes, mandatory, call.actor())
                    Portal.audit(call.actor(), "app.release", null, "Published ${dto.flavor} ${dto.versionName} (code ${dto.versionCode})${if (dto.mandatory) " · mandatory" else ""}")
                    call.respond(dto)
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
                get("/ussd-steps") { call.respond(Portal.ussdSteps()) }
                put("/ussd-steps") { call.respond(call.receive<UssdStepsDto>().let { d -> Portal.saveUssdSteps(d.steps, d.show, call.actor()) }) }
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
                // One-time cleanup: wipe every business's old overdue and bill a fresh year at its plan price.
                post("/reset-balances") {
                    if (!Staff.can(call.actor(), "payments.add"))
                        return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "You don't have permission for this"))
                    StepUp.verify(call, call.actor())
                    Alerts.raise(call.actor(), "balances_reset", "All business balances reset — fresh year billed at plan price")
                    call.respond(Portal.resetBalancesFreshYear(call.actor()))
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
                    get("/duplicates") { val (f, t) = call.period(); call.respond(Portal.duplicates(call.parameters["id"]!!, f, t)) }
                    get("/payments") { call.respond(Portal.payments(call.parameters["id"]!!)) }
                    get("/audit") { call.respond(Portal.auditLog(call.parameters["id"]!!)) }
                    get("/logs") { call.respond(Portal.appLogs(call.parameters["id"]!!)) }
                    // Wareejiye portal (Telesom merchant session the server holds for this business).
                    get("/merchant") { call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(call.parameters["id"]!!)) }
                    get("/merchant/log") { call.respond(mapOf("log" to com.wareejiye.backend.merchant.MerchantSessions.log(call.parameters["id"]!!))) }
                    post("/merchant/logout") {
                        com.wareejiye.backend.merchant.MerchantSessions.logout(call.parameters["id"]!!)
                        Alerts.raise(call.actor(), "merchant_logout", "Logged out the Telesom session (test) for ${Portal.business(call.parameters["id"]!!).name}")
                        call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(call.parameters["id"]!!))
                    }
                    post("/merchant/mode") {
                        val id = call.parameters["id"]!!
                        val dto = call.receive<com.wareejiye.backend.merchant.MerchantModeDto>()
                        if (!Portal.onlineAllowed(id, dto.mode)) return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "This mode is not allowed for this business"))
                        com.wareejiye.backend.merchant.MerchantSessions.setMode(id, dto.mode)
                        Portal.audit(call.actor(), "merchant.mode", id, "set ${if (dto.mode == "OFFLINE") "Offline (SMS)" else "Merchant online"}")
                        call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(id))
                    }
                    post("/merchant/insource") {
                        val id = call.parameters["id"]!!
                        val dto = call.receive<com.wareejiye.backend.merchant.MerchantInSourceDto>()
                        if (!Portal.sourceAllowed(id, dto.inSource)) { call.respond(io.ktor.http.HttpStatusCode.Forbidden, mapOf("error" to "This mode is not allowed for this business")); return@post }
                        com.wareejiye.backend.merchant.MerchantSessions.setInSource(id, dto.inSource)
                        val label = when (dto.inSource) { "SMS" -> "SMS only"; "MERCHANT" -> "Merchant report only"; else -> "Both (SMS + merchant)" }
                        Portal.audit(call.actor(), "merchant.insource", id, "money-in: $label")
                        call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(id))
                    }
                    // Stage 3 Phase 3a: dry-run a shilling payout — resolves the recipient and logs what it
                    // WOULD send on the live session. No b2p, no money moves. For verifying the send path.
                    post("/merchant/drysend") {
                        val id = call.parameters["id"]!!
                        val dto = call.receive<com.wareejiye.backend.merchant.MerchantDrySendDto>()
                        val r = com.wareejiye.backend.merchant.MerchantSessions.dryRunSend(id, dto.mobile, dto.amount, dto.type)
                        Portal.audit(call.actor(), "merchant.drysend", id, "dry-run ${r.state} (${dto.type}): SLSH ${dto.amount} → ${dto.mobile} ${r.name}")
                        call.respond(r)
                    }
                    // The shilling payout channel: OFF (USSD) / DRYRUN (USSD + dry-run log) / LIVE (merchant API).
                    post("/merchant/sendmode") {
                        val id = call.parameters["id"]!!
                        val dto = call.receive<com.wareejiye.backend.merchant.MerchantSendModeDto>()
                        // LIVE pays with real money through the merchant API: Full only.
                        if (dto.sendMode == "LIVE" && !Portal.modeAllowed(id, "FULL")) return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "This mode is not allowed for this business"))
                        com.wareejiye.backend.merchant.MerchantSessions.setSendMode(id, dto.sendMode)
                        Portal.audit(call.actor(), "merchant.sendmode", id, "payout channel → ${dto.sendMode}")
                        call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(id))
                    }
                    // What happens to the live Telesom session on SMS: GRACE (warm ~30 min) / KEEP / DROP.
                    post("/merchant/offlinekeep") {
                        val id = call.parameters["id"]!!
                        val dto = call.receive<com.wareejiye.backend.merchant.MerchantOfflineKeepDto>()
                        com.wareejiye.backend.merchant.MerchantSessions.setOfflineKeep(id, dto.offlineKeep)
                        Portal.audit(call.actor(), "merchant.offlinekeep", id, "offline session → ${dto.offlineKeep}")
                        call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(id))
                    }
                    // One per-business operating mode: FULL / VERIFIED / SMS (sets money-in + payout together).
                    post("/merchant/opmode") {
                        val id = call.parameters["id"]!!
                        val mode = call.receive<Map<String, String>>()["mode"].orEmpty()
                        if (!Portal.modeAllowed(id, mode)) { call.respond(io.ktor.http.HttpStatusCode.Forbidden, mapOf("error" to "This mode is not allowed for this business")); return@post }
                        com.wareejiye.backend.merchant.MerchantSessions.setOpMode(id, mode)
                        Portal.audit(call.actor(), "merchant.opmode", id, "operating mode → $mode")
                        call.respond(com.wareejiye.backend.merchant.MerchantSessions.status(id))
                    }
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
