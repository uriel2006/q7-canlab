package de.feuerholzweber.canlab

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lädt eine Datei als ENTWURFS-Release ins GitHub-Repo hoch.
 * Entwürfe sind nur für den Repo-Besitzer sichtbar, auch wenn das Repo öffentlich ist.
 * Braucht einen Token mit "Contents: Read and write" nur für dieses Repo.
 */
object Uploader {
    private fun readAll(c: HttpURLConnection): String = try {
        (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
    } catch (e: Exception) { "" }

    fun upload(
        file: File,
        token: String,
        tagPrefix: String = "export",
        title: String = "Radio-Export",
        progress: (Long, Long) -> Unit
    ): String {
        if (token.isBlank()) throw Updater.HttpError(401, "Kein Token eingetragen")
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.GERMANY).format(java.util.Date())

        // 1) Entwurfs-Release anlegen
        val c = URL("https://api.github.com/repos/${Updater.REPO}/releases").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "q7-canlab")
        c.setRequestProperty("Authorization", "Bearer ${token.trim()}")
        c.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject()
            .put("tag_name", "$tagPrefix-$stamp")
            .put("name", "$title $stamp")
            .put("body", "Automatisch hochgeladen von Q7 CAN-Lab (Entwurf, nicht öffentlich).")
            .put("draft", true)
            .toString()
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val resp = readAll(c)
        c.disconnect()
        if (code != 201) throw Updater.HttpError(code, "Release anlegen: HTTP $code ${resp.take(200)}")
        val id = JSONObject(resp).getLong("id")

        // 2) Datei hochladen
        val name = URLEncoder.encode(file.name, "UTF-8")
        val u = URL("https://uploads.github.com/repos/${Updater.REPO}/releases/$id/assets?name=$name")
            .openConnection() as HttpURLConnection
        u.requestMethod = "POST"
        u.doOutput = true
        u.connectTimeout = 15000
        u.readTimeout = 120000
        u.setFixedLengthStreamingMode(file.length())
        u.setRequestProperty("Accept", "application/vnd.github+json")
        u.setRequestProperty("User-Agent", "q7-canlab")
        u.setRequestProperty("Authorization", "Bearer ${token.trim()}")
        u.setRequestProperty("Content-Type", "application/zip")
        val total = file.length()
        u.outputStream.use { out ->
            file.inputStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    progress(done, total)
                }
            }
        }
        val ucode = u.responseCode
        val uresp = readAll(u)
        u.disconnect()
        if (ucode != 201) throw Updater.HttpError(ucode, "Upload: HTTP $ucode ${uresp.take(200)}")
        return "$title $stamp"
    }
}
