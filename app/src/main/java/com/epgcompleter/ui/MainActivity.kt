package com.epgcompleter.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.epgcompleter.core.EpgEngine
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream

class MainActivity : Activity() {
    private lateinit var m3uUrlInput: EditText
    private lateinit var epgUrlsInput: EditText
    private lateinit var selectedFilesLabel: TextView
    private lateinit var resultLabel: TextView
    private lateinit var analyseButton: Button
    private lateinit var exportM3uButton: Button
    private lateinit var exportXmlButton: Button

    private var playlistUri: Uri? = null
    private val epgUris = mutableListOf<Uri>()
    private var repairResult: EpgEngine.RepairResult? = null
    private var busy = false

    companion object {
        private const val REQUEST_PLAYLIST = 101
        private const val REQUEST_EPG_FILES = 102
        private const val REQUEST_SAVE_M3U = 201
        private const val REQUEST_SAVE_XML = 202
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B1020.toInt())
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isFocusable = false
            addView(root)
        }

        root.addView(text("EPG Completer", 28f, true, 0xFFF5F7FF.toInt()).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(26), dp(12), dp(4))
        })
        root.addView(text("איחוד מקורות EPG ותיקון שיוך ערוצים", 16f, false, 0xFFB9C5DE.toInt()).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), 0, dp(12), dp(22))
        })

        val playlistCard = section("1. רשימת ערוצים (M3U)")
        playlistCard.addView(text("בחר קובץ M3U או הזן כתובת URL. אפשר להשתמש בקובץ מקומי או בקישור של הספק.", 14f))
        m3uUrlInput = editField("https://example.com/playlist.m3u", false)
        playlistCard.addView(m3uUrlInput, matchWrap())
        playlistCard.addView(actionButton("בחירת קובץ M3U") {
            openDocument(REQUEST_PLAYLIST, false)
        }, matchWrap(top = 8))
        root.addView(playlistCard, matchWrap(bottom = 14))

        val epgCard = section("2. מקורות לוח שידורים (XMLTV)")
        epgCard.addView(text("הוסף כמה מקורות XMLTV שתרצה. כל כתובת בשורה נפרדת. נתמכים גם קובצי XML, XML.GZ וכתובות HTTPS/HTTP.", 14f))
        epgUrlsInput = editField("כתובת XMLTV אחת בכל שורה", true).apply {
            setText("https://www.open-epg.com/files/israel.xml.gz\nhttps://www.free-epg.de/api/epg/il.xml.gz")
        }
        epgCard.addView(epgUrlsInput, matchWrap())
        epgCard.addView(actionButton("בחירת קובצי XMLTV") {
            openDocument(REQUEST_EPG_FILES, true)
        }, matchWrap(top = 8))
        root.addView(epgCard, matchWrap(bottom = 14))

        selectedFilesLabel = text("לא נבחרו קבצים מקומיים.", 13f, false, 0xFFAAB6CF.toInt())
        selectedFilesLabel.setPadding(dp(18), 0, dp(18), dp(14))
        root.addView(selectedFilesLabel, matchWrap())

        val runCard = section("3. בדיקה והשלמה")
        runCard.addView(text("ההתאמה מתבצעת לפי tvg-id, אחר כך לפי שם ערוץ מדויק, ורק לבסוף לפי דמיון גבוה וחד־משמעי. לוחות חופפים ממקור משני לא ידרסו מידע ממקור עדיף.", 14f))
        analyseButton = actionButton("בדיקת ערוצים והשלמת EPG") { runRepair() }
        runCard.addView(analyseButton, matchWrap(top = 10))
        root.addView(runCard, matchWrap(bottom = 14))

        val outputCard = section("4. תוצאות וייצוא")
        resultLabel = text("עדיין לא בוצעה בדיקה.", 14f, false, 0xFFE5EAF5.toInt())
        resultLabel.setPadding(0, dp(4), 0, dp(12))
        outputCard.addView(resultLabel, matchWrap())
        exportM3uButton = actionButton("שמירת M3U מתוקן", false) { saveDocument(REQUEST_SAVE_M3U) }
        exportXmlButton = actionButton("שמירת XMLTV מאוחד", false) { saveDocument(REQUEST_SAVE_XML) }
        exportM3uButton.isEnabled = false
        exportXmlButton.isEnabled = false
        outputCard.addView(exportM3uButton, matchWrap(bottom = 8))
        outputCard.addView(exportXmlButton, matchWrap())
        root.addView(outputCard, matchWrap(bottom = 14))

        val privacyCard = section("פרטיות ואבטחה")
        privacyCard.addView(text("• ללא חשבון וללא הרשמה.\n• ללא פרסומות, SDK פרסומי או Analytics.\n• אין שליחת מידע לשרת של האפליקציה.\n• הקבצים מעובדים במכשיר ונשמרים רק במקום שתבחר.\n• האפליקציה מתחברת רק לכתובות שמופיעות בשדה EPG או בכותרת ה־M3U.\n• מקורות HTTP אינם מוצפנים; עדיף להשתמש ב־HTTPS.", 14f))
        root.addView(privacyCard, matchWrap(bottom = 26))

        setContentView(scroll)
    }

    private fun section(title: String): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = rounded(0xFF151F35.toInt(), 0xFF293753.toInt(), 1)
        }
        card.addView(text(title, 18f, true, 0xFFF5F7FF.toInt()).apply {
            setPadding(0, 0, 0, dp(10))
        })
        return card
    }

    private fun text(value: String, size: Float, bold: Boolean = false, color: Int = 0xFFDCE4F5.toInt()): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.RIGHT
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG_RTL
        setLineSpacing(dp(2).toFloat(), 1.08f)
    }

    private fun editField(hint: String, multiline: Boolean): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(0xFF71809D.toInt())
        setTextColor(0xFFF5F7FF.toInt())
        textSize = 14f
        inputType = if (multiline) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setSingleLine(!multiline)
        minLines = if (multiline) 3 else 1
        maxLines = if (multiline) 7 else 1
        gravity = if (multiline) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL or Gravity.START
        textDirection = View.TEXT_DIRECTION_LTR
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setPadding(dp(12), dp(11), dp(12), dp(11))
        background = rounded(0xFF0D172A.toInt(), 0xFF344665.toInt(), 1)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private fun actionButton(label: String, enabled: Boolean = true, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 15f
        isAllCaps = false
        isFocusable = true
        isFocusableInTouchMode = true
        minHeight = dp(54)
        setTextColor(if (enabled) 0xFFFFFFFF.toInt() else 0xFF8996AD.toInt())
        background = rounded(if (enabled) 0xFF3157A6.toInt() else 0xFF29344A.toInt(), 0xFF496AB2.toInt(), 1)
        this.isEnabled = enabled
        setOnFocusChangeListener { view, focused ->
            view.background = rounded(if (focused && this.isEnabled) 0xFF426DC4.toInt() else if (this.isEnabled) 0xFF3157A6.toInt() else 0xFF29344A.toInt(), if (focused) 0xFFB8D1FF.toInt() else 0xFF496AB2.toInt(), if (focused) 2 else 1)
        }
        setOnClickListener { onClick() }
    }

    private fun rounded(fill: Int, stroke: Int, strokeDp: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14).toFloat()
        setColor(fill)
        setStroke(dp(strokeDp), stroke)
    }

    private fun matchWrap(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply {
        if (top != 0 || bottom != 0) setMargins(0, dp(top), 0, dp(bottom))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun openDocument(requestCode: Int, multiple: Boolean) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, requestCode)
    }

    private fun saveDocument(requestCode: Int) {
        val result = repairResult ?: return
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (requestCode == REQUEST_SAVE_M3U) "audio/x-mpegurl" else "application/xml"
            putExtra(Intent.EXTRA_TITLE, if (requestCode == REQUEST_SAVE_M3U) "channels-repaired.m3u" else "epg-merged.xml")
        }
        startActivityForResult(intent, requestCode)
    }

    @Deprecated("Activity result API retained to keep the application dependency-free")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQUEST_PLAYLIST -> {
                playlistUri = data.data
                takePersistablePermission(data.data)
                updateSelectedFilesLabel()
            }
            REQUEST_EPG_FILES -> {
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { epgUris.add(it); takePersistablePermission(it) }
                } else data.data?.let { epgUris.add(it); takePersistablePermission(it) }
                updateSelectedFilesLabel()
            }
            REQUEST_SAVE_M3U -> writeOutput(data.data, repairResult?.repairedM3u.orEmpty(), "M3U")
            REQUEST_SAVE_XML -> writeOutput(data.data, repairResult?.mergedXmlTv.orEmpty(), "XMLTV")
        }
    }

    private fun takePersistablePermission(uri: Uri?) {
        if (uri == null) return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // Some document providers grant only a temporary permission.
        }
    }

    private fun updateSelectedFilesLabel() {
        val playlist = if (playlistUri == null) "לא נבחר קובץ M3U" else "נבחר קובץ M3U"
        selectedFilesLabel.text = "$playlist · נבחרו ${epgUris.size} קובצי XMLTV"
    }

    private fun runRepair() {
        if (busy) return
        val remoteM3u = m3uUrlInput.text.toString().trim()
        val remoteEpgUrls = epgUrlsInput.text.toString()
            .split('\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (playlistUri == null && remoteM3u.isBlank()) {
            setResultText("צריך לבחור קובץ M3U או להזין כתובת URL.")
            return
        }
        val selectedPlaylistUri = playlistUri
        val selectedEpgUris = epgUris.distinctBy { it.toString() }
        setBusy(true)
        setResultText("קורא את המקורות ומנתח את הערוצים…")
        Thread {
            try {
                val m3uText = if (remoteM3u.isNotBlank()) {
                    openRemote(remoteM3u).use { readLimitedText(it, EpgEngine.MAX_M3U_BYTES) }
                } else {
                    contentResolver.openInputStream(selectedPlaylistUri!!)?.use { readLimitedText(it, EpgEngine.MAX_M3U_BYTES) }
                        ?: throw IllegalStateException("Could not open playlist file")
                }
                val document = EpgEngine.parseM3u(m3uText)
                if (document.items.isEmpty()) throw IllegalArgumentException("No channels were found in the M3U file")
                val allRemoteEpgUrls = (document.embeddedEpgUrls + remoteEpgUrls).distinct()
                if (selectedEpgUris.isEmpty() && allRemoteEpgUrls.isEmpty()) {
                    throw IllegalArgumentException("M3U contains no embedded XMLTV source and no XMLTV sources were supplied")
                }

                val sources = mutableListOf<EpgEngine.EpgSource>()
                val warnings = mutableListOf<String>()
                var sourceNumber = 0
                // Embedded provider EPG URLs are usually the best starting point,
                // so give them source priority before the manually entered feeds.
                for (url in document.embeddedEpgUrls) {
                    sourceNumber++
                    try {
                        val parsed = openRemote(url).use { stream ->
                            EpgEngine.parseXmlTv(LimitedInputStream(stream, EpgEngine.MAX_XMLTV_BYTES), "XMLTV URL $sourceNumber")
                        }
                        if (parsed.channels.isEmpty() && parsed.programmes.isEmpty()) throw IllegalArgumentException("Empty XMLTV source")
                        sources.add(parsed)
                    } catch (_: Exception) {
                        warnings.add("מקור XMLTV שמופיע בכותרת M3U מספר $sourceNumber לא נקרא ודולג")
                    }
                }
                for (uri in selectedEpgUris) {
                    sourceNumber++
                    try {
                        val parsed = contentResolver.openInputStream(uri)?.use { stream ->
                            EpgEngine.parseXmlTv(LimitedInputStream(stream, EpgEngine.MAX_XMLTV_BYTES), "XMLTV file $sourceNumber")
                        } ?: throw IllegalStateException("Could not open XMLTV file")
                        if (parsed.channels.isEmpty() && parsed.programmes.isEmpty()) throw IllegalArgumentException("Empty XMLTV file")
                        sources.add(parsed)
                    } catch (_: Exception) {
                        warnings.add("קובץ XMLTV מקומי מספר $sourceNumber לא נקרא ודולג")
                    }
                }
                for (url in remoteEpgUrls.filterNot { it in document.embeddedEpgUrls }) {
                    sourceNumber++
                    try {
                        val parsed = openRemote(url).use { stream ->
                            EpgEngine.parseXmlTv(LimitedInputStream(stream, EpgEngine.MAX_XMLTV_BYTES), "XMLTV URL $sourceNumber")
                        }
                        if (parsed.channels.isEmpty() && parsed.programmes.isEmpty()) throw IllegalArgumentException("Empty XMLTV source")
                        sources.add(parsed)
                    } catch (_: Exception) {
                        warnings.add("מקור XMLTV מקוון מספר $sourceNumber לא נקרא ודולג")
                    }
                }
                if (sources.isEmpty()) throw IllegalArgumentException("No readable XMLTV sources")

                val result = EpgEngine.repair(document, sources)
                runOnUiThread {
                    repairResult = result
                    setBusy(false)
                    exportM3uButton.isEnabled = true
                    exportXmlButton.isEnabled = true
                    displayReport(result, warnings)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    setBusy(false)
                    setResultText("העיבוד נעצר בגלל מקור לא תקין, קובץ לא קריא או שגיאת רשת. בדוק את הקבצים והכתובות ונסה שוב. לא נשמרו שינויים במקורות המקוריים.")
                }
            }
        }.start()
    }

    private fun displayReport(result: EpgEngine.RepairResult, warnings: List<String>) {
        val summary = StringBuilder()
        summary.append("הבדיקה הושלמה.\n\n")
        summary.append("ערוצים ברשימה: ${result.reports.size}\n")
        summary.append("ערוצים שמופו למקור XMLTV: ${result.matchedChannels}\n")
        summary.append("ערוצים עם תוכניות שידור: ${result.channelsWithProgrammes}\n")
        summary.append("ערוצים ללא מידע תואם/תוכניות: ${result.channelsWithoutInformation}\n")
        summary.append("תוכניות שידור שאוחדו: ${result.totalProgrammes}\n")
        summary.append("תוכניות שנוספו ממקורות גיבוי: ${result.fallbackProgrammes}\n\n")
        summary.append("פירוט ערוצים:\n")
        result.reports.take(100).forEach { report ->
            summary.append("• ${report.name}: ${report.status} · ${report.programmeCount} תוכניות")
            if (report.matchType != "No safe match") summary.append(" · ${report.matchType} (${report.confidence}%)")
            summary.append('\n')
        }
        if (result.reports.size > 100) summary.append("\nמוצגים 100 ערוצים ראשונים מתוך ${result.reports.size}.")
        if (warnings.isNotEmpty()) {
            summary.append("\nמקורות שדולגו:\n")
            warnings.forEach { summary.append("• ").append(it).append('\n') }
        }
        summary.append("\n\nהקבצים המקוריים לא שונו. שמור את התוצאות לקבצים חדשים ובדוק אותן באפליקציית ה־IPTV לפני החלפה.")
        setResultText(summary.toString())
    }

    private fun setResultText(value: String) {
        if (::resultLabel.isInitialized) resultLabel.text = value
    }

    private fun setBusy(value: Boolean) {
        busy = value
        analyseButton.isEnabled = !value
        analyseButton.text = if (value) "מעבד…" else "בדיקת ערוצים והשלמת EPG"
    }

    private fun writeOutput(uri: Uri?, value: String, label: String) {
        if (uri == null) return
        setResultText("שומר את קובץ $label…")
        Thread {
            val message = try {
                contentResolver.openOutputStream(uri, "w")?.use { output -> output.write(value.toByteArray(Charsets.UTF_8)) }
                "קובץ $label נשמר בהצלחה במקום שבחרת."
            } catch (_: Exception) {
                "לא ניתן היה לשמור את קובץ $label. בחר יעד אחר ונסה שוב."
            }
            runOnUiThread { setResultText(message) }
        }.start()
    }

    private fun openRemote(address: String): InputStream {
        val parsed = URL(address)
        require(parsed.protocol.lowercase(Locale.ROOT) in setOf("http", "https")) { "Only HTTP/HTTPS sources are supported" }
        val connection = (parsed.openConnection() as HttpURLConnection).apply {
            connectTimeout = 25_000
            readTimeout = 90_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "EPGCompleter/1.0 (Android)")
            setRequestProperty("Accept", "application/xml,text/xml,*/*")
        }
        val responseCode = connection.responseCode
        if (responseCode !in 200..299) {
            connection.disconnect()
            throw IllegalStateException("Remote source returned HTTP $responseCode")
        }
        return object : FilterInputStream(connection.inputStream) {
            override fun close() {
                try { super.close() } finally { connection.disconnect() }
            }
        }
    }

    private fun readLimitedText(input: InputStream, maxBytes: Long): String {
        val bytes = readLimitedBytes(input, maxBytes)
        var data = bytes
        if (data.size >= 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) {
            GZIPInputStream(data.inputStream()).use { data = readLimitedBytes(it, maxBytes) }
        }
        return data.toString(Charsets.UTF_8)
    }

    private fun readLimitedBytes(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IllegalArgumentException("Source exceeds allowed size")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private class LimitedInputStream(input: InputStream, private val maxBytes: Long) : FilterInputStream(input) {
        private var total = 0L
        override fun read(): Int {
            val value = super.read()
            if (value >= 0) addCount(1)
            return value
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = super.read(buffer, offset, length)
            if (count > 0) addCount(count)
            return count
        }
        private fun addCount(count: Int) {
            total += count
            if (total > maxBytes) throw IllegalArgumentException("XMLTV source exceeds allowed size")
        }
    }
}
