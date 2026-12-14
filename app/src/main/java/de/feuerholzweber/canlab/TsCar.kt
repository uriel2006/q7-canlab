package de.feuerholzweber.canlab

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder

/**
 * Zweiter Dienst der Radio-Firmware: com.ts.tsspeechlib.car.TsCarService (für die Sprachsteuerung gedacht).
 * NUR LESEND: Transaktionen 1–16 (Klima, Fenster, Schiebedach …) sind gesperrt.
 * (Beim Audi-Profil sind Fenster/Schiebedach im Radio ohnehin leere Funktionen.)
 */
object TsCar {
    const val DESCRIPTOR = "com.ts.tsspeechlib.car.ITsSpeechCar"
    const val SERVICE_CLASS = "com.ts.tsspeechlib.car.TsCarService"

    const val LEFT = 19
    const val RIGHT = 20
    const val EMERGENCY = 21
    const val SPEED = 22
    const val EPS = 23
    const val DOORS = 24
    const val RADAR_FR = 25
    const val RADAR_LR = 26
    const val CAMERA = 27
    const val MCU_POWER = 28
    val ALLOWED = setOf(LEFT, RIGHT, EMERGENCY, SPEED, EPS, DOORS, RADAR_FR, RADAR_LR, CAMERA, MCU_POWER)

    @Volatile var binder: IBinder? = null
        private set
    @Volatile var status: String = "nicht verbunden"
        private set
    private var bound = false

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            binder = service; status = "verbunden"
        }
        override fun onServiceDisconnected(name: ComponentName) {
            binder = null; status = "Verbindung verloren"
        }
        override fun onBindingDied(name: ComponentName) {
            binder = null; bound = false; status = "Bindung beendet"
        }
    }

    @Synchronized
    fun connect(ctx: Context) {
        if (bound) return
        val pkg = CarLink.servicePackage ?: "com.ts.MainUI"
        val i = Intent().setComponent(ComponentName(pkg, SERVICE_CLASS))
        bound = try { ctx.applicationContext.bindService(i, conn, Context.BIND_AUTO_CREATE) } catch (e: Exception) { false }
        status = if (bound) "verbinde …" else "Dienst nicht gefunden"
    }

    fun call(code: Int): Reply {
        if (code !in ALLOWED) return Reply.fail(code, "Transaktion $code ist gesperrt")
        val b = binder ?: return Reply.fail(code, "TsCarService nicht verbunden")
        return transactRead(b, DESCRIPTOR, code, null, null)
    }

    /** Anzeigenamen für int[]-Antworten */
    fun names(code: Int, i: Int): String = when (code) {
        RADAR_FR -> listOf("PDC vorn L", "PDC vorn ML", "PDC vorn MR", "PDC vorn R",
            "PDC hinten L", "PDC hinten ML", "PDC hinten MR", "PDC hinten R").getOrElse(i) { "PDC[$i]" }
        RADAR_LR -> listOf("PDC links 1", "PDC links 2", "PDC links 3", "PDC links 4",
            "PDC rechts 1", "PDC rechts 2", "PDC rechts 3", "PDC rechts 4").getOrElse(i) { "Seite[$i]" }
        DOORS -> listOf("Tür VL", "Tür VR", "Tür HL", "Tür HR", "Kofferraum", "Haube").getOrElse(i) { "Tür[$i]" }
        else -> "[$i]"
    }

    val SINGLE = listOf(
        SPEED to "Tempo (CAN, sonst GPS)",
        EPS to "Lenkwinkel (EPS)",
        LEFT to "Blinker links",
        RIGHT to "Blinker rechts",
        EMERGENCY to "Warnblinker",
        CAMERA to "Kamera-Modus",
        MCU_POWER to "MCU-Status"
    )
    val ARRAYS = listOf(RADAR_FR, RADAR_LR, DOORS)
}
