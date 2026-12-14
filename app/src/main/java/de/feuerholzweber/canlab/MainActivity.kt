package de.feuerholzweber.canlab

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import java.io.File
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import android.content.pm.ApplicationInfo
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var worker: HandlerThread
    private lateinit var bg: Handler
    private val prefs by lazy { getSharedPreferences("canlab", MODE_PRIVATE) }

    private lateinit var status: TextView
    private lateinit var pages: List<View>
    private var page = 0
    @Volatile private var resumed = false

    // Live
    private lateinit var liveLeft: TextView
    private lateinit var liveRight: TextView
    private lateinit var hideZero: CheckBox
    private val last = HashMap<String, Int>()
    private val changedAt = HashMap<String, Long>()

    // Explorer
    private val codes = listOf(
        1 to "1  requestCarAirInfo(String)",
        2 to "2  Klima-Temp links",
        3 to "3  Klima-Temp rechts",
        4 to "4  requestCarDoorInfo",
        5 to "5  requestCarIllInfo",
        6 to "6  requestCarBaseInfo",
        25 to "25 requestCanRecevieData(int)",
        26 to "26 requestInfo(String,int)"
    )
    private lateinit var exCode: Spinner
    private lateinit var exStr: EditText
    private lateinit var exInt: EditText
    private lateinit var exOut: TextView

    // Logger
    private lateinit var lgInterval: EditText
    private lateinit var lgArgs25: EditText
    private lateinit var lgAir: EditText
    private lateinit var lgMark: EditText
    private lateinit var lgOut: TextView
    private lateinit var lgInfo: TextView
    private val logRefreshPending = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        worker = HandlerThread("canui").also { it.start() }
        bg = Handler(worker.looper)

        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        CarLink.connect(this)
        TsCar.connect(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 8, 16, 8)
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Live", "Explorer", "Logger").forEachIndexed { i, t ->
            bar.addView(Button(this).apply {
                text = t
                textSize = 18f
                setOnClickListener { show(i) }
            })
        }
        bar.addView(Button(this).apply {
            text = "Update"
            textSize = 18f
            setOnClickListener { checkUpdate() }
            setOnLongClickListener { askToken("Lese-Token für das private GitHub-Repo (leer lassen, wenn das Repo öffentlich ist):"); true }
        })
        status = TextView(this).apply { textSize = 14f; setPadding(24, 0, 0, 0) }
        bar.addView(status)
        root.addView(bar)

        val frame = FrameLayout(this)
        pages = listOf(buildLive(), buildExplorer(), buildLogger())
        pages.forEach { frame.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        root.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)

        LogStore.listener = {
            if (logRefreshPending.compareAndSet(false, true)) {
                ui.postDelayed({ logRefreshPending.set(false); refreshLog() }, 300)
            }
        }
        show(0)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        CarLink.connect(this)
        TsCar.connect(this)
        ui.post(statusTick)
        if (page == 0) { bg.removeCallbacks(livePoll); bg.post(livePoll) }
        refreshLog()
    }

    override fun onPause() {
        resumed = false
        bg.removeCallbacks(livePoll)
        ui.removeCallbacks(statusTick)
        super.onPause()
    }

    override fun onDestroy() {
        LogStore.listener = null
        worker.quitSafely()
        super.onDestroy()
    }

    private fun show(i: Int) {
        hideKeyboard()
        page = i
        pages.forEachIndexed { idx, v -> v.visibility = if (idx == i) View.VISIBLE else View.GONE }
        bg.removeCallbacks(livePoll)
        if (i == 0 && resumed) bg.post(livePoll)
        if (i == 2) refreshLog()
    }

    private val statusTick = object : Runnable {
        override fun run() {
            status.text = "Radio: ${CarLink.status} / Car: ${TsCar.status}   ·   Logger: ${if (LoggerService.running) "AN" else "aus"}   ·   Build ${myBuild()}"
            if (resumed) ui.postDelayed(this, 1000)
        }
    }

    private fun mono(size: Float = 15f) = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = size
    }

    private fun label(t: String) = TextView(this).apply { text = t; textSize = 15f; setPadding(0, 16, 0, 0) }

    private fun edit(hint: String, value: String, number: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setText(value)
        textSize = 16f
        setSingleLine(true)
        imeOptions = EditorInfo.IME_ACTION_DONE
        if (number) inputType = InputType.TYPE_CLASS_NUMBER
        setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
    }

    private fun hideKeyboard() {
        val v = currentFocus ?: window.decorView
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
        currentFocus?.clearFocus()
    }

    // -------------------------------------------------------------- Update

    private fun myBuild(): Long = try {
        packageManager.getPackageInfo(packageName, 0).longVersionCode
    } catch (e: Exception) { 0L }

    private fun showMsg(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun askToken(msg: String, after: () -> Unit = { checkUpdate() }) {
        val et = EditText(this).apply {
            setText(prefs.getString("ghToken", "") ?: "")
            hint = "github_pat_…"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("GitHub-Token")
            .setMessage(msg)
            .setView(et)
            .setPositiveButton("Speichern & suchen") { _, _ ->
                prefs.edit().putString("ghToken", et.text.toString().trim()).apply()
                after()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun checkUpdate() {
        val token = prefs.getString("ghToken", "") ?: ""
        val dlg = AlertDialog.Builder(this)
            .setTitle("Update")
            .setMessage("Suche neueste Version …")
            .setNegativeButton("Schließen", null)
            .show()
        Thread {
            try {
                val r = Updater.latest(token)
                val mine = myBuild()
                ui.post {
                    if (r.build <= mine) {
                        dlg.setMessage("Du hast schon die neueste Version (Build $mine).")
                    } else {
                        dlg.dismiss()
                        AlertDialog.Builder(this)
                            .setTitle("Neue Version")
                            .setMessage("${r.name}\nInstalliert ist Build $mine.\n\nJetzt laden und installieren?")
                            .setPositiveButton("Installieren") { _, _ -> doUpdate(r, token) }
                            .setNegativeButton("Abbrechen", null)
                            .show()
                    }
                }
            } catch (e: Updater.HttpError) {
                ui.post {
                    dlg.dismiss()
                    if (e.code == 404 || e.code == 401 || e.code == 403) {
                        askToken("GitHub findet kein Release (HTTP ${e.code}).\n" +
                                "Entweder gibt es noch keins, oder das Repo ist privat – dann hier einmal einen Lese-Token eintragen:")
                    } else showMsg("Update", e.message ?: "Fehler")
                }
            } catch (e: Exception) {
                ui.post { dlg.setMessage("Fehler: ${e.message ?: e}\n\nHat das Radio Internet?") }
            }
        }.start()
    }

    private fun doUpdate(r: ReleaseInfo, token: String) {
        val dlg = AlertDialog.Builder(this)
            .setTitle("Update")
            .setMessage("Lade …")
            .setCancelable(false)
            .show()
        Thread {
            try {
                val f = File(cacheDir, "update.apk")
                var lastPct = -2
                Updater.download(r, token, f) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt() else -1
                    if (pct != lastPct) {
                        lastPct = pct
                        ui.post { dlg.setMessage(if (pct >= 0) "Lade … $pct %" else "Lade … ${done / 1024} kB") }
                    }
                }
                ui.post { dlg.setMessage("Installiere …") }
                // Mit Root still installieren – dabei wird die App beendet. Sonst Android-Installer.
                val ok = Updater.rootInstall(f)
                ui.post {
                    dlg.dismiss()
                    if (ok) showMsg("Update", "Installiert. Bitte die App neu öffnen.")
                    else installViaIntent()
                }
            } catch (e: Exception) {
                ui.post { dlg.dismiss(); showMsg("Update fehlgeschlagen", e.message ?: e.toString()) }
            }
        }.start()
    }

    private fun installViaIntent() {
        if (!packageManager.canRequestPackageInstalls()) {
            showMsg("Update", "Bitte im nächsten Fenster „Aus dieser Quelle zulassen“ einschalten, zurückgehen und nochmal auf Update drücken.")
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (_: Exception) { }
            return
        }
        val uri = Uri.parse("content://$packageName.apk/update.apk")
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(i) } catch (e: Exception) { showMsg("Update", "Installer nicht gefunden: $e") }
    }

    // ---------------------------------------------------------------- Live

    private fun buildLive(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hideZero = CheckBox(this).apply {
            text = "Nullwerte ausblenden (geänderte Werte bleiben 5 s gelb markiert)"
            isChecked = prefs.getBoolean("hideZero", false)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("hideZero", c).apply() }
        }
        col.addView(hideZero)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        liveLeft = mono()
        liveRight = mono()
        row.addView(liveLeft, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(liveRight, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        col.addView(ScrollView(this).apply { addView(row) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return col
    }

    private class Row(val text: String, val changed: Boolean, val zero: Boolean, val header: Boolean = false)

    private fun track(key: String, v: Int, now: Long): Boolean {
        val old = last[key]
        if (old != null && old != v) changedAt[key] = now
        last[key] = v
        return changedAt[key]?.let { now - it < 5000 } ?: false
    }

    private val livePoll = object : Runnable {
        override fun run() {
            if (!resumed || page != 0) return
            val now = SystemClock.elapsedRealtime()
            val rows = ArrayList<Row>()

            rows += Row("── Basis (6) ──", false, false, true)
            val base = CarLink.call(6)
            val ba = base.arr()
            if (ba != null) {
                ba.forEachIndexed { i, v ->
                    val ch = track("6:$i", v, now)
                    rows += Row(String.format("%2d %-22s %s", i, BaseInfo.name(i), BaseInfo.fmt(i, v)), ch, v == 0)
                }
            } else rows += Row("  ${base.short()}", false, false)

            rows += Row("── Fahrzeug (TsCarService) ──", false, false, true)
            for ((code, name) in TsCar.SINGLE) {
                val r = TsCar.call(code)
                val v = r.firstInt
                if (!r.ok || v == null) {
                    rows += Row(String.format("%-24s %s", name, r.error ?: "-"), false, false)
                } else {
                    rows += Row(String.format("%-24s %d", name, v), track("car:$code", v, now), v == 0)
                }
            }
            for (code in TsCar.ARRAYS) {
                val r = TsCar.call(code)
                val a = r.arr()
                if (a != null) {
                    a.forEachIndexed { i, v ->
                        rows += Row(String.format("%-24s %d", TsCar.names(code, i), v), track("car:$code:$i", v, now), v == 0)
                    }
                } else rows += Row("  $code: ${r.short()}", false, false)
            }

            rows += Row("── Türen (4) ──", false, false, true)
            val door = CarLink.call(4)
            val da = door.arr()
            if (da != null) {
                da.forEachIndexed { i, v ->
                    rows += Row(String.format("%2d Tür[%d]%17s %d", i, i, "", v), track("4:$i", v, now), v == 0)
                }
            } else rows += Row("  ${door.short()}", false, false)

            rows += Row("── Weitere ──", false, false, true)
            val air = prefs.getString("air", "") ?: ""
            val extra = listOf(
                "5 Beleuchtung" to CarLink.call(5),
                "2 Klima L" to CarLink.call(2),
                "3 Klima R" to CarLink.call(3),
                "1 Klima('$air')" to CarLink.call(1, sArg = air)
            )
            for ((name, r) in extra) {
                val a = r.arr()
                if (a != null) {
                    a.forEachIndexed { i, v ->
                        rows += Row(String.format("%-18s[%d] %d", name, i, v), track("$name:$i", v, now), v == 0)
                    }
                } else {
                    val ch = track("$name:hex", r.payloadHex().hashCode(), now)
                    rows += Row(String.format("%-18s %s", name, r.short()), ch, r.firstInt == 0)
                }
            }

            val hide = hideZero.isChecked
            val shown = rows.filter { it.header || it.changed || !(hide && it.zero) }
            val half = (shown.size + 1) / 2
            val left = render(shown.subList(0, half))
            val right = render(shown.subList(half, shown.size))
            ui.post { liveLeft.text = left; liveRight.text = right }
            bg.postDelayed(this, 300)
        }
    }

    private fun render(rows: List<Row>): CharSequence {
        val sb = SpannableStringBuilder()
        for (r in rows) {
            val s = sb.length
            sb.append(r.text).append('\n')
            val e = sb.length - 1
            when {
                r.header -> sb.setSpan(ForegroundColorSpan(0xFF4FC3F7.toInt()), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                r.changed -> {
                    sb.setSpan(BackgroundColorSpan(0xFF8A6D00.toInt()), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(Color.WHITE), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                r.zero -> sb.setSpan(ForegroundColorSpan(Color.GRAY), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    // ------------------------------------------------------------ Explorer

    private fun buildExplorer(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        exCode = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, codes.map { it.second })
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    val c = codes[pos].first
                    exStr.isEnabled = c == 1 || c == 26
                    exInt.isEnabled = c == 25 || c == 26
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        col.addView(exCode)
        val args = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        exStr = edit("String-Argument (z. B. GetData)", "")
        exInt = edit("Int-Argument oder Bereich, z. B. 0-255", "0-255")
        args.addView(exStr, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        args.addView(exInt, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        col.addView(args)

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(Button(this).apply { text = "Ausführen"; setOnClickListener { runOne() } })
        btns.addView(Button(this).apply { text = "Int-Bereich scannen"; setOnClickListener { runScan() } })
        btns.addView(Button(this).apply { text = "26: Standard-Schlüssel"; setOnClickListener { runKeys26() } })
        col.addView(btns)
        val btns2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns2.addView(Button(this).apply { text = "Logs hochladen"; setOnClickListener { uploadLogs() } })
        btns2.addView(Button(this).apply { text = "Radio-Software exportieren"; setOnClickListener { exportRadio() } })
        btns2.addView(Button(this).apply { text = "Export hochladen"; setOnClickListener { uploadExport() } })
        btns2.addView(Button(this).apply { text = "Phone Link senden"; setOnClickListener { exportPhoneLink() } })
        btns2.addView(Button(this).apply { text = "PL-Konfig"; setOnClickListener { showCarletterProp() } })
        col.addView(btns2)

        exOut = mono(14f).apply { setTextIsSelectable(true) }
        col.addView(ScrollView(this).apply { addView(exOut) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return col
    }

    private fun selCode() = codes[exCode.selectedItemPosition].first

    private fun runOne() {
        hideKeyboard()
        val c = selCode()
        val s = if (c == 1 || c == 26) exStr.text.toString() else null
        val i = if (c == 25 || c == 26) parseArgs(exInt.text.toString()).firstOrNull() ?: 0 else null
        exOut.text = "läuft …"
        bg.post {
            val r = CarLink.call(c, s, i)
            val head = "Argumente: string=${s ?: "-"} int=${i ?: "-"}\n"
            ui.post { exOut.text = head + r.describe() }
        }
    }

    private fun runScan() {
        hideKeyboard()
        val c = selCode()
        if (c != 25 && c != 26) { exOut.text = "Bereich scannen geht nur bei 25 und 26."; return }
        val s = if (c == 26) exStr.text.toString() else null
        val list = parseArgs(exInt.text.toString())
        exOut.text = "scanne ${list.size} Werte …"
        bg.post {
            val withData = StringBuilder()
            val empty = ArrayList<Int>()
            val errors = StringBuilder()
            for (a in list) {
                val r = CarLink.call(c, s, a)
                when {
                    !r.ok -> errors.append(String.format("%4d: %s\n", a, r.error))
                    r.isAllZero() -> empty += a
                    else -> withData.append(String.format("★ %4d: %s\n", a, r.full()))
                }
            }
            val sb = StringBuilder()
            sb.append("Scan Transaktion $c  string=${s ?: "-"}  (${list.size} Werte)\n")
            sb.append("Mit Daten: ${list.size - empty.size - errors.lines().count { it.isNotBlank() }}  ·  nur Nullen: ${empty.size}\n\n")
            if (withData.isNotEmpty()) sb.append(withData).append("\n") else sb.append("Keine Nummer liefert Daten ≠ 0.\n\n")
            if (errors.isNotEmpty()) sb.append("Fehler:\n").append(errors).append("\n")
            if (empty.isNotEmpty()) sb.append("Nur Nullen: ${compactRanges(empty)}\n")
            val path = saveText("scan_${c}", sb.toString())
            sb.append("\nGespeichert: ${path ?: "(Speichern fehlgeschlagen)"}\n")
            ui.post { exOut.text = sb.toString() }
        }
    }

    /** Kopiert Radio-Apps (com.ts.*, CarClient), CAN-Bibliotheken und build.prop in eine ZIP – nur lesend. */
    private fun exportRadio() {
        hideKeyboard()
        exOut.text = "Exportiere Radio-Software … (kann 1–2 Minuten dauern)"
        bg.post {
            val log = StringBuilder()
            var lastUi = 0L
            fun show(force: Boolean = false) {
                val now = SystemClock.elapsedRealtime()
                if (force || now - lastUi > 500) {
                    lastUi = now
                    val t = log.toString()
                    ui.post { exOut.text = t }
                }
            }
            try {
                val dir = LogStore.pickDir(this)
                dir.mkdirs()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date())
                val zipFile = File(dir, "radio_export_$stamp.zip")
                var count = 0
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zip ->
                    fun add(f: File, name: String) {
                        if (!f.isFile || !f.canRead()) { log.append("– übersprungen: ${f.path}\n"); return }
                        try {
                            zip.putNextEntry(ZipEntry(name))
                            f.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                            count++
                            log.append("✓ $name  (${f.length() / 1024} kB)\n")
                        } catch (e: Exception) {
                            log.append("✗ $name: $e\n")
                        }
                        show()
                    }

                    log.append("== Apps ==\n")
                    val apps = packageManager.getInstalledApplications(0).filter { a ->
                        val p = a.packageName.lowercase(Locale.ROOT)
                        p.startsWith("com.ts.") || p.contains("carclient") || p.contains("canbus") ||
                                a.sourceDir.contains("CarClient", ignoreCase = true)
                    }.sortedBy { it.packageName }
                    for (a in apps) {
                        val ver = try { packageManager.getPackageInfo(a.packageName, 0).versionName } catch (e: Exception) { "?" }
                        val sys = (a.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        log.append("# ${a.packageName}  v$ver  ${if (sys) "System" else "User"}  ${a.sourceDir}\n")
                        add(File(a.sourceDir), "apps/${a.packageName}/base.apk")
                        a.splitSourceDirs?.forEachIndexed { i, sp -> add(File(sp), "apps/${a.packageName}/split_$i.apk") }
                        a.nativeLibraryDir?.let { nd ->
                            File(nd).listFiles()?.filter { it.name.endsWith(".so") }?.forEach {
                                add(it, "apps/${a.packageName}/lib/${it.name}")
                            }
                        }
                    }

                    log.append("\n== System-Bibliotheken ==\n")
                    for (d in listOf("/system/lib", "/system/lib64", "/vendor/lib", "/vendor/lib64")) {
                        File(d).listFiles()?.filter {
                            val n = it.name.lowercase(Locale.ROOT)
                            n.endsWith(".so") && (n.contains("can") || n.contains("mcu") || n.startsWith("libts") || n.contains("uart") || n.contains("forfan"))
                        }?.sortedBy { it.name }?.forEach {
                            add(it, "syslib/${d.trim('/').replace('/', '_')}/${it.name}")
                        }
                    }

                    log.append("\n== Konfiguration ==\n")
                    for (f in listOf("/system/build.prop", "/vendor/build.prop", "/system/etc/init")) {
                        val file = File(f)
                        if (file.isDirectory) {
                            file.listFiles()?.filter { it.name.lowercase(Locale.ROOT).let { n -> n.contains("ts") || n.contains("can") || n.contains("mcu") } }
                                ?.forEach { add(it, "config/init/${it.name}") }
                        } else add(file, "config/${f.trim('/').replace('/', '_')}")
                    }

                    zip.putNextEntry(ZipEntry("info.txt"))
                    zip.write(("Q7 CAN-Lab Export $stamp, Build ${myBuild()}\n\n$log").toByteArray())
                    zip.closeEntry()
                }
                log.append("\nFERTIG: $count Dateien, ${zipFile.length() / 1024 / 1024} MB\n${zipFile.absolutePath}\n")
            } catch (e: Exception) {
                log.append("\nFEHLER: $e\n")
            }
            show(force = true)
        }
    }

    private val tokenHelp = "Token mit Schreibrecht nur für das Repo q7-canlab:\n" +
            "github.com → Settings → Developer settings → Personal access tokens → Fine-grained tokens → Generate new token\n" +
            "• Repository access: Only select repositories → q7-canlab\n" +
            "• Permissions → Contents: Read and write\n" +
            "Token kopieren und hier einfügen:"

    /** Lädt die neueste radio_export_*.zip als Entwurfs-Release zu GitHub hoch. */
    private fun uploadExport() {
        hideKeyboard()
        val token = prefs.getString("ghToken", "") ?: ""
        if (token.isBlank()) { askToken(tokenHelp) { uploadExport() }; return }
        val f = LogStore.pickDir(this).listFiles()
            ?.filter { it.name.startsWith("radio_export_") && it.name.endsWith(".zip") }
            ?.maxByOrNull { it.lastModified() }
        if (f == null) { exOut.text = "Kein Export gefunden – erst „Radio-Software exportieren“ drücken."; return }
        val mb = f.length() / 1024 / 1024
        AlertDialog.Builder(this)
            .setTitle("Export hochladen")
            .setMessage("${f.name}\n$mb MB über die SIM-Karte hochladen?\n\nZiel: GitHub-Repo q7-canlab als Entwurf (nur für dich sichtbar).")
            .setPositiveButton("Hochladen") { _, _ -> doUpload(f, token, "export", "Radio-Export") }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    /**
     * Packt alle Logs in eine ZIP und lädt sie hoch:
     * - CAN-Datenlogger der Radio-Firmware (Code 0129 → Save): /storage/emulated/0/TsCarInfo/CanData*.txt
     * - eigene Logger-CSVs und Scans aus Download/Q7CanLab
     */
    private fun uploadLogs() {
        hideKeyboard()
        val token = prefs.getString("ghToken", "") ?: ""
        if (token.isBlank()) { askToken(tokenHelp) { uploadLogs() }; return }
        exOut.text = "Sammle Logs …"
        bg.post {
            val files = ArrayList<Pair<File, String>>()
            File("/storage/emulated/0/TsCarInfo").listFiles()
                ?.filter { it.isFile && it.name.startsWith("CanData") && it.name.endsWith(".txt") }
                ?.forEach { files += it to "TsCarInfo/${it.name}" }
            LogStore.pickDir(this).listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".csv") || it.name.endsWith(".txt")) }
                ?.forEach { files += it to "Q7CanLab/${it.name}" }
            if (files.isEmpty()) {
                ui.post { exOut.text = "Keine Logs gefunden.\n\nCAN-Datenlogger: Einstellungen → HMI antippen → 0129 → Receive → … → Save.\nDanach nochmal „Logs hochladen“." }
                return@post
            }
            val list = StringBuilder("Gefundene Logs:\n")
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date())
            val zipFile = File(cacheDir, "logs_$stamp.zip")
            try {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zip ->
                    for ((f, name) in files) {
                        try {
                            zip.putNextEntry(ZipEntry(name))
                            f.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                            list.append("✓ $name (${f.length() / 1024} kB)\n")
                        } catch (e: Exception) {
                            list.append("✗ $name: $e\n")
                        }
                    }
                }
            } catch (e: Exception) {
                ui.post { exOut.text = "ZIP fehlgeschlagen: $e" }
                return@post
            }
            val kb = zipFile.length() / 1024
            ui.post {
                exOut.text = list.toString()
                AlertDialog.Builder(this)
                    .setTitle("Logs hochladen")
                    .setMessage("${files.size} Dateien, $kb kB gepackt.\nAls Entwurf ins GitHub-Repo hochladen (nur für dich sichtbar)?")
                    .setPositiveButton("Hochladen") { _, _ -> doUpload(zipFile, token, "logs", "Logs") }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
        }
    }

    private fun doUpload(f: File, token: String, tagPrefix: String, title: String) {
        exOut.text = "Lade hoch …"
        Thread {
            var lastPct = -1
            try {
                val name = Uploader.upload(f, token, tagPrefix, title) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    if (pct != lastPct) {
                        lastPct = pct
                        ui.post { exOut.text = "Lade hoch … $pct %  (${done / 1024 / 1024} von ${total / 1024 / 1024} MB)" }
                    }
                }
                ui.post { exOut.text = "FERTIG hochgeladen: $name\n\nClaude kann die Datei jetzt aus dem Repo holen." }
            } catch (e: Updater.HttpError) {
                ui.post {
                    exOut.text = "Upload fehlgeschlagen: ${e.message}"
                    if (e.code == 401 || e.code == 403 || e.code == 404)
                        askToken("Der Token hat keine Schreibrechte (HTTP ${e.code}).\n\n$tokenHelp") { doUpload(f, prefs.getString("ghToken", "") ?: "", tagPrefix, title) }
                }
            } catch (e: Exception) {
                ui.post { exOut.text = "Upload fehlgeschlagen: ${e.message ?: e}\n\nHat das Radio Internet?" }
            }
        }.start()
    }

    /**
     * Packt die Android-Auto-App des Radios („Phone Link“, meist ZLink) und eine Liste
     * aller installierten Apps in eine ZIP und lädt sie hoch. Nur lesend.
     */
    private fun exportPhoneLink() {
        hideKeyboard()
        val token = prefs.getString("ghToken", "") ?: ""
        if (token.isBlank()) { askToken(tokenHelp) { exportPhoneLink() }; return }
        exOut.text = "Suche Phone Link …"
        bg.post {
            val log = StringBuilder()
            val pm = packageManager
            val all = pm.getInstalledApplications(0).sortedBy { it.packageName }
            val keys = listOf("zlink", "phonelink", "phone_link", "carlink", "autolink", "zjinnova", "androidauto", "carplay", "easyconn", "mirror")
            val hits = all.filter { a ->
                val p = a.packageName.lowercase(Locale.ROOT)
                val label = try { pm.getApplicationLabel(a).toString().lowercase(Locale.ROOT) } catch (e: Exception) { "" }
                keys.any { p.contains(it) } || label.contains("phone link") || label.contains("phonelink") || label.contains("zlink")
            }
            val listing = StringBuilder("Installierte Apps (${all.size}):\n")
            for (a in all) {
                val label = try { pm.getApplicationLabel(a).toString() } catch (e: Exception) { "?" }
                val ver = try { pm.getPackageInfo(a.packageName, 0).versionName } catch (e: Exception) { "?" }
                val sys = (a.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                listing.append("${a.packageName}\t$label\tv$ver\t${if (sys) "System" else "User"}\t${a.sourceDir}\n")
            }
            if (hits.isEmpty()) log.append("Keine Phone-Link-App erkannt – es wird nur die App-Liste gesendet.\n")
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date())
            val zipFile = File(cacheDir, "phonelink_$stamp.zip")
            try {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zip ->
                    zip.putNextEntry(ZipEntry("app_liste.txt"))
                    zip.write(listing.toString().toByteArray())
                    zip.closeEntry()
                    for (a in hits) {
                        val label = try { pm.getApplicationLabel(a).toString() } catch (e: Exception) { "?" }
                        log.append("# ${a.packageName} „$label“\n")
                        val files = ArrayList<Pair<File, String>>()
                        files += File(a.sourceDir) to "apps/${a.packageName}/base.apk"
                        a.splitSourceDirs?.forEachIndexed { i, sp -> files += File(sp) to "apps/${a.packageName}/split_$i.apk" }
                        a.nativeLibraryDir?.let { nd ->
                            File(nd).listFiles()?.filter { it.name.endsWith(".so") }?.forEach { files += it to "apps/${a.packageName}/lib/${it.name}" }
                        }
                        for ((f, name) in files) {
                            if (!f.isFile || !f.canRead()) { log.append("– übersprungen: ${f.path}\n"); continue }
                            zip.putNextEntry(ZipEntry(name))
                            f.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                            log.append("✓ $name (${f.length() / 1024} kB)\n")
                        }
                    }
                }
            } catch (e: Exception) {
                ui.post { exOut.text = "$log\nZIP fehlgeschlagen: $e" }
                return@post
            }
            val mb = zipFile.length() / 1024.0 / 1024.0
            val text = log.toString()
            ui.post {
                exOut.text = text
                AlertDialog.Builder(this)
                    .setTitle("Phone Link senden")
                    .setMessage(String.format(Locale.GERMANY, "%s\n%.1f MB hochladen (Entwurf, nur für dich sichtbar)?", text.take(400), mb))
                    .setPositiveButton("Hochladen") { _, _ -> doUpload(zipFile, token, "phonelink", "Phone Link") }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
        }
    }

    /** Zeigt die Konfiguration von Phone Link (CarLetter) an – NUR LESEND. Speichert eine Kopie für „Logs hochladen“. */
    private fun showCarletterProp() {
        hideKeyboard()
        exOut.text = "Lese Phone-Link-Konfiguration …"
        bg.post {
            val sb = StringBuilder()
            for (path in listOf("/spd/etc/carletter.prop", "/system/etc/carletter.prop")) {
                sb.append("===== $path =====\n")
                val f = File(path)
                var text: String? = null
                if (f.exists() && f.canRead()) {
                    text = try { f.readText() } catch (e: Exception) { null }
                }
                if (text == null) {
                    // Fallback: mit Root lesen (nur cat, nichts wird verändert)
                    text = try {
                        val p = ProcessBuilder("su", "-c", "cat '$path'").redirectErrorStream(true).start()
                        if (p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) p.inputStream.bufferedReader().readText() else { p.destroy(); null }
                    } catch (e: Exception) { null }
                    if (text != null) sb.append("(mit Root gelesen)\n")
                }
                sb.append(if (text.isNullOrBlank()) "(nicht vorhanden oder nicht lesbar)\n" else text).append("\n")
            }
            val path = saveText("carletter_prop", sb.toString())
            sb.append("\nGespeichert: ${path ?: "-"}  → wird mit „Logs hochladen“ mitgeschickt.")
            val out = sb.toString()
            ui.post { exOut.text = out }
        }
    }

    private fun compactRanges(v: List<Int>): String {
        if (v.isEmpty()) return ""
        val out = ArrayList<String>()
        var a = v[0]
        var b = v[0]
        for (x in v.drop(1)) {
            if (x == b + 1) b = x else { out += if (a == b) "$a" else "$a-$b"; a = x; b = x }
        }
        out += if (a == b) "$a" else "$a-$b"
        return out.joinToString(",")
    }

    private fun saveText(prefix: String, text: String): String? = try {
        val dir = LogStore.pickDir(this)
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date())
        val f = File(dir, "${prefix}_$stamp.txt")
        f.writeText(text)
        f.absolutePath
    } catch (e: Exception) { null }

    private fun runKeys26() {
        hideKeyboard()
        val i = parseArgs(exInt.text.toString()).firstOrNull() ?: 0
        exOut.text = "läuft …"
        bg.post {
            val sb = StringBuilder()
            for (k in listOf("GetCanFsTp", "GetSubType", "GetData")) {
                sb.append("=== requestInfo(\"$k\", $i) ===\n")
                sb.append(CarLink.call(26, k, i).describe()).append("\n")
            }
            ui.post { exOut.text = sb.toString() }
        }
    }

    // -------------------------------------------------------------- Logger

    private fun buildLogger(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cfg = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lgInterval = edit("Intervall ms", prefs.getString("interval", "200") ?: "200", number = true)
        lgArgs25 = edit("25: Int-Argumente, z. B. 0-31", prefs.getString("args25", "") ?: "")
        lgAir = edit("1: String-Argument Klima", prefs.getString("air", "") ?: "")
        cfg.addView(lgInterval, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        cfg.addView(lgArgs25, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        cfg.addView(lgAir, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        col.addView(cfg)

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(Button(this).apply { text = "Start"; setOnClickListener { startLogger() } })
        btns.addView(Button(this).apply { text = "Stopp"; setOnClickListener { stopService(Intent(this@MainActivity, LoggerService::class.java)) } })
        lgMark = edit("Markierung, z. B. Klima links 22 → 23", "")
        btns.addView(lgMark, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        btns.addView(Button(this).apply {
            text = "Markieren"
            setOnClickListener {
                val t = lgMark.text.toString().ifBlank { "Marke" }
                LogStore.add("MARKE", t, "", "")
                lgMark.setText("")
                hideKeyboard()
            }
        })
        col.addView(btns)

        lgInfo = TextView(this).apply { textSize = 14f }
        col.addView(lgInfo)
        lgOut = mono(13f).apply { setTextIsSelectable(true) }
        col.addView(ScrollView(this).apply { addView(lgOut) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return col
    }

    private fun startLogger() {
        hideKeyboard()
        prefs.edit()
            .putString("interval", lgInterval.text.toString())
            .putString("args25", lgArgs25.text.toString())
            .putString("air", lgAir.text.toString())
            .apply()
        if (LoggerService.running) stopService(Intent(this, LoggerService::class.java))
        ui.postDelayed({ startForegroundService(Intent(this, LoggerService::class.java)) }, 300)
    }

    private fun refreshLog() {
        if (!::lgOut.isInitialized) return
        val f = LogStore.file
        lgInfo.text = if (f != null) "Datei: ${f.absolutePath}" else "Noch keine Aufzeichnung."
        lgOut.text = LogStore.recent(80).asReversed().joinToString("\n")
    }
}
