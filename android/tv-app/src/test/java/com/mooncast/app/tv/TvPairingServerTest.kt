package com.mooncast.app.tv

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class TvPairingServerTest {

    private fun open(url: String, method: String = "GET"): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3000
            readTimeout = 3000
        }

    @Test
    fun requiresSessionTokenForPairingEndpoints() {
        val context: Context = RuntimeEnvironment.getApplication()
        val received = CopyOnWriteArrayList<TvPairingPayload>()
        val server = TvPairingServer(context) { payload ->
            received.add(payload)
            TvPushResult(true, "登录成功")
        }
        val base = server.start() ?: error("server start failed")
        try {
            assertTrue(base.contains("/p/${server.sessionToken}/"))
            val root = "http://127.0.0.1:${server.listenPort}"

            // 未携带随机令牌访问根路径或 /push 必须返回 404
            val noTokenGet = open("$root/")
            assertEquals(404, noTokenGet.responseCode)
            noTokenGet.disconnect()

            val noTokenPost = open("$root/push", "POST").apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write("""{"username":"evil"}""".toByteArray(Charsets.UTF_8)) }
            }
            assertEquals(404, noTokenPost.responseCode)
            noTokenPost.disconnect()
            assertTrue(received.isEmpty())

            // 携带有效令牌访问配对页与推送接口正常
            val okGet = open("$root/p/${server.sessionToken}/")
            assertEquals(200, okGet.responseCode)
            val html = okGet.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            assertTrue(html.contains("/p/${server.sessionToken}/push"))
            okGet.disconnect()

            val body = """{"server_url":"http://192.168.1.10:5220","username":"alice","password":"secret"}""".toByteArray(Charsets.UTF_8)
            val okPost = open("$root/p/${server.sessionToken}/push", "POST").apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setFixedLengthStreamingMode(body.size)
                outputStream.use { it.write(body) }
            }
            assertEquals(200, okPost.responseCode)
            okPost.inputStream.use { it.readBytes() }
            okPost.disconnect()
            assertEquals(1, received.size)
            assertEquals("alice", received[0].username)
        } finally {
            server.stop()
        }
    }
}
