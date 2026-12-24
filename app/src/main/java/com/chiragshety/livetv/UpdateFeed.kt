package com.chiragshety.livetv

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal data class Release(val code: Int, val name: String, val size: Long, val sha256: String) {
    val filename get() = "ChiragShettyLiveTV-$code.apk"

    companion object {
        fun parse(json: String, installed: Int): Release? {
            val data = JSONObject(json)
            val code = data.getLong("versionCode")
            if (code <= installed || code > 2_100_000_000) return null
            val name = data.getString("versionName")
            val size = data.getLong("size")
            val sha256 = data.getString("sha256")
            require(name.matches(Regex("""[0-9]{1,9}(\.[0-9]{1,9}){1,2}""")))
            require(size in 1L..100L * 1024 * 1024)
            require(sha256.matches(Regex("[0-9a-f]{64}")))
            return Release(code.toInt(), name, size, sha256)
        }
    }
}

internal object UpdateFeed {
    private const val BASE = "https://github.com/chiragshetty6/LiveTV/releases"

    // Follow the release alias and GitHub's temporary asset links without forwarding credentials.
    internal fun allowed(url: URL): Boolean = url.protocol == "https" && url.userInfo == null &&
        url.port in listOf(-1, 443) && url.host in setOf(
            "github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com", "github-releases.githubusercontent.com"
        )

    private fun fetch(address: String, output: OutputStream, limit: Long) {
        var url = URL(address)
        repeat(6) {
            require(allowed(url))
            val connection = url.openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 25_000
                connection.useCaches = false
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", "ChiragShettyLiveTV/" + BuildConfig.VERSION_NAME)
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        url = URL(url, requireNotNull(connection.getHeaderField("Location")))
                    }
                    200 -> {
                        require(connection.contentLength.toLong() <= limit)
                        connection.inputStream.use { input ->
                            val buffer = ByteArray(32768)
                            var read = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                read += n
                                require(read <= limit)
                                output.write(buffer, 0, n)
                            }
                        }
                        return
                    }
                    else -> error("Release unavailable")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many redirects")
    }

    @Suppress("DEPRECATION")
    private fun certificates(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) {
        info.signingInfo?.apkContentsSigners?.toSet()
    } else {
        info.signatures?.toSet()
    }

    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, release: Release) {
        require(file.isFile && file.length() == release.size)
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32768)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == release.sha256)
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val current = pm.getPackageInfo(context.packageName, flags)
        val apk = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags))
        require(apk.packageName == current.packageName && apk.versionName == release.name)
        require(PackageInfoCompat.getLongVersionCode(apk) == release.code.toLong())
        require(release.code > PackageInfoCompat.getLongVersionCode(current))
        val signers = certificates(current)
        require(!signers.isNullOrEmpty() && signers == certificates(apk))
    }

    // All disk and network work runs on Dispatchers.IO. An interrupted transfer is never installed.
    @Synchronized
    fun check(context: Context): Pair<Release, File>? {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val json = ByteArrayOutputStream()
        fetch("$BASE/latest/download/update.json", json, 16384)
        val release = Release.parse(json.toString("UTF-8"), BuildConfig.VERSION_CODE)
        dir.listFiles()?.filter { it.name != release?.filename }?.forEach { it.delete() }
        if (release == null) return null
        val file = File(dir, release.filename)
        if (file.exists()) {
            try {
                verify(context, file, release)
                return release to file
            } catch (_: Exception) {
                file.delete()
            }
        }
        val temp = File(dir, "pending.apk")
        try {
            temp.outputStream().use {
                fetch("$BASE/download/v${release.name}/${release.filename}", it, release.size)
            }
            verify(context, temp, release)
            check(temp.renameTo(file))
            return release to file
        } finally {
            temp.delete()
        }
    }
}
