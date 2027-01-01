package com.ryno.classrecorder.core

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

@ConsistentCopyVisibility
internal data class PortalScheduleEndpoint private constructor(
    val host: String,
    val port: Int
) {
    val origin: String = URI("https", null, host, port, null, null, null).toString()
    val url: String = "$origin$TIMETABLE_PATH"
    val dashboardUrl: String = "$origin/"

    fun isPortalPage(url: String): Boolean = httpsUri(url)?.let {
        it.host.equals(host, ignoreCase = true) && canonicalPort(it.port) == port
    } == true

    fun isTimetablePage(url: String): Boolean =
        isPortalPage(url) && httpsUri(url)?.rawPath == TIMETABLE_PATH

    private val identityHosts: Set<String>
        get() = if (host == "ep.rynowastaken.me") PERSONAL_PORTAL_IDENTITY_HOSTS else emptySet()

    fun identityHost(url: String): String? {
        val uri = httpsUri(url) ?: return null
        if (canonicalPort(uri.port) != -1 || uri.rawFragment != null) return null
        val identityHost = uri.host.lowercase(Locale.ROOT)
        // Discord Push is a separate, owner-configured issuer. Only its two
        // browser navigation routes belong to the ePortal authentication flow.
        if (host == "ep.rynowastaken.me" && port == -1 && identityHost == DISCORD_PUSH_HOST) {
            return identityHost.takeIf { uri.rawPath in DISCORD_PUSH_NAVIGATION_PATHS }
        }
        return identityHost.takeIf { it in identityHosts }
    }

    val signInMethods: String
        get() = if (identityHosts.isEmpty()) "Enter your email code to sign in."
        else "Choose Discord Push, Discord, osu!, or an email code. Google sign-in requires a browser."

    companion object {
        const val TIMETABLE_PATH = "/api/class-schedule"
        private const val CLOUDFLARE_ACCESS_SUFFIX = ".cloudflareaccess.com"
        private const val DISCORD_PUSH_HOST = "discord-access-oidc-pilot.rynowastaken.workers.dev"
        private val DISCORD_PUSH_NAVIGATION_PATHS = setOf("/api/auth/oauth2/authorize", "/approval")
        private val PERSONAL_PORTAL_IDENTITY_HOSTS = setOf(
            "discord-access-oidc.rynowastaken.workers.dev",
            "osu-access-oidc.rynowastaken.workers.dev",
            "discord.com",
            "osu.ppy.sh"
        )

        fun parse(input: String): PortalScheduleEndpoint? {
            val trimmed = input.trim()
            val candidate = if ("://" in trimmed) trimmed else {
                if ('.' !in trimmed.substringBefore('/')) return null
                "https://$trimmed"
            }
            val uri = httpsUri(candidate) ?: return null
            if (uri.rawPath !in listOf("", "/", TIMETABLE_PATH)) return null
            return PortalScheduleEndpoint(uri.host.lowercase(Locale.ROOT), canonicalPort(uri.port))
        }

        fun accessHost(url: String): String? {
            val uri = httpsUri(url) ?: return null
            val host = uri.host.lowercase(Locale.ROOT)
            if (canonicalPort(uri.port) != -1 || !host.endsWith(CLOUDFLARE_ACCESS_SUFFIX)) {
                return null
            }
            val label = host.removeSuffix(CLOUDFLARE_ACCESS_SUFFIX)
            if (label.isEmpty() || '.' in label) return null
            return host.takeIf { uri.rawPath.startsWith("/cdn-cgi/access/") }
        }

        private fun canonicalPort(port: Int): Int = if (port == 443) -1 else port

        private fun httpsUri(url: String): URI? {
            val uri = try {
                URI(url)
            } catch (_: URISyntaxException) {
                return null
            }
            return uri.takeIf {
                it.scheme.equals("https", ignoreCase = true) && it.host != null && it.userInfo == null &&
                    (it.port == -1 || it.port in 1..65535)
            }
        }
    }
}
