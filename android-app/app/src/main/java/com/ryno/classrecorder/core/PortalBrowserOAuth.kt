package com.ryno.classrecorder.core

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/**
 * Interactive Cloudflare Access Managed OAuth for the configured personal portal.
 * Public client; no embedded client secret, cookie copying or persisted tokens.
 * The authorization code is exchanged with PKCE; the token is sent only to
 * the verified ePortal timetable endpoint and discarded after that request.
 */
internal object PortalBrowserOAuth {
    const val REDIRECT_URI = "com.ryno.classrecorder:/oauth/callback"
    const val RESOURCE = "https://ep.rynowastaken.me"
    private const val ISSUER = "https://ryno.cloudflareaccess.com"
    private const val AUTHORIZATION = "$ISSUER/cdn-cgi/access/oauth/authorization"
    private const val TOKEN = "$ISSUER/cdn-cgi/access/oauth/token"
    // Public OAuth client registered for exactly REDIRECT_URI, not a credential.
    private const val CLIENT_ID = "2b591f09-ac0b-4c25-a434-ca9371f48e68"
    private const val MAX_BYTES = 131072
    private const val SESSION_MS = 5 * 60 * 1000L
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val active = AtomicReference<Session?>()

    // Avoid data-class toString leaking state, PKCE verifier or code.
    class Session internal constructor(
        val state: String,
        internal val verifier: String,
        val authorizationUrl: String,
        val expiresAt: Long
    )
    class Callback internal constructor(val code: String?, val denied: Boolean)
    class PortalUnavailable internal constructor(val status: Int) : Exception()

    fun supports(endpoint: PortalScheduleEndpoint): Boolean = endpoint.origin == RESOURCE

    fun googleAuthorization(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && uri.host == "accounts.google.com" && uri.userInfo == null &&
            uri.port in listOf(-1, 443) && uri.rawPath in setOf("/o/oauth2/auth", "/o/oauth2/v2/auth")
    }.getOrDefault(false)

    private fun secret(): String = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
    internal fun challenge(verifier: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun form(vararg values: Pair<String, String>): String =
        values.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }

    internal fun newSession(now: Long): Session {
        var verifier: String
        var pkce: String
        do {
            verifier = secret()
            pkce = challenge(verifier)
        } while (!pkce.first().isLetterOrDigit()) // Cloudflare's documented query parser compatibility.
        val state = secret()
        val query = form("client_id" to CLIENT_ID, "response_type" to "code",
            "redirect_uri" to REDIRECT_URI, "code_challenge" to pkce,
            "code_challenge_method" to "S256", "state" to state, "resource" to RESOURCE)
        return Session(state, verifier, "$AUTHORIZATION?$query", now + SESSION_MS)
    }

    fun prepare(endpoint: PortalScheduleEndpoint, now: Long): Session {
        check(supports(endpoint))
        val metadata = JSONObject(request("$RESOURCE/.well-known/oauth-authorization-server"))
        check(metadata.optString("issuer") == ISSUER &&
            metadata.optString("authorization_endpoint") == AUTHORIZATION &&
            metadata.optString("token_endpoint") == TOKEN)
        val methods = metadata.optJSONArray("code_challenge_methods_supported")
        check(methods != null && (0 until methods.length()).any { methods.optString(it) == "S256" })
        return newSession(now)
    }

    fun activate(session: Session) { active.set(session) }
    fun clear(session: Session) { active.compareAndSet(session, null) }
    fun canForward(uri: String, now: Long): Boolean =
        active.get()?.let { parseCallback(uri, it, now) != null } == true

    internal fun parseCallback(raw: String, session: Session, now: Long): Callback? {
        if (now >= session.expiresAt || raw.length > 16384) return null
        return runCatching {
            val uri = URI(raw)
            if (uri.scheme != "com.ryno.classrecorder" || uri.rawAuthority != null ||
                uri.rawPath != "/oauth/callback" || uri.rawFragment != null) return null
            val pairs = uri.rawQuery?.split('&') ?: return null
            val params = mutableMapOf<String, String>()
            for (pair in pairs) {
                val part = pair.split('=', limit = 2)
                if (part.size != 2) return null
                val key = URLDecoder.decode(part[0], "UTF-8")
                val value = URLDecoder.decode(part[1], "UTF-8")
                if (params.put(key, value) != null) return null
            }
            if (!MessageDigest.isEqual(params["state"].orEmpty().toByteArray(), session.state.toByteArray())) return null
            if (params["iss"] != null && params["iss"] != ISSUER) return null
            val code = params["code"]
            val error = params["error"]
            if (error != null && code == null && error.isNotBlank()) Callback(null, true)
            else if (error == null && code != null && code.length in 1..8192 &&
                code.none { it <= ' ' || it == '\u007f' }) Callback(code, false)
            else null
        }.getOrNull()
    }

    fun claimCallback(raw: String, session: Session, now: Long): Callback? {
        val callback = parseCallback(raw, session, now) ?: return null
        return callback.takeIf { active.compareAndSet(session, null) }
    }

    fun fetchTimetable(endpoint: PortalScheduleEndpoint, session: Session, code: String): String {
        check(supports(endpoint))
        val tokenResponse = JSONObject(request(TOKEN,
            form("grant_type" to "authorization_code", "client_id" to CLIENT_ID,
                "redirect_uri" to REDIRECT_URI, "code_verifier" to session.verifier,
                "code" to code, "resource" to RESOURCE)))
        val token = tokenResponse.optString("access_token")
        check(tokenResponse.optString("token_type").equals("Bearer", true) &&
            token.length in 1..8192 && token.none { it <= ' ' || it == '\u007f' })
        // Never follow redirects with a bearer token. Only the exact resource may receive it.
        return request(endpoint.url, bearer = token)
    }

    private fun request(url: String, body: String? = null, bearer: String? = null): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 25_000
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "LectureShelf/0.3.9")
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            if (bearer != null && (status == 429 || status >= 500)) throw PortalUnavailable(status)
            check(status == 200)
            check(conn.contentType?.substringBefore(';')?.trim()?.equals("application/json", true) == true)
            check(conn.contentLength <= MAX_BYTES)
            return conn.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(output.size() + n <= MAX_BYTES)
                    output.write(buffer, 0, n)
                }
                output.toString("UTF-8")
            }
        } finally { conn.disconnect() }
    }
}
