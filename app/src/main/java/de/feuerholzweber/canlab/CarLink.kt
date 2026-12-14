package de.feuerholzweber.canlab

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel

/**
 * Zugriff auf com.ts.can.carinfo.CarInfoService (Radio-Firmware, com.ts.MainUI).
 * NUR LESEND: Transaktionen 19 (SendCmd) und 20–24 (Uart…) schreiben auf Bus/MCU
 * und sind hier hart gesperrt.
 */
object CarLink {
    const val DESCRIPTOR = "com.ts.can.carinfo.ICarInfoService"
    const val SERVICE_CLASS = "com.ts.can.carinfo.CarInfoService"
    val ALLOWED = setOf(1, 2, 3, 4, 5, 6, 25, 26)

    @Volatile var binder: IBinder? = null
        private set
    @Volatile var status: String = "nicht verbunden"
        private set
    @Volatile var servicePackage: String? = null
        private set

    private var bound = false

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            binder = service
            status = "verbunden (${name.packageName})"
        }
        override fun onServiceDisconnected(name: ComponentName) {
            binder = null
            status = "Verbindung verloren"
        }
        override fun onBindingDied(name: ComponentName) {
            binder = null
            bound = false
            status = "Bindung beendet – wird neu verbunden"
        }
    }

    @Synchronized
    fun connect(ctx: Context) {
        if (bound) return
        val app = ctx.applicationContext
        val pkg = findServicePackage(app) ?: "com.ts.MainUI"
        servicePackage = pkg
        val intent = Intent().setComponent(ComponentName(pkg, SERVICE_CLASS))
        bound = try {
            app.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            status = "Fehler beim Binden: $e"
            false
        }
        if (bound) status = "verbinde mit $pkg …"
        else if (!status.startsWith("Fehler")) status = "Dienst nicht gefunden ($pkg)"
    }

    private fun findServicePackage(ctx: Context): String? = try {
        ctx.packageManager.getInstalledPackages(PackageManager.GET_SERVICES)
            .firstOrNull { pi -> pi.services?.any { it.name == SERVICE_CLASS } == true }
            ?.packageName
    } catch (e: Exception) {
        null
    }

    /** Führt eine lesende Transaktion aus. sArg/iArg werden in dieser Reihenfolge geschrieben. */
    fun call(code: Int, sArg: String? = null, iArg: Int? = null): Reply {
        if (code !in ALLOWED) return Reply.fail(code, "Transaktion $code ist gesperrt")
        val b = binder ?: return Reply.fail(code, "nicht verbunden")
        return transactRead(b, DESCRIPTOR, code, sArg, iArg)
    }
}

/** Gemeinsamer Binder-Aufruf mit Auswertung der Antwort (int, int[], String, Hex). */
fun transactRead(b: IBinder, descriptor: String, code: Int, sArg: String?, iArg: Int?): Reply {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    try {
        data.writeInterfaceToken(descriptor)
        if (sArg != null) data.writeString(sArg)
        if (iArg != null) data.writeInt(iArg)
        if (!b.transact(code, data, reply, 0)) return Reply.fail(code, "transact = false")

        val bytes = try { reply.marshall() } catch (e: Exception) { ByteArray(0) }
        reply.setDataPosition(0)
        val exc = try { reply.readException(); null } catch (e: Exception) { e.toString() }
        val start = reply.dataPosition()
        val end = reply.dataSize()
        val avail = end - start

        var firstInt: Int? = null
        if (avail >= 4) { reply.setDataPosition(start); firstInt = reply.readInt() }

        var ints: IntArray? = null
        if (avail >= 4) {
            reply.setDataPosition(start)
            val n = reply.readInt()
            if (n in 0..4096 && avail - 4 >= n * 4) ints = IntArray(n) { reply.readInt() }
        }

        var str: String? = null
        if (avail >= 4) {
            reply.setDataPosition(start)
            val n = reply.readInt()
            if (n in 0..2048 && avail - 4 >= n * 2) {
                reply.setDataPosition(start)
                str = try { reply.readString() } catch (e: Exception) { null }
            }
        }
        return Reply(code, exc, bytes, start, ints, str, firstInt)
    } catch (e: Exception) {
        return Reply.fail(code, e.toString())
    } finally {
        data.recycle()
        reply.recycle()
    }
}

