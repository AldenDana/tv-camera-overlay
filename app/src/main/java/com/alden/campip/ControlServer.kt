package com.alden.campip

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Tiny HTTP control port so Home Assistant (rest_command) or a laptop can drive the overlay
 * without touching the remote. GET only, JSON replies.
 *
 *   /show  /hide  /toggle  /status
 *   /volume?level=0..200   /volume/up   /volume/down
 *   /size?s=0..2   /corner?c=0..3   /stats?on=0|1   /target?ms=100..2000
 *   /url?u=<urlencoded rtsp url>   /trigger?code=<android key code>
 */
class ControlServer(private val port: Int, private val service: OverlayService) {

    private val main = Handler(Looper.getMainLooper())
    private val prefs = Prefs(service)
    @Volatile private var socket: ServerSocket? = null

    fun start() {
        thread(name = "campip-http", isDaemon = true) {
            try {
                ServerSocket(port).use { ss ->
                    socket = ss
                    while (!ss.isClosed) {
                        val c = ss.accept()
                        thread(isDaemon = true) { handle(c) }
                    }
                }
            } catch (e: Exception) {
                if (socket?.isClosed != true) Log.w("CamPip", "control server stopped", e)
            }
        }
    }

    fun stop() {
        runCatching { socket?.close() }
    }

    private fun handle(c: Socket) = c.use {
        c.soTimeout = 5000
        val line = c.getInputStream().bufferedReader().readLine() ?: return
        val target = line.split(" ").getOrNull(1) ?: "/"
        val path = target.substringBefore('?').trimEnd('/').ifEmpty { "/" }
        val q = target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
            val (k, v) = it.split('=', limit = 2)
            k to URLDecoder.decode(v, "UTF-8")
        }

        var code = 200
        val body = onMain {
            when (path) {
                "/show" -> service.show()
                "/hide" -> service.hide()
                "/toggle" -> service.toggle()
                "/status", "/" -> Unit
                "/volume" -> q["level"]?.toIntOrNull()?.let { prefs.volumePct = it; service.applySettings() }
                "/volume/up" -> { prefs.volumePct += 10; service.applySettings() }
                "/volume/down" -> { prefs.volumePct -= 10; service.applySettings() }
                "/size" -> q["s"]?.toIntOrNull()?.let { prefs.size = it; service.applySettings() }
                "/corner" -> q["c"]?.toIntOrNull()?.let { prefs.corner = it; service.applySettings() }
                "/stats" -> q["on"]?.let { prefs.showStats = it == "1"; service.applySettings() }
                "/trigger" -> q["code"]?.toIntOrNull()?.let { prefs.triggerKey = it }
                "/target" -> q["ms"]?.toIntOrNull()?.let { prefs.targetDelayMs = it }
                "/url" -> q["u"]?.let { prefs.url = it; service.restartStream() }
                else -> code = 404
            }
            service.status()
        }
        val bytes = (if (code == 404) "{\"error\":\"unknown path\"}" else body).toByteArray()
        val out = c.getOutputStream()
        out.write(
            ("HTTP/1.1 $code ${if (code == 200) "OK" else "Not Found"}\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray()
        )
        out.write(bytes)
        out.flush()
    }

    /** Run on the UI thread (window and player live there) and wait for the result. */
    private fun onMain(block: () -> String): String {
        var result = "{}"
        val done = CountDownLatch(1)
        main.post {
            result = runCatching(block).getOrElse { "{\"error\":\"${it.message}\"}" }
            done.countDown()
        }
        done.await(5, TimeUnit.SECONDS)
        return result
    }
}
