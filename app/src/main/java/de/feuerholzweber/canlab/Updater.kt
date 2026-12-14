package de.feuerholzweber.canlab

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class ReleaseInfo(val build: Int, val name: String, val apiUrl: String, val browserUrl: String)

/** Holt das neueste Release aus GitHub und installiert die APK. */
object Updater {
    const val REPO = "uriel2006/q7-canlab"
    const val ASSET = "q7-canlab.apk"

    class HttpError(val code: Int, msg: String) : Exception(msg)

    private fun open(url: String, token: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("User-Agent", "q7-canlab")
        if (token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer ${token.trim()}")
        return c
    }

    private fun isGithub(host: String) = host == "github.com" || host.endsWith(".github.com")

    fun latest(token: String): ReleaseInfo {
        val c = open("https://api.github.com/repos/$REPO/releases/latest", token, "application/vnd.github+json")
        try {
            val code = c.responseCode
            if (code != 200) throw HttpError(code, "GitHub antwortet mit HTTP $code")
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")
            val build = tag.substringAfterLast('-').toIntOrNull() ?: 0
            val assets = json.optJSONArray("assets")
            var api = ""
            var browser = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name") == ASSET) {
                        api = a.optString("url")
                        browser = a.optString("browser_download_url")
                    }
                }
            }
            if (api.isEmpty()) throw Exception("Release $tag enthält keine $ASSET")
            return ReleaseInfo(build, json.optString("name", tag), api, browser)
        } finally {
            c.disconnect()
        }
    }

    fun download(r: ReleaseInfo, token: String, target: File, progress: (Long, Long) -> Unit) {
        var url = if (token.isNotBlank()) r.apiUrl else r.browserUrl
        var withAuth = token.isNotBlank()
        repeat(6) {
            val c = open(url, if (withAuth) token else "", "application/octet-stream")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw Exception("Weiterleitung ohne Ziel")
                    val next = URL(URL(url), loc)
                    withAuth = withAuth && isGithub(next.host)   // Token nie an fremde Server
                    url = next.toString()
                    return@repeat
                }
                if (code != 200) throw HttpError(code, "Download: HTTP $code")
                val total = c.contentLengthLong
                val tmp = File(target.path + ".part")
                c.inputStream.use { inp ->
                    tmp.outputStream().use { out ->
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
                target.delete()
                if (!tmp.renameTo(target)) throw Exception("Datei konnte nicht gespeichert werden")
                return
            } finally {
                c.disconnect()
            }
        }
        throw Exception("Zu viele Weiterleitungen")
    }

    /** Stille Installation über su (Radio ist gerootet). false = hat nicht geklappt. */
    fun rootInstall(apk: File): Boolean = try {
        val tmp = "/data/local/tmp/canlab_update.apk"
        val cmd = "cp '${apk.absolutePath}' $tmp && chmod 644 $tmp && pm install -r -d $tmp; rm -f $tmp"
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        if (!p.waitFor(90, TimeUnit.SECONDS)) {
            p.destroy()
            false
        } else {
            val out = p.inputStream.bufferedReader().readText()
            out.contains("Success")
        }
    } catch (e: Exception) {
        false
    }
}
