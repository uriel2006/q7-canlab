package de.feuerholzweber.canlab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder

/**
 * Läuft im Hintergrund (auch wenn Navi o. Ä. vorne ist), fragt die lesenden
 * Transaktionen zyklisch ab und schreibt nur ÄNDERUNGEN ins CSV.
 * Hört außerdem auf die Broadcasts der Radio-Firmware.
 */
class LoggerService : Service() {
    companion object {
        @Volatile var running = false
            private set
        val BROADCASTS = listOf(
            "com.ts.can.BROADCAST_CAN_INFO",
            "com.ts.can.BROADCAST_CAN_UPT",
            "com.ts.can.BROADCAST_SEND_TRAILER_EVENT_COMPLETED"
        )
    }

    private lateinit var thread: HandlerThread
    private lateinit var h: Handler
    private val prev = HashMap<String, Any>()
    private var interval = 200L
    private var args25: List<Int> = emptyList()
    private var airArg = ""
    private var ticks = 0
    private var receiverOn = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            LogStore.add("BC", i.action ?: "?", "", describe(i.extras))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("canlog").also { it.start() }
        h = Handler(thread.looper)
        startForeground(1, notification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_STICKY
        val p = getSharedPreferences("canlab", MODE_PRIVATE)
        interval = (p.getString("interval", "200")?.toLongOrNull() ?: 200L).coerceIn(50L, 5000L)
        args25 = parseArgs(p.getString("args25", "") ?: "")
        airArg = p.getString("air", "") ?: ""

        running = true
        LogStore.open(this)
        LogStore.add("APP", "start", "", "intervall=${interval}ms args25=$args25 air='$airArg'")
        CarLink.connect(this)
        val filter = IntentFilter().apply { BROADCASTS.forEach { addAction(it) } }
        registerReceiver(receiver, filter)
        receiverOn = true
        h.post(poll)
        return START_STICKY
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            try { pollOnce() } catch (e: Exception) { LogStore.add("APP", "fehler", "", e.toString()) }
            if (++ticks % 25 == 0) LogStore.flush()
            h.postDelayed(this, interval)
        }
    }

    private fun pollOnce() {
        if (CarLink.binder == null) {
            if (prev["conn"] != false) { prev["conn"] = false; LogStore.add("APP", "verbindung", "", CarLink.status) }
            CarLink.connect(this)
            return
        }
        if (prev["conn"] != true) { prev["conn"] = true; LogStore.add("APP", "verbindung", "", CarLink.status) }

        diff("6", CarLink.call(6)) { "$it ${BaseInfo.name(it)}" }
        diff("4", CarLink.call(4)) { "Tür[$it]" }
        diff("5", CarLink.call(5)) { "[$it]" }
        diff("2", CarLink.call(2)) { "[$it]" }
        diff("3", CarLink.call(3)) { "[$it]" }
        diff("1", CarLink.call(1, sArg = airArg)) { "[$it]" }
        for (a in args25) diff("25:$a", CarLink.call(25, iArg = a)) { "[$it]" }
        if (TsCar.binder == null) TsCar.connect(this)
        for ((code, name) in TsCar.SINGLE) diff("car:$code", TsCar.call(code)) { name }
        for (code in TsCar.ARRAYS) diff("car:$code", TsCar.call(code)) { TsCar.names(code, it) }
    }

    private fun diff(key: String, r: Reply, name: (Int) -> String) {
        if (!r.ok) {
            val e = r.error ?: "?"
            if (prev["$key!"] != e) { prev["$key!"] = e; LogStore.add(key, "fehler", "", e) }
            return
        }
        prev.remove("$key!")
        val a = r.arr()
        if (a != null) {
            val old = prev[key] as? IntArray
            if (old == null) {
                LogStore.add(key, "start", "", a.joinToString(","))
            } else {
                for (i in a.indices) {
                    val o = if (i < old.size) old[i] else null
                    if (o != a[i]) LogStore.add(key, name(i), o?.toString() ?: "", a[i].toString())
                }
            }
            prev[key] = a.copyOf()
        } else {
            val txt = r.printableStr()
            val single = if (r.bytes.size - r.start == 4) r.firstInt?.toString() else null
            val hx = txt ?: single ?: r.payloadHex()
            val old = prev[key] as? String
            if (old != hx) {
                LogStore.add(key, if (txt != null) "text" else "roh", old ?: "", hx)
                prev[key] = hx
            }
        }
    }

    private fun describe(b: Bundle?): String {
        if (b == null) return "(keine Extras)"
        return b.keySet().sorted().joinToString(" | ") { k ->
            @Suppress("DEPRECATION")
            val v = b.get(k)
            val s = when (v) {
                is IntArray -> v.contentToString()
                is ByteArray -> v.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                is LongArray -> v.contentToString()
                is FloatArray -> v.contentToString()
                is BooleanArray -> v.contentToString()
                is Array<*> -> v.contentToString()
                else -> v.toString()
            }
            "$k=$s"
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("log", "CAN-Logger", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "log")
            .setContentTitle("Q7 CAN-Lab")
            .setContentText("Logger läuft")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        if (receiverOn) { try { unregisterReceiver(receiver) } catch (_: Exception) { } }
        LogStore.add("APP", "stopp", "", "")
        LogStore.close()
        thread.quitSafely()
        super.onDestroy()
    }
}
