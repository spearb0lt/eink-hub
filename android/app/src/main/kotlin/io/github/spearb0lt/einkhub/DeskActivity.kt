package io.github.spearb0lt.einkhub

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Toast

/**
 * Desk mode: a full-screen clock and weather board. It follows the reader's normal sleep timeout
 * unless "Keep awake" is set to "while charging" or "always" in Weather settings. With
 * "Refresh: manual only" it only fetches when tapped.
 * Tap to refresh the weather, Back to leave.
 */
class DeskActivity : Activity() {
    private lateinit var board: View
    private var wx: Weather? = null
    private lateinit var style: BoardStyle
    private val handler = Handler(Looper.getMainLooper())

    /** Redraw just after each minute boundary so the clock stays right. */
    private val minute = object : Runnable {
        override fun run() {
            board.invalidate()
            val now = System.currentTimeMillis()
            handler.postDelayed(this, 60_000 - now % 60_000 + 200)
        }
    }

    /** Weather every 30 minutes while on screen. */
    private val half = object : Runnable {
        override fun run() {
            refresh(force = false)
            handler.postDelayed(this, 30 * 60 * 1000L)
        }
    }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = applyKeepAwake(i)
    }

    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handler.postDelayed({ refresh(force = false) }, 1500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        board = object : View(this) {
            override fun onDraw(c: Canvas) {
                Board.draw(
                    c, width, height, wx, System.currentTimeMillis(),
                    WeatherStore.hours(context), WeatherStore.days(context), clock = true,
                    footer = footer(), place = WeatherStore.place(context), st = style,
                )
            }
        }
        board.setOnClickListener { refresh(force = true) }
        setContentView(board)
    }

    override fun onResume() {
        super.onResume()
        wx = WeatherStore.load(this)
        style = WeatherStore.style(this)
        // dark board: draw normally, invert the whole view through a layer paint
        if (style.dark) board.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = Board.invert })
        else board.setLayerType(View.LAYER_TYPE_NONE, null)
        WeatherSync.listener = { ok ->
            if (ok) wx = WeatherStore.load(this)
            board.invalidate()
        }
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::applyKeepAwake)
        runCatching { getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(net) }
        handler.post(minute)
        handler.post(half)
    }

    override fun onPause() {
        super.onPause()
        WeatherSync.listener = null
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(battery) }
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(net) }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun applyKeepAwake(i: Intent) {
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val keep = when (WeatherStore.keepAwake(this)) {
            WeatherStore.KEEP_ALWAYS -> true
            WeatherStore.KEEP_CHARGING -> plugged
            else -> false
        }
        if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun refresh(force: Boolean) {
        if (WeatherStore.place(this) == null) return
        if (!Sync.isOnline(this)) {
            if (force) Toast.makeText(this, "Offline. Showing the last saved weather.", Toast.LENGTH_SHORT).show()
            board.invalidate()
            return
        }
        if (!force && (!WeatherStore.autoRefresh(this) || !WeatherSync.isStale(this, 15 * 60 * 1000L))) return
        if (!WeatherSync.isRunning) WeatherSync.startAsync(this)
    }

    private fun footer(): String {
        val w = wx ?: return "Tap to refresh  ·  Back to leave"
        val off = if (Sync.isOnline(this)) "" else "  ·  offline"
        return "Weather updated ${Ago.of(w.fetchedAt)}$off  ·  tap to refresh  ·  Back to leave"
    }
}

object Ago {
    fun of(ms: Long): String {
        val m = (System.currentTimeMillis() - ms) / 60000
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 48 * 60 -> "${m / 60} h ago"
            else -> "${m / 1440} d ago"
        }
    }
}
