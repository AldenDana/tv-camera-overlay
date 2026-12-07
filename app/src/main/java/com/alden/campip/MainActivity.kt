package com.alden.campip

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

/** Settings screen, driven with the TV remote. Changes apply live to an open camera window. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        OverlayService.send(this, null) // make sure the control port is up

        b(R.id.permission).setOnClickListener {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }
        b(R.id.toggle).setOnClickListener { OverlayService.send(this, OverlayService.ACTION_TOGGLE); later() }
        b(R.id.key).setOnClickListener {
            if (KeyService.instance == null) {
                b(R.id.key).text = "Remote button: first turn on Camera Overlay in Settings > Accessibility"
                return@setOnClickListener
            }
            b(R.id.key).text = "Press the remote button you want to use now…"
            KeyService.learner = { code ->
                refresh()
                if (code < 0) b(R.id.key).text = "That button is needed to move around the TV. Choose again"
            }
        }
        b(R.id.volDown).setOnClickListener { prefs.volumePct -= 10; apply() }
        b(R.id.volUp).setOnClickListener { prefs.volumePct += 10; apply() }
        b(R.id.size).setOnClickListener { prefs.size += 1; apply() }
        b(R.id.corner).setOnClickListener { prefs.corner += 1; apply() }
        b(R.id.stats).setOnClickListener { prefs.showStats = !prefs.showStats; apply() }
        b(R.id.target).setOnClickListener {
            val steps = intArrayOf(150, 250, 400, 700)
            prefs.targetDelayMs = steps[(steps.indexOf(prefs.targetDelayMs) + 1).mod(steps.size)]
            apply()
        }

        val title = findViewById<EditText>(R.id.title).apply { setText(prefs.title) }
        val url = findViewById<EditText>(R.id.url).apply { setText(prefs.url) }
        b(R.id.save).setOnClickListener {
            val urlChanged = url.text.toString().trim() != prefs.url
            prefs.title = title.text.toString()
            prefs.url = url.text.toString()
            apply()
            if (urlChanged) OverlayService.instance?.restartStream()
        }
        findViewById<TextView>(R.id.port).text =
            "Home Assistant control: http://${localIp()}:${Prefs.CONTROL_PORT}/toggle  (also /show, /hide, /volume?level=0-200)"
        refresh()
        b(R.id.toggle).requestFocus()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun apply() {
        OverlayService.send(this, OverlayService.ACTION_APPLY)
        refresh()
    }

    private fun later() = main.postDelayed({ refresh() }, 400)

    @SuppressLint("SetTextI18n")
    private fun refresh() {
        val canDraw = Settings.canDrawOverlays(this)
        val showing = OverlayService.instance?.isShowing() == true
        b(R.id.permission).visibility = if (canDraw) android.view.View.GONE else android.view.View.VISIBLE
        val key = prefs.triggerKey
        b(R.id.key).text = when {
            KeyService.instance == null -> "Remote button: needs Accessibility turned on (press for help)"
            key == 0 -> "Remote button: none, press here to choose one"
            else -> "Remote button: ${keyName(key)} (press here to change)"
        }
        b(R.id.toggle).text = if (showing) "Hide camera" else "Show camera"
        findViewById<TextView>(R.id.volume).text = "${prefs.volumePct}%"
        b(R.id.size).text = "Window size: ${Prefs.SIZE_NAMES[prefs.size]}"
        b(R.id.corner).text = "Position: ${Prefs.CORNERS[prefs.corner]}"
        b(R.id.target).text = "Delay target: ${prefs.targetDelayMs} ms (lower = closer to live, more stutter on bad Wi-Fi)"
        b(R.id.stats).text = "Delay info on the window: ${if (prefs.showStats) "On" else "Off"}"
        findViewById<TextView>(R.id.status).text = when {
            !canDraw -> "Needs permission to draw over other apps."
            showing -> "Camera window is open. Press Home to go back to TV; it stays on top."
            else -> "Camera window is closed."
        }
    }

    override fun onPause() {
        KeyService.learner = null
        super.onPause()
    }

    private fun keyName(code: Int) =
        android.view.KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ').lowercase()
            .replaceFirstChar { it.uppercase() }

    private fun b(id: Int) = findViewById<Button>(id)

    private fun localIp(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address }?.hostAddress
    }.getOrNull() ?: "<tv-ip>"
}
