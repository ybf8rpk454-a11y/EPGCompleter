import com.epgcompleter.core.EpgEngine
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

private fun xml(source: String, label: String) = EpgEngine.parseXmlTv(
    ByteArrayInputStream(source.toByteArray(Charsets.UTF_8)), label
)

fun main() {
    val m3u = """#EXTM3U url-tvg="https://provider.invalid/epg.xml.gz"
#EXTINF:-1 tvg-id="news.one" tvg-name="News One",News One HD
#EXTVLCOPT:http-user-agent=Test
https://stream.invalid/one
#EXTGRP:News
#EXTINF:-1,Channel Two HD
https://stream.invalid/two
"""
    val document = EpgEngine.parseM3u(m3u)
    check(document.items.size == 2) { "Expected two M3U channels" }
    check(document.embeddedEpgUrls.single() == "https://provider.invalid/epg.xml.gz") { "Expected embedded M3U EPG URL to be detected" }
    check(document.items[0].followingLines.single().startsWith("#EXTVLCOPT")) { "EXTVLCOPT must stay before its stream URL" }
    check(document.items[0].afterStreamLines.single() == "#EXTGRP:News") { "Inter-entry metadata must not move to the end of the playlist" }

    val primary = xml(
        """<?xml version="1.0"?>
        <!DOCTYPE tv SYSTEM "https://example.invalid/xmltv.dtd">
        <tv>
          <channel id="news.one"><display-name>News One</display-name></channel>
          <programme start="20261223000000 +0000" stop="20261223010000 +0000" channel="news.one">
            <title lang="he">Morning news</title><sub-title>Opening edition</sub-title><desc>Daily headlines</desc>
            <date>20261223</date><category>News</category><category>Live</category>
            <episode-num system="onscreen">1.1</episode-num><country>Israel</country><language>Hebrew</language>
            <icon src="https://example.invalid/news.png"/>
          </programme>
        </tv>""",
        "primary",
    )
    val fallback = xml(
        """<?xml version="1.0"?>
        <tv>
          <channel id="channel.two"><display-name>Channel Two</display-name></channel>
          <channel id="news.one"><display-name>News One HD</display-name></channel>
          <programme start="20261223010000 +0000" stop="20261223020000 +0000" channel="channel.two"><title>Sports update</title></programme>
          <programme start="20261223003000 +0000" stop="20261223013000 +0000" channel="news.one"><title>Conflicting programme</title></programme>
          <programme start="20261223010000 +0000" stop="20261223020000 +0000" channel="news.one"><title>Later news</title></programme>
        </tv>""",
        "fallback",
    )
    val result = EpgEngine.repair(document, listOf(primary, fallback))
    check(result.matchedChannels == 2) { "Expected both channels to be mapped" }
    check(result.channelsWithProgrammes == 2) { "Expected programme data for both channels" }
    check(result.repairedM3u.contains("tvg-id=\"channel.two\"")) { "Expected tvg-id to be completed" }
    check(result.repairedM3u.contains("#EXTGRP:News\n#EXTINF")) { "M3U metadata order was not preserved" }
    check(result.mergedXmlTv.contains("Morning news")) { "Missing primary XMLTV programme" }
    check(result.mergedXmlTv.contains("<sub-title>Opening edition</sub-title>")) { "Subtitle metadata was not preserved" }
    check(result.mergedXmlTv.contains("<episode-num system=\"onscreen\">1.1</episode-num>")) { "Episode number metadata was not preserved" }
    check(result.mergedXmlTv.contains("<icon src=\"https://example.invalid/news.png\"/>")) { "Programme icon metadata was not preserved" }
    check(result.mergedXmlTv.contains("Sports update")) { "Missing second-channel XMLTV programme" }
    check(result.mergedXmlTv.contains("Later news")) { "A fallback programme in a schedule gap should be added" }
    check(!result.mergedXmlTv.contains("Conflicting programme")) { "An overlapping fallback programme must not replace primary data" }
    check(result.fallbackProgrammes == 1) { "Expected exactly one programme added from a fallback source" }

    val ambiguousXml = xml(
        """<tv>
          <channel id="x"><display-name>Same Name</display-name></channel>
          <channel id="y"><display-name>Same Name</display-name></channel>
        </tv>""",
        "ambiguous",
    )
    val ambiguousM3u = EpgEngine.parseM3u("""#EXTM3U
#EXTINF:-1,Same Name
https://stream.invalid/same
""")
    val ambiguous = EpgEngine.repair(ambiguousM3u, listOf(ambiguousXml))
    check(ambiguous.matchedChannels == 0) { "Ambiguous name must not be auto-matched" }

    val gzBytes = ByteArrayOutputStream().use { out ->
        GZIPOutputStream(out).use { it.write("<tv><channel id=\"gzip.id\"><display-name>Gzip</display-name></channel></tv>".toByteArray()) }
        out.toByteArray()
    }
    val gzipSource = EpgEngine.parseXmlTv(ByteArrayInputStream(gzBytes), "gzip")
    check(gzipSource.channels.containsKey("gzip.id")) { "Gzip XMLTV input was not decoded" }

    println("Core smoke tests passed: M3U order, XMLTV + DTD, gzip, fallback gap merge, overlap protection, ID repair, ambiguity guard.")
}
