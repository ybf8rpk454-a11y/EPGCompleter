package com.epgcompleter.core

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.StringReader
import java.text.Normalizer
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Offline EPG reconciliation engine. It does not invent programme data: it only
 * maps playlist channels to XMLTV channels and merges programmes found in the
 * supplied XMLTV sources.
 */
object EpgEngine {
    const val MAX_M3U_BYTES: Long = 50L * 1024L * 1024L
    const val MAX_XMLTV_BYTES: Long = 250L * 1024L * 1024L

    data class M3uItem(
        val extInfLine: String,
        val followingLines: List<String>,
        val streamUrl: String,
        val afterStreamLines: List<String> = emptyList(),
        val title: String,
        val tvgId: String,
        val tvgName: String,
        val logo: String,
        val group: String,
    )

    data class M3uDocument(
        val prefixLines: List<String>,
        val items: List<M3uItem>,
        val suffixLines: List<String> = emptyList(),
        val embeddedEpgUrls: List<String> = emptyList(),
    )

    data class XmlChannel(val id: String, val displayNames: List<String>)

    data class Programme(
        val channelId: String,
        val startMillis: Long,
        val stopMillis: Long,
        val title: String,
        val description: String = "",
        val categories: List<String> = emptyList(),
        val titleLanguage: String = "",
        val subTitle: String = "",
        val date: String = "",
        val episodeNumber: String = "",
        val episodeSystem: String = "",
        val country: String = "",
        val programmeLanguage: String = "",
        val iconUrl: String = "",
    )

    data class EpgSource(
        val label: String,
        val channels: Map<String, XmlChannel>,
        val programmes: Map<String, List<Programme>>,
    )

    data class ChannelReport(
        val name: String,
        val originalTvgId: String,
        val repairedTvgId: String,
        val matchType: String,
        val confidence: Int,
        val programmeCount: Int,
        val addedFromFallbackSources: Int,
        val status: String,
    )

    data class RepairResult(
        val repairedM3u: String,
        val mergedXmlTv: String,
        val reports: List<ChannelReport>,
        val matchedChannels: Int,
        val channelsWithProgrammes: Int,
        val channelsWithoutInformation: Int,
        val totalProgrammes: Int,
        val fallbackProgrammes: Int,
    )

    private data class Candidate(
        val sourceIndex: Int,
        val channel: XmlChannel,
        val score: Double,
        val type: String,
    )

    private data class ReconciledChannel(
        val id: String,
        val displayName: String,
        val programmes: List<Programme>,
    )

