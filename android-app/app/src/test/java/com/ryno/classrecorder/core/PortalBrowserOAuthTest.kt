package com.ryno.classrecorder.core

import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class PortalBrowserOAuthTest {
    @Test fun pkceMatchesRfc7636() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            PortalBrowserOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun authorizationUsesFreshStatePkceAndExactResource() {
        val a = PortalBrowserOAuth.newSession(10)
        val b = PortalBrowserOAuth.newSession(10)
        assertNotEquals(a.state, b.state)
        assertNotEquals(a.verifier, b.verifier)
        val uri = URI(a.authorizationUrl)
        assertEquals("ryno.cloudflareaccess.com", uri.host)
        assertEquals("/cdn-cgi/access/oauth/authorization", uri.path)
        val params = uri.rawQuery.split("&").associate {
            val p = it.split("=", limit = 2)
            p[0] to URLDecoder.decode(p[1], "UTF-8")
        }
        assertEquals(a.state, params["state"])
        assertEquals(PortalBrowserOAuth.REDIRECT_URI, params["redirect_uri"])
        assertEquals(PortalBrowserOAuth.RESOURCE, params["resource"])
        assertEquals(PortalBrowserOAuth.challenge(a.verifier), params["code_challenge"])
        assertEquals("S256", params["code_challenge_method"])
        assertFalse(a.authorizationUrl.contains(a.verifier))
        assertFalse(a.authorizationUrl.contains("client_secret"))
    }

    @Test fun acceptsOnlyExactLiveCallbackAndConsumesOnce() {
        val s = PortalBrowserOAuth.newSession(100)
        val valid = "${PortalBrowserOAuth.REDIRECT_URI}?state=${s.state}&code=sample"
        PortalBrowserOAuth.activate(s)
        assertTrue(PortalBrowserOAuth.canForward(valid, 200))
        assertEquals("sample", PortalBrowserOAuth.claimCallback(valid,s,200)?.code)
        assertNull(PortalBrowserOAuth.claimCallback(valid,s,200))
        assertFalse(PortalBrowserOAuth.canForward(valid,200))
        assertNull(PortalBrowserOAuth.parseCallback(valid,s,s.expiresAt))
        for (bad in listOf(
            valid.replace(s.state,"bad"),
            valid.replace("/oauth/callback","/oauth/callback/extra"),
            valid.replace("com.ryno.classrecorder:","https:"),
            valid.replace(":/oauth","://other/oauth"),
            "$valid#fragment", "$valid&state=${s.state}", "$valid&code=again",
            "$valid&error=denied", "$valid&iss=https%3A%2F%2Fevil.example"
        )) assertNull(bad, PortalBrowserOAuth.parseCallback(bad,s,200))
    }

    @Test fun handlesDeniedCallbackAndRestrictsGoogleAndPortalOrigin() {
        val s = PortalBrowserOAuth.newSession(100)
        assertTrue(PortalBrowserOAuth.parseCallback(
            "${PortalBrowserOAuth.REDIRECT_URI}?state=${s.state}&error=access_denied",s,200)!!.denied)
        assertTrue(PortalBrowserOAuth.supports(PortalScheduleEndpoint.parse("ep.rynowastaken.me")!!))
        assertFalse(PortalBrowserOAuth.supports(PortalScheduleEndpoint.parse("ep.rynowastaken.me:8443")!!))
        assertFalse(PortalBrowserOAuth.supports(PortalScheduleEndpoint.parse("ep.rynowastaken.me.evil.example")!!))
        assertTrue(PortalBrowserOAuth.googleAuthorization("https://accounts.google.com/o/oauth2/auth"))
        assertFalse(PortalBrowserOAuth.googleAuthorization("https://accounts.google.com.evil.example/o/oauth2/auth"))
        assertFalse(PortalBrowserOAuth.googleAuthorization("http://accounts.google.com/o/oauth2/auth"))
    }
}
