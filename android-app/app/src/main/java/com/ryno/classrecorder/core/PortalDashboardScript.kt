package com.ryno.classrecorder.core

/**
 * Runs only inside the user-opened, validated HTTPS portal WebView. No JS bridge,
 * handoff of credentials/cookies, redirect, or networking outside this origin.
 * A random, per-request key lets native code read the completed result once.
 */
internal object PortalDashboardScript {
    const val MAX_BODY_BYTES = 131072

    private fun keyLiteral(key: String): String {
        require(key.matches(Regex("[a-zA-Z0-9_-]{1,100}")))
        return "'$key'"
    }

    // PortalScheduleEndpoint canonicalizes this as an HTTPS URI (no quotes,
    // user info, path or fragment). Still keep every fetch scoped to its origin.
    fun start(endpoint: PortalScheduleEndpoint, key: String, timeoutMs: Long): String {
        val slot = keyLiteral(key)
        val origin = endpoint.origin
        return """
            (() => {
                if (window !== window.top || location.origin !== '$origin' ||
                    location.pathname === '${PortalScheduleEndpoint.TIMETABLE_PATH}' ||
                    document.visibilityState !== 'visible' || document.readyState === 'loading' ||
                    window[$slot]) return false;
                const state = {controller: new AbortController(), done: false, body: ''};
                window[$slot] = state;
                state.timeout = setTimeout(() => state.controller.abort(), ${timeoutMs.coerceIn(1L, 8_000L)});
                (async () => {
                    try {
                        const reply = await fetch('${PortalScheduleEndpoint.TIMETABLE_PATH}', {
                            method: 'GET', credentials: 'same-origin', mode: 'same-origin',
                            redirect: 'error', cache: 'no-store', referrerPolicy: 'same-origin',
                            headers: {'Accept': 'application/json'}, signal: state.controller.signal
                        });
                        if (!reply.ok || reply.redirected || reply.url !== '$origin${PortalScheduleEndpoint.TIMETABLE_PATH}' ||
                            !reply.body || Number(reply.headers.get('Content-Length')) > $MAX_BODY_BYTES) return;
                        const reader = reply.body.getReader();
                        const decoder = new TextDecoder('utf-8', {fatal: true});
                        let size = 0, result = '';
                        while (true) {
                            const chunk = await reader.read();
                            if (chunk.done) break;
                            size += chunk.value.byteLength;
                            if (size > $MAX_BODY_BYTES) {
                                state.controller.abort();
                                return;
                            }
                            result += decoder.decode(chunk.value, {stream: true});
                        }
                        result += decoder.decode();
                        state.body = result;
                    } catch (_) {
                        // Redirects, login/network errors and aborted probes are not imports.
                    } finally {
                        clearTimeout(state.timeout);
                        state.done = true;
                    }
                })();
                return true;
            })()
        """.trimIndent()
    }

    fun read(endpoint: PortalScheduleEndpoint, key: String): String {
        val slot = keyLiteral(key)
        return """
            (() => {
                if (location.origin !== '${endpoint.origin}' || document.visibilityState !== 'visible') return null;
                const state = window[$slot];
                return state?.done ? (typeof state.body === 'string' && state.body.length <= $MAX_BODY_BYTES ? state.body : '') : null;
            })()
        """.trimIndent()
    }

    fun abort(endpoint: PortalScheduleEndpoint, key: String): String {
        val slot = keyLiteral(key)
        return """
            (() => {
                if (location.origin !== '${endpoint.origin}') return;
                const state = window[$slot];
                if (state) {
                    clearTimeout(state.timeout);
                    state.controller.abort();
                    delete window[$slot];
                }
            })()
        """.trimIndent()
    }
}
