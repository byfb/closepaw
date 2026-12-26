package ai.closepaw.auth

import ai.closepaw.auth.OAuthCallbackServer.CallbackResult
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthCallbackServerTest {
    private fun callback(port: Int, target: String): String = Socket("127.0.0.1", port).use { client ->
        client.soTimeout = 2000
        client.getOutputStream().write("GET $target HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
        client.getInputStream().bufferedReader().readText()
    }

    @Test fun unrelatedConnectionsAndExpiredAttemptsDoNotConsumeTheActiveSignIn() {
        val server = OAuthCallbackServer("active", port = 0)
        assertTrue(server.start())
        val port = server.localPort
        try {
            val result = CompletableFuture.supplyAsync { server.waitForCallback() }
            Socket("127.0.0.1", port).close()
            for (target in listOf(
                "/favicon.ico", "/wrong?code=bad&state=active",
                "/auth/callback?code=stale&state=expired", "/auth/callback?state=expired&error=denied",
                "/auth/callback?state=active&code=%XZ", "/auth/callback?state=active&code=",
            )) {
                assertTrue(callback(port, target).startsWith("HTTP/1.1 400"))
                assertFalse(result.isDone)
            }
            val html = callback(port, "/auth/callback?state=active&code=test%2Bvalue")
            assertTrue(html.startsWith("HTTP/1.1 200"))
            assertTrue(html.contains("Cache-Control: no-store"))
            assertFalse(html.contains("test%2Bvalue"))
            assertFalse(html.contains("http-equiv=\"refresh\""))
            assertEquals(CallbackResult.Success("test+value"), result.get(2, TimeUnit.SECONDS))
        } finally {
            server.stop()
        }
    }

    @Test fun matchingDenialEndsSignInAndPortCanBeUsedAgain() {
        val first = OAuthCallbackServer("one", port = 0)
        assertTrue(first.start())
        val port = first.localPort
        try {
            val result = CompletableFuture.supplyAsync { first.waitForCallback() }
            assertTrue(callback(port, "/auth/callback?state=one&error=access_denied").startsWith("HTTP/1.1 400"))
            assertEquals(CallbackResult.Error("Sign-in was cancelled."), result.get(2, TimeUnit.SECONDS))
        } finally {
            first.stop()
        }
        val next = OAuthCallbackServer("two", port = port)
        try { assertTrue(next.start()) } finally { next.stop() }
    }

    @Test fun timeoutAndCancellationStillReleaseTheListener() {
        val server = OAuthCallbackServer("test", port = 0, timeoutMs = 100)
        assertTrue(server.start())
        try {
            assertEquals(CallbackResult.Error("Sign-in timed out. Please try again."), server.waitForCallback())
        } finally {
            server.stop()
        }
        val other = OAuthCallbackServer("test", port = 0)
        assertTrue(other.start())
        val pending = CompletableFuture.supplyAsync { other.waitForCallback() }
        other.stop()
        assertTrue(pending.get(2, TimeUnit.SECONDS) is CallbackResult.Error)
    }
}
