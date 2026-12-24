package com.chiragshety.livetv

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.io.BufferedReader
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

data class Channel(
    val name: String,
    val url: String,
    val category: String,
    val id: String = "",
    val country: String = "",
    val backups: List<String> = emptyList()
) {
    fun stream(index: Int): String? = if (index == 0) url else backups.getOrNull(index - 1)
}

object Playlist {
    private val sources = listOf(
        "https://raw.githubusercontent.com/gnaidu05/Iptv/main/playlists/india-active.m3u",
        "https://iptv-org.github.io/iptv/index.m3u",
        "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"
    )
    private val idTag = Regex("""\btvg-id="([^"]*)"""")
    private val countryTag = Regex("""\btvg-country="([^"]*)"""")
    private val quality = Regex("""@(sd|hd|fhd|uhd|4k)$""")
    private val suffix = Regex("""(?:\s*(?:\(\d{3,4}[pi]\)|\[(?:geo-blocked|not 24/7|offline)]|Ⓢ|Ⓖ|Ⓨ)|\s+(?:hd|sd|uhd|4k))+$""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""\s+""")
    private val categoryTag = Regex("""\bgroup-title="([^"]*)"""")

    suspend fun download(
        load: (String, () -> Unit) -> List<Channel> = ::readSource
    ): List<Channel> = coroutineScope {
        val lists = sources.map { source ->
            async(Dispatchers.IO) {
                try {
                    load(source) { ensureActive() }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    null // A missing feed must not hide the others.
                }
            }
        }.awaitAll().filterNotNull()
        if (lists.isEmpty()) throw IOException("Playlists unavailable")
        merge(lists.flatten())
    }

    // Only collapse quality variants. Local stations and different language feeds keep their IDs.
    fun merge(entries: List<Channel>): List<Channel> {
        val byId = HashMap<String, Int>()
        val byName = HashMap<Pair<String, String>, Int>()
        val byUrl = HashMap<String, Int>()
        val rows = ArrayList<Channel>()
        val links = ArrayList<LinkedHashSet<String>>()
        for (entry in entries) {
            val id = entry.id.lowercase(Locale.ROOT).replace(quality, "")
            val name = entry.name.replace(suffix, "").trim().lowercase(Locale.ROOT).replace(spaces, " ")
            val key = entry.country to name
            val index = byUrl[entry.url] ?: byId[id] ?: byName[key] ?: rows.size
            if (index == rows.size) {
                rows.add(entry)
                links.add(linkedSetOf())
            } else {
                val first = rows[index]
                if (first.category.isEmpty() || first.country.isEmpty()) {
                    rows[index] = first.copy(
                        category = first.category.ifEmpty { entry.category },
                        country = first.country.ifEmpty { entry.country }
                    )
                }
            }
            // Some feeds use a network's website as the ID for every regional channel.
            if (id.substringBefore('@').substringAfterLast('.', "").length == 2) byId[id] = index
            if (name.isNotBlank()) byName[key] = index
            byUrl[entry.url] = index
            links[index].add(entry.url)
        }
        return rows.mapIndexed { i, channel ->
            if (links[i].size == 1) channel else channel.copy(backups = links[i].drop(1))
        }.sortedByDescending { it.country == "IN" }
    }

    private fun readSource(source: String, checkActive: () -> Unit): List<Channel> {
        val connection = URL(source).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 25_000
            connection.setRequestProperty("User-Agent", "ChiragShetty/1.1 (Android)")
            if (connection.responseCode != 200) throw IOException("Playlist unavailable")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                parse(it, checkActive)
            }
        } finally {
            connection.disconnect()
        }
    }

    fun parse(input: BufferedReader, checkActive: () -> Unit = {}): List<Channel> {
        val channels = ArrayList<Channel>()
        var info: String? = null
        while (true) {
            checkActive()
            val line = input.readLine()?.trim()?.removePrefix("\uFEFF") ?: break
            when {
                line.startsWith("#EXTINF:", ignoreCase = true) -> info = line
                line.isEmpty() || line.startsWith("#") -> continue
                else -> {
                    // Metadata belongs only to the next address, even when it is rejected.
                    val header = info ?: continue
                    info = null
                    if (!isPlaylistUrl(line)) continue
                    val comma = separator(header)
                    if (comma == -1) continue
                    val name = header.substring(comma + 1).trim()
                    if (name.isEmpty()) continue
                    val tags = header.substring(0, comma)
                    val category = categoryTag.find(tags)?.groupValues?.get(1)
                        ?.replace(";", " · ")?.trim().orEmpty()
                    val id = idTag.find(tags)?.groupValues?.get(1)?.trim().orEmpty()
                    val country = countryTag.find(tags)?.groupValues?.get(1)?.trim().orEmpty()
                        .ifBlank { id.substringBefore('@').substringAfterLast('.', "").takeIf { it.length == 2 }.orEmpty() }
                        .ifBlank { if (category.equals("India", true)) "IN" else "" }
                        .uppercase(Locale.ROOT)
                    channels.add(Channel(name, line, category, id, country))
                }
            }
        }
        return channels
    }

    private fun separator(header: String): Int {
        var quoted = false
        header.forEachIndexed { index, ch ->
            if (ch == '"') quoted = !quoted
            if (ch == ',' && !quoted) return index
        }
        return -1
    }

    private fun isPlaylistUrl(line: String): Boolean {
        if (!line.startsWith("https://") || !line.endsWith(".m3u8")) return false
        val uri = try { URI(line) } catch (_: java.net.URISyntaxException) { return false }
        return !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath?.endsWith(".m3u8") == true && (uri.port == -1 || uri.port in 1..65535)
    }
}