    fun parseM3u(text: String): M3uDocument {
        val lines = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val prefix = mutableListOf<String>()
        val items = mutableListOf<M3uItem>()
        val embeddedEpgUrls = lines.filter { it.startsWith("#EXTM3U", ignoreCase = true) }
            .flatMap { header ->
                val attrs = parseAttributes(header)
                listOf("url-tvg", "x-tvg-url", "tvg-url").flatMap { key ->
                    attrs[key].orEmpty().split(';', '|').map { it.trim() }.filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
                }
            }.distinct()
        var pendingExtInf: String? = null
        var pendingExtras = mutableListOf<String>()
        var foundFirstEntry = false
        var trailing = mutableListOf<String>()

        fun flushUnfinished() {
            val ext = pendingExtInf ?: return
            // An EXTINF line without a stream is not a usable playlist entry.
            if (!foundFirstEntry) prefix.add(ext) else trailing.add(ext)
            if (!foundFirstEntry) prefix.addAll(pendingExtras) else trailing.addAll(pendingExtras)
            pendingExtInf = null
            pendingExtras = mutableListOf()
        }

        for (raw in lines) {
            val line = raw.trimEnd()
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                flushUnfinished()
                pendingExtInf = line
                pendingExtras = mutableListOf()
                continue
            }
            if (pendingExtInf != null) {
                if (line.isBlank() || line.startsWith('#')) {
                    pendingExtras.add(line)
                } else {
                    val ext = pendingExtInf!!
                    val attrs = parseAttributes(ext)
                    val comma = ext.indexOf(',')
                    val title = if (comma >= 0) ext.substring(comma + 1).trim() else ""
                    items.add(
                        M3uItem(
                            extInfLine = ext,
                            followingLines = pendingExtras.toList(),
                            streamUrl = line.trim(),
                            title = title,
                            tvgId = attrs["tvg-id"].orEmpty(),
                            tvgName = attrs["tvg-name"].orEmpty(),
                            logo = attrs["tvg-logo"].orEmpty(),
                            group = attrs["group-title"].orEmpty(),
                        ),
                    )
                    foundFirstEntry = true
                    pendingExtInf = null
                    pendingExtras = mutableListOf()
                }
            } else if (!foundFirstEntry) {
                if (line.isNotBlank()) prefix.add(line)
            } else if (line.isNotBlank()) {
                if (line.startsWith('#') && items.isNotEmpty()) {
                    val previous = items.last()
                    items[items.lastIndex] = previous.copy(afterStreamLines = previous.afterStreamLines + line)
                } else {
                    trailing.add(line)
                }
            }
        }
        flushUnfinished()
        return M3uDocument(prefix, items, trailing, embeddedEpgUrls)
    }

    fun parseXmlTv(input: InputStream, label: String): EpgSource {
        val channels = LinkedHashMap<String, XmlChannel>()
        val programmes = LinkedHashMap<String, MutableList<Programme>>()
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isValidating = false
        val reader = factory.newSAXParser().xmlReader

        // XMLTV files often contain a DOCTYPE. Resolve it locally to an empty
        // document and disable external entity/DTD loading to prevent network access.
        setFeatureSafely(reader, "http://xml.org/sax/features/external-general-entities", false)
        setFeatureSafely(reader, "http://xml.org/sax/features/external-parameter-entities", false)
        setFeatureSafely(reader, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> InputSource(StringReader("")) }

        val handler = object : DefaultHandler() {
            private var activeChannelId: String? = null
            private var activeChannelNames = mutableListOf<String>()
            private var activeProgramme: ProgrammeBuilder? = null
            private var textTag: String? = null
            private var textBuffer = StringBuilder()

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val tag = (qName ?: localName ?: "").lowercase(Locale.ROOT)
                when (tag) {
                    "channel" -> {
                        activeChannelId = attributes?.getValue("id")?.trim()?.takeIf { it.isNotEmpty() }
                        activeChannelNames = mutableListOf()
                    }
                    "programme" -> {
                        val channel = attributes?.getValue("channel")?.trim().orEmpty()
                        val start = parseXmlTvDate(attributes?.getValue("start").orEmpty())
                        val stop = parseXmlTvDate(attributes?.getValue("stop").orEmpty())
                        activeProgramme = if (channel.isNotBlank() && start != null && stop != null && stop > start) {
                            ProgrammeBuilder(channel, start, stop)
                        } else null
                    }
                    "display-name", "title", "sub-title", "desc", "category", "date", "episode-num", "country", "language" -> {
                        textTag = tag
                        textBuffer = StringBuilder()
                        if (tag == "title" && activeProgramme?.title.isNullOrBlank()) {
                            activeProgramme?.titleLanguage = attributes?.getValue("lang").orEmpty()
                        }
                        if (tag == "episode-num") activeProgramme?.episodeSystem = attributes?.getValue("system").orEmpty()
                    }
                    "icon" -> {
                        val src = attributes?.getValue("src")?.trim().orEmpty()
                        if (src.isNotBlank()) activeProgramme?.iconUrl = src
                    }
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (textTag != null && length > 0) textBuffer.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = (qName ?: localName ?: "").lowercase(Locale.ROOT)
                when (tag) {
                    "display-name" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank()) activeChannelNames.add(value)
                        textTag = null
                    }
                    "title" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank() && activeProgramme?.title.isNullOrBlank()) activeProgramme?.title = value
                        textTag = null
                    }
                    "sub-title" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank() && activeProgramme?.subTitle.isNullOrBlank()) activeProgramme?.subTitle = value
                        textTag = null
                    }
                    "desc" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank() && activeProgramme?.description.isNullOrBlank()) activeProgramme?.description = value
                        textTag = null
                    }
                    "category" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank()) activeProgramme?.categories?.add(value)
                        textTag = null
                    }
                    "date" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank() && activeProgramme?.date.isNullOrBlank()) activeProgramme?.date = value
                        textTag = null
                    }
                    "episode-num" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank() && activeProgramme?.episodeNumber.isNullOrBlank()) activeProgramme?.episodeNumber = value
                        textTag = null
                    }
                    "country" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank() && activeProgramme?.country.isNullOrBlank()) activeProgramme?.country = value
                        textTag = null
                    }
                    "language" -> {
                        val value = cleanText(textBuffer.toString())
                        if (value.isNotBlank() && activeProgramme?.programmeLanguage.isNullOrBlank()) activeProgramme?.programmeLanguage = value
                        textTag = null
                    }
                    "channel" -> {
                        val id = activeChannelId
                        if (!id.isNullOrBlank()) channels[id] = XmlChannel(id, activeChannelNames.distinct())
                        activeChannelId = null
                        activeChannelNames = mutableListOf()
                    }
                    "programme" -> {
                        val p = activeProgramme?.build()
                        if (p != null && p.title.isNotBlank()) {
                            programmes.getOrPut(p.channelId) { mutableListOf() }.add(p)
                        }
                        activeProgramme = null
                    }
                }
            }
        }
        reader.contentHandler = handler
        // Bound the decoded stream as well as the incoming stream so a tiny
        // gzip file cannot expand into an unbounded XML document.
        reader.parse(InputSource(BoundedInputStream(openPossiblyGzip(input), MAX_XMLTV_BYTES)))
        return EpgSource(
            label = label,
            channels = channels,
            programmes = programmes.mapValues { (_, values) -> values.sortedBy { it.startMillis } },
        )
    }

    private class ProgrammeBuilder(
        val channelId: String,
        val start: Long,
        val stop: Long,
    ) {
        var title = ""
        var description = ""
        val categories = mutableListOf<String>()
        var titleLanguage = ""
        var subTitle = ""
        var date = ""
        var episodeNumber = ""
        var episodeSystem = ""
        var country = ""
        var programmeLanguage = ""
        var iconUrl = ""
        fun build() = Programme(
            channelId = channelId,
            startMillis = start,
            stopMillis = stop,
            title = title,
            description = description,
            categories = categories.distinct(),
            titleLanguage = titleLanguage,
            subTitle = subTitle,
            date = date,
            episodeNumber = episodeNumber,
            episodeSystem = episodeSystem,
            country = country,
            programmeLanguage = programmeLanguage,
            iconUrl = iconUrl,
        )
    }

    fun repair(document: M3uDocument, sources: List<EpgSource>): RepairResult {
        val reports = mutableListOf<ChannelReport>()
        val repairedLines = StringBuilder()
        val reconciledById = LinkedHashMap<String, ReconciledChannel>()
        var matchedCount = 0
        var withPrograms = 0
        var withoutInfo = 0
        var fallbackPrograms = 0

        for (line in document.prefixLines) repairedLines.append(line).append('\n')
        if (document.prefixLines.none { it.startsWith("#EXTM3U", ignoreCase = true) }) {
            // Keep a valid header at the top when the source playlist omitted it.
            val old = repairedLines.toString()
            repairedLines.setLength(0)
            repairedLines.append("#EXTM3U\n").append(old)
        }

        for (item in document.items) {
            val candidates = findCandidates(item, sources)
            val primary = candidates.firstOrNull()
            val merged = if (primary != null) mergeProgrammes(candidates, sources) else emptyList()
            val mappedId = primary?.channel?.id.orEmpty()
            val repairedExtInf = if (primary != null) {
                var line = item.extInfLine
                line = setM3uAttribute(line, "tvg-id", mappedId)
                val name = primary.channel.displayNames.firstOrNull().orEmpty()
                if (item.tvgName.isBlank() && name.isNotBlank()) line = setM3uAttribute(line, "tvg-name", name)
                line
            } else item.extInfLine

            repairedLines.append(repairedExtInf).append('\n')
            item.followingLines.forEach { repairedLines.append(it).append('\n') }
            repairedLines.append(item.streamUrl).append('\n')
            item.afterStreamLines.forEach { repairedLines.append(it).append('\n') }

            val name = item.tvgName.ifBlank { item.title.ifBlank { item.tvgId.ifBlank { "Unnamed channel" } } }
            if (primary == null) {
                withoutInfo++
                reports.add(ChannelReport(name, item.tvgId, item.tvgId, "No safe match", 0, 0, 0, "No matching XMLTV channel"))
                continue
            }

            matchedCount++
            if (merged.isNotEmpty()) withPrograms++ else withoutInfo++
            val fromFallback = countFallbackProgrammes(candidates, sources, merged)
            fallbackPrograms += fromFallback
            val canonicalName = primary.channel.displayNames.firstOrNull().orEmpty().ifBlank { name }
            val previous = reconciledById[mappedId]
            val joined = if (previous == null) merged else mergeListsWithoutOverlap(previous.programmes, merged)
            reconciledById[mappedId] = ReconciledChannel(mappedId, canonicalName, joined)
            reports.add(
                ChannelReport(
                    name = name,
                    originalTvgId = item.tvgId,
                    repairedTvgId = mappedId,
                    matchType = primary.type,
                    confidence = (primary.score * 100).toInt().coerceIn(0, 100),
                    programmeCount = merged.size,
                    addedFromFallbackSources = fromFallback,
                    status = if (merged.isEmpty()) "Channel matched; no programmes found" else "Completed",
                ),
            )
        }
        document.suffixLines.forEach { repairedLines.append(it).append('\n') }

        val outputProgrammeCount = reconciledById.values.sumOf { it.programmes.size }
        return RepairResult(
            repairedM3u = repairedLines.toString(),
            mergedXmlTv = buildXmlTv(reconciledById.values.toList()),
            reports = reports,
            matchedChannels = matchedCount,
            channelsWithProgrammes = withPrograms,
            channelsWithoutInformation = withoutInfo,
            totalProgrammes = outputProgrammeCount,
            fallbackProgrammes = fallbackPrograms,
        )
    }

    private fun findCandidates(item: M3uItem, sources: List<EpgSource>): List<Candidate> {
        val targetNames = listOf(item.tvgName, item.title).filter { it.isNotBlank() }.map(::normalizeName).filter { it.isNotBlank() }.distinct()
        val result = mutableListOf<Candidate>()
        sources.forEachIndexed { sourceIndex, source ->
            val idMatch = item.tvgId.takeIf { it.isNotBlank() }?.let { source.channels[it] }
            if (idMatch != null) {
                result.add(Candidate(sourceIndex, idMatch, 1.0, "Exact tvg-id"))
            } else {
                val scored = source.channels.values.map { channel ->
                    val names = channel.displayNames.map(::normalizeName).filter { it.isNotBlank() }
                    val best = names.maxOfOrNull { xmlName ->
                        targetNames.maxOfOrNull { target -> nameSimilarity(target, xmlName) } ?: 0.0
                    } ?: 0.0
                    channel to best
                }.sortedByDescending { it.second }
                val best = scored.firstOrNull() ?: return@forEachIndexed
                val runnerUp = scored.getOrNull(1)?.second ?: 0.0
                val exact = best.second >= 0.999
                val uniqueEnough = best.second - runnerUp >= 0.08 || scored.size == 1
                // Fuzzy matches are deliberately conservative to avoid wrong EPG assignment.
                if ((exact && uniqueEnough) || (best.second >= 0.94 && uniqueEnough)) {
                    result.add(Candidate(sourceIndex, best.first, best.second, if (exact) "Exact channel name" else "High-confidence name match"))
                }
            }
        }
        return result.sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.sourceIndex })
    }

    private fun mergeProgrammes(candidates: List<Candidate>, sources: List<EpgSource>): List<Programme> {
        val accepted = mutableListOf<Programme>()
        for (candidate in candidates) {
            val incoming = sources.getOrNull(candidate.sourceIndex)?.programmes?.get(candidate.channel.id).orEmpty()
            for (programme in incoming.sortedBy { it.startMillis }) {
                val duplicate = accepted.any {
                    it.startMillis == programme.startMillis && it.stopMillis == programme.stopMillis && normalizeName(it.title) == normalizeName(programme.title)
                }
                if (duplicate) continue
                val overlaps = accepted.any { existing ->
                    programme.startMillis < existing.stopMillis && programme.stopMillis > existing.startMillis
                }
                // Higher-confidence sources are considered first. Lower-priority overlapping
                // programmes are skipped; they can only fill actual schedule gaps.
                if (!overlaps) accepted.add(programme)
            }
        }
        return accepted.sortedBy { it.startMillis }
    }

    private fun countFallbackProgrammes(candidates: List<Candidate>, sources: List<EpgSource>, merged: List<Programme>): Int {
        if (candidates.size < 2 || merged.isEmpty()) return 0
        val primaryIndex = candidates.first().sourceIndex
        val primaryIds = sources.getOrNull(primaryIndex)?.programmes?.get(candidates.first().channel.id).orEmpty()
            .map { Triple(it.startMillis, it.stopMillis, normalizeName(it.title)) }.toSet()
        return merged.count { Triple(it.startMillis, it.stopMillis, normalizeName(it.title)) !in primaryIds }
    }

    private fun mergeListsWithoutOverlap(first: List<Programme>, second: List<Programme>): List<Programme> {
        val result = first.toMutableList()
        for (p in second.sortedBy { it.startMillis }) {
            if (result.none { it.startMillis < p.stopMillis && it.stopMillis > p.startMillis }) result.add(p)
        }
        return result.sortedBy { it.startMillis }
    }

    fun renderM3u(document: M3uDocument): String = buildString {
        document.prefixLines.forEach { append(it).append('\n') }
        document.items.forEach { item ->
            append(item.extInfLine).append('\n')
            item.followingLines.forEach { append(it).append('\n') }
            append(item.streamUrl).append('\n')
            item.afterStreamLines.forEach { append(it).append('\n') }
        }
        document.suffixLines.forEach { append(it).append('\n') }
    }

    private fun buildXmlTv(channels: List<ReconciledChannel>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<tv generator-info-name=\"EPG Completer\">\n")
        for (channel in channels) {
            append("  <channel id=\"").append(xmlEscape(channel.id)).append("\">\n")
            append("    <display-name>").append(xmlEscape(channel.displayName)).append("</display-name>\n")
            append("  </channel>\n")
        }
        val programmes = channels.flatMap { channel -> channel.programmes.map { it.copy(channelId = channel.id) } }
            .sortedWith(compareBy<Programme> { it.channelId }.thenBy { it.startMillis })
        for (p in programmes) {
            append("  <programme start=\"").append(formatXmlTvDate(p.startMillis))
                .append("\" stop=\"").append(formatXmlTvDate(p.stopMillis))
                .append("\" channel=\"").append(xmlEscape(p.channelId)).append("\">\n")
            append("    <title").append(if (p.titleLanguage.isNotBlank()) " lang=\"${xmlEscape(p.titleLanguage)}\"" else "")
                .append(">").append(xmlEscape(p.title)).append("</title>\n")
            if (p.subTitle.isNotBlank()) append("    <sub-title>").append(xmlEscape(p.subTitle)).append("</sub-title>\n")
            if (p.description.isNotBlank()) append("    <desc>").append(xmlEscape(p.description)).append("</desc>\n")
            if (p.date.isNotBlank()) append("    <date>").append(xmlEscape(p.date)).append("</date>\n")
            p.categories.forEach { category -> append("    <category>").append(xmlEscape(category)).append("</category>\n") }
            if (p.episodeNumber.isNotBlank()) {
                append("    <episode-num")
                if (p.episodeSystem.isNotBlank()) append(" system=\"").append(xmlEscape(p.episodeSystem)).append("\"")
                append(">").append(xmlEscape(p.episodeNumber)).append("</episode-num>\n")
            }
            if (p.country.isNotBlank()) append("    <country>").append(xmlEscape(p.country)).append("</country>\n")
            if (p.programmeLanguage.isNotBlank()) append("    <language>").append(xmlEscape(p.programmeLanguage)).append("</language>\n")
            if (p.iconUrl.isNotBlank()) append("    <icon src=\"").append(xmlEscape(p.iconUrl)).append("\"/>\n")
            append("  </programme>\n")
        }
        append("</tv>\n")
    }

    private fun setM3uAttribute(line: String, name: String, value: String): String {
        val escaped = value.replace("&", "&amp;").replace("\"", "&quot;")
        val pattern = Regex("(?i)(\\b${Regex.escape(name)}\\s*=\\s*)(\"[^\"]*\"|'[^']*'|[^\\s,]*)")
        if (pattern.containsMatchIn(line)) return pattern.replace(line) { "${it.groupValues[1]}\"$escaped\"" }
        val comma = line.indexOf(',')
        if (comma >= 0) return line.substring(0, comma).trimEnd() + " $name=\"$escaped\"" + line.substring(comma)
        return line.trimEnd() + " $name=\"$escaped\""
    }

    private fun parseAttributes(line: String): Map<String, String> {
        val comma = line.indexOf(',')
        val header = if (comma >= 0) line.substring(0, comma) else line
        val regex = Regex("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s,]*))")
        return regex.findAll(header).associate { match ->
            val value = match.groups[2]?.value ?: match.groups[3]?.value ?: match.groups[4]?.value.orEmpty()
            match.groupValues[1].lowercase(Locale.ROOT) to value
        }
    }

    private fun normalizeName(value: String): String {
        var text = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase(Locale.ROOT)
            .replace('&', ' ')
        text = text.replace(Regex("\\b(hd|fhd|uhd|4k|sd)\\s*$", RegexOption.IGNORE_CASE), "")
        return text.replace(Regex("[^\\p{L}\\p{N}]"), "")
    }

    private fun nameSimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        val max = maxOf(a.length, b.length)
        if (max == 0) return 0.0
        val distance = levenshtein(a, b)
        return 1.0 - distance.toDouble() / max.toDouble()
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val current = IntArray(b.length + 1)
            current[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                current[j + 1] = minOf(current[j] + 1, previous[j + 1] + 1, previous[j] + cost)
            }
            previous = current
        }
        return previous[b.length]
    }

    private fun parseXmlTvDate(value: String): Long? {
        val text = value.trim()
        if (text.isEmpty()) return null
        val patterns = listOf("yyyyMMddHHmmss Z", "yyyyMMddHHmmssZ", "yyyyMMddHHmmss")
        for (pattern in patterns) {
            val parser = SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                if (pattern == "yyyyMMddHHmmss") timeZone = TimeZone.getDefault()
            }
            val position = ParsePosition(0)
            val date = parser.parse(text, position)
            if (date != null && position.index == text.length) return date.time
        }
        return null
    }

    private fun formatXmlTvDate(millis: Long): String = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).run {
        timeZone = TimeZone.getTimeZone("UTC")
        format(Date(millis))
    }

    private fun openPossiblyGzip(input: InputStream): InputStream {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input)
        buffered.mark(2)
        val a = buffered.read()
        val b = buffered.read()
        buffered.reset()
        return if (a == 0x1f && b == 0x8b) GZIPInputStream(buffered) else buffered
    }

    private class BoundedInputStream(input: InputStream, private val maxBytes: Long) : java.io.FilterInputStream(input) {
        private var total = 0L
        override fun read(): Int {
            val value = super.read()
            if (value >= 0) add(1)
            return value
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = super.read(buffer, offset, length)
            if (count > 0) add(count)
            return count
        }
        private fun add(count: Int) {
            total += count
            if (total > maxBytes) throw IllegalArgumentException("Decoded XMLTV exceeds the allowed size")
        }
    }

    private fun setFeatureSafely(reader: org.xml.sax.XMLReader, name: String, value: Boolean) {
        try { reader.setFeature(name, value) } catch (_: Exception) { /* Android parser support differs by version. */ }
    }

    private fun cleanText(value: String): String = value
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
