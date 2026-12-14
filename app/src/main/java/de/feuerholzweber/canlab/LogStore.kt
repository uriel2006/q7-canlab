package de.feuerholzweber.canlab

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** CSV-Log: zeit;quelle;feld;alt;neu  –  liegt unter Download/Q7CanLab/ */
object LogStore {
    private val recentLines = ArrayDeque<String>()
    private var writer: BufferedWriter? = null
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.GERMANY)

    @Volatile var file: File? = null
        private set
    @Volatile var listener: (() -> Unit)? = null

    @Synchronized
    fun open(ctx: Context) {
        closeInternal()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date())
        val dir = pickDir(ctx)
        dir.mkdirs()
        val f = File(dir, "canlab_$stamp.csv")
        writer = f.bufferedWriter()
        writer?.write("zeit;quelle;feld;alt;neu\n")
        file = f
    }

    private fun pickDir(ctx: Context): File {
        val granted = ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        if (granted) {
            val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Q7CanLab")
            if (pub.exists() || pub.mkdirs()) return pub
        }
        return File(ctx.getExternalFilesDir(null), "logs")
    }

    private fun clean(s: String) = s.replace(';', ',').replace('\n', ' ')

    fun add(src: String, field: String, old: String, new: String) {
        synchronized(this) {
            val line = "${timeFmt.format(Date())};${clean(src)};${clean(field)};${clean(old)};${clean(new)}"
            try { writer?.apply { write(line); write("\n") } } catch (_: Exception) { }
            recentLines.addLast(line)
            while (recentLines.size > 400) recentLines.removeFirst()
        }
        listener?.invoke()
    }

    @Synchronized fun flush() { try { writer?.flush() } catch (_: Exception) { } }

    @Synchronized fun close() = closeInternal()

    private fun closeInternal() {
        try { writer?.flush(); writer?.close() } catch (_: Exception) { }
        writer = null
    }

    @Synchronized fun recent(n: Int = 80): List<String> = recentLines.toList().takeLast(n)
}