class Reply(
    val code: Int,
    val error: String?,
    val bytes: ByteArray,
    val start: Int,
    val ints: IntArray?,
    val str: String?,
    val firstInt: Int?
) {
    val ok: Boolean get() = error == null

    /** int[] nur dann, wenn es sicher ein Array ist (mehr als 1 Element). */
    fun arr(): IntArray? = ints?.takeIf { it.size > 1 }

    /** Text-Antwort (z. B. Klima "20.0℃"), nur wenn sie wie lesbarer Text aussieht. */
    fun printableStr(): String? = str?.takeIf { it.isNotEmpty() && it.none { c -> c.isISOControl() } }

    /** true, wenn alle Nutzdaten 0 sind (Längenangabe eines Arrays ausgenommen). */
    fun isAllZero(): Boolean {
        val a = ints
        if (a != null) return a.all { it == 0 }
        val s = minOf(start, bytes.size)
        return bytes.copyOfRange(s, bytes.size).all { it.toInt() == 0 }
    }

    /** Kompakte, vollständige Darstellung für Scans und Logs. */
    fun full(): String {
        if (!ok) return "FEHLER $error"
        val a = ints
        if (a != null && a.size > 1) return if (a.all { it == 0 }) "int[${a.size}] alles 0" else "int[${a.size}] ${a.joinToString(",")}"
        printableStr()?.let { return "\"$it\"" }
        return "int=${firstInt ?: "-"} hex=${payloadHex()}"
    }

    fun payloadHex(): String {
        val s = minOf(start, bytes.size)
        return bytes.copyOfRange(s, bytes.size).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun short(): String {
        if (!ok) return "Fehler: $error"
        val a = arr()
        if (a != null) return "int[${a.size}]"
        printableStr()?.let { return "\"$it\"" }
        val p = payloadHex()
        val fi = firstInt?.let { "$it" } ?: "-"
        return "$fi  [${if (p.length > 40) p.take(40) + "…" else p}]"
    }

    fun describe(): String = buildString {
        append("Transaktion $code   ok=$ok")
        error?.let { append("\nFehler: $it") }
        append("\nAntwort: ${bytes.size} Bytes (Nutzdaten ab Byte $start)")
        firstInt?.let { append("\nerstes Int: $it  (0x${Integer.toHexString(it)})") }
        ints?.let { append("\nals int[${it.size}]: ${it.joinToString(", ")}") }
        str?.let { append("\nals String: \"$it\"") }
        append("\n\nHex:\n")
        append(hexDump(bytes))
    }

    companion object {
        fun fail(code: Int, msg: String) = Reply(code, msg, ByteArray(0), 0, null, null, null)
    }
}

fun hexDump(b: ByteArray, max: Int = 2048): String {
    val sb = StringBuilder()
    val n = minOf(b.size, max)
    var i = 0
    while (i < n) {
        sb.append(String.format("%04x  ", i))
        val end = minOf(i + 16, n)
        for (j in i until end) sb.append(String.format("%02x ", b[j].toInt() and 0xff))
        for (j in end until i + 16) sb.append("   ")
        sb.append(' ')
        for (j in i until end) {
            val c = b[j].toInt() and 0xff
            sb.append(if (c in 32..126) c.toChar() else '.')
        }
        sb.append('\n')
        i += 16
    }
    if (b.size > max) sb.append("… (${b.size - max} Bytes mehr)\n")
    return sb.toString()
}

/** "0-31,40,50-52" → Liste, max. 256 Einträge */
fun parseArgs(text: String): List<Int> {
    val out = ArrayList<Int>()
    for (part in text.split(',', ' ', ';')) {
        val p = part.trim()
        if (p.isEmpty()) continue
        val r = p.split('-')
        try {
            if (r.size == 2) {
                val a = r[0].trim().toInt()
                val z = r[1].trim().toInt()
                for (v in a..z) { out += v; if (out.size >= 256) return out }
            } else {
                out += p.toInt()
            }
        } catch (_: NumberFormatException) { }
        if (out.size >= 256) return out
    }
    return out
}
