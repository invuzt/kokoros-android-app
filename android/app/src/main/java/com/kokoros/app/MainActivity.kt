package com.kokoros.app

import android.content.ContentValues
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var outputText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var downloadBtn: Button
    private lateinit var pickDirBtn: Button
    private lateinit var initBtn: Button
    private lateinit var synthBtn: Button
    private lateinit var textInput: EditText
    private lateinit var langInput: EditText
    private lateinit var voiceSpinner: Spinner
    private lateinit var speedSeek: SeekBar
    private lateinit var speedLabel: TextView

    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .followRedirects(true).followSslRedirects(true).build()

    private var tts: OfflineTts? = null
    private var mediaPlayer: MediaPlayer? = null

    private val modelDir: File by lazy { File(filesDir, "kokoro-multi-lang-v1_0") }
    private val baseUrl = "https://huggingface.co/csukuangfj/kokoro-multi-lang-v1_0/resolve/main"

    // Minimal files needed for Kokoro multi-lang (en/zh) in sherpa-onnx; espeak-ng-data is big, we download selectively if present in assets? 
    // We'll download required core files. espeak-ng-data is needed for some phonemization; sherpa kokoro can use lexicon. We'll use lexicon + tokens + model + voices.
    private val requiredFiles = listOf(
        "model.onnx", "voices.bin", "tokens.txt",
        "lexicon-us-en.txt", "lexicon-gb-en.txt", "lexicon-zh.txt",
        "date-zh.fst", "number-zh.fst", "phone-zh.fst"
    )

    private val pickModelDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) importModelDir(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        outputText = findViewById(R.id.outputText)
        progressBar = findViewById(R.id.progressBar)
        downloadBtn = findViewById(R.id.downloadBtn)
        pickDirBtn = findViewById(R.id.pickModelBtn)
        initBtn = findViewById(R.id.initBtn)
        synthBtn = findViewById(R.id.synthBtn)
        textInput = findViewById(R.id.textInput)
        langInput = findViewById(R.id.langInput)
        voiceSpinner = findViewById(R.id.voiceSpinner)
        speedSeek = findViewById(R.id.speedSeek)
        speedLabel = findViewById(R.id.speedLabel)

        findViewById<Button>(R.id.pickVoicesBtn).visibility = android.view.View.GONE
        pickDirBtn.text = "Pilih Folder Model (sudah ada)"

        val defaultVoices = (0..52).map { "Speaker $it" }
        voiceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, defaultVoices)

        speedSeek.setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                speedLabel.text = "Speed: %.2fx".format(speedFrom(progress))
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        downloadBtn.setOnClickListener { downloadAndInit() }
        pickDirBtn.setOnClickListener { pickModelDir.launch(null) }
        initBtn.setOnClickListener { lifecycleScope.launch { initEngine() } }
        synthBtn.setOnClickListener { onSynth() }

        refreshStatus()
        if (hasRequiredFiles()) lifecycleScope.launch { initEngine() }
    }

    private fun speedFrom(p: Int) = 0.5f + (p / 100f)

    private fun hasRequiredFiles(): Boolean = requiredFiles.all { File(modelDir, it).exists() && File(modelDir, it).length() > 0 }

    private fun refreshStatus(msg: String? = null) {
        val ok = requiredFiles.count { File(modelDir, it).exists() }
        statusText.text = msg ?: "Model files: $ok/${requiredFiles.size} | Engine: ${if (tts != null) "ready" else "not initialized"}\nDir: ${modelDir.absolutePath}"
    }

    private fun setBusy(b: Boolean) {
        listOf(downloadBtn, pickDirBtn, initBtn, synthBtn).forEach { it.isEnabled = !b }
    }

    private fun downloadAndInit() {
        lifecycleScope.launch {
            try {
                setBusy(true)
                modelDir.mkdirs()
                for ((i, name) in requiredFiles.withIndex()) {
                    val dest = File(modelDir, name)
                    if (dest.exists() && dest.length() > 0) continue
                    downloadFile("$baseUrl/$name", dest, name, i + 1, requiredFiles.size)
                }
                initEngine()
            } catch (e: Exception) {
                refreshStatus("Download error: ${e.message}")
            } finally { setBusy(false); progressBar.isIndeterminate = false }
        }
    }

    private suspend fun downloadFile(url: String, dest: File, label: String, idx: Int, total: Int) = withContext(Dispatchers.IO) {
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        if (tmp.exists()) tmp.delete()
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code} for $label")
            val body = resp.body ?: throw RuntimeException("Empty body")
            val len = body.contentLength()
            var read = 0L
            body.byteStream().use { ins -> FileOutputStream(tmp).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(buf); if (n <= 0) break
                    out.write(buf, 0, n); read += n
                    val pct = if (len > 0) ((read * 100) / len).toInt() else -1
                    withContext(Dispatchers.Main) {
                        progressBar.isIndeterminate = len <= 0
                        if (pct >= 0) progressBar.progress = pct
                        statusText.text = "Downloading $idx/$total: $label ${if (pct>=0) "$pct%" else "${read/1024/1024}MB"}"
                    }
                }
                out.flush()
            }}
        }
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
    }

    private fun importModelDir(uri: Uri) {
        lifecycleScope.launch {
            try {
                setBusy(true)
                progressBar.isIndeterminate = true
                refreshStatus("Mengimpor folder model...")
                withContext(Dispatchers.IO) { copyTree(uri, modelDir) }
                initEngine()
            } catch (e: Exception) {
                refreshStatus("Import error: ${e.message}")
            } finally { setBusy(false); progressBar.isIndeterminate = false }
        }
    }

    private fun copyTree(treeUri: Uri, destDir: File) {
        destDir.mkdirs()
        val docId = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        contentResolver.query(childrenUri, arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE
        ), null, null, null)?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndexOrThrow(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndexOrThrow(android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (c.moveToNext()) {
                val childId = c.getString(idIdx)
                val name = c.getString(nameIdx)
                val mime = c.getString(mimeIdx)
                val childUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                    copyTree(android.provider.DocumentsContract.buildTreeDocumentUri(treeUri.authority, childId), File(destDir, name))
                } else {
                    copyUriToFile(childUri, File(destDir, name))
                }
            }
        }
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        if (tmp.exists()) tmp.delete()
        contentResolver.openInputStream(uri).use { ins ->
            if (ins == null) return
            FileOutputStream(tmp).use { out -> ins.copyTo(out); out.flush() }
        }
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
    }

    private suspend fun initEngine() = withContext(Dispatchers.Default) {
        if (!hasRequiredFiles()) {
            withContext(Dispatchers.Main) { refreshStatus("File model belum lengkap. Download atau pilih folder model.") }
            return@withContext
        }
        withContext(Dispatchers.Main) { progressBar.isIndeterminate = true; refreshStatus("Initializing sherpa-onnx Kokoro engine...") }
        try {
            tts?.release(); tts = null
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = File(modelDir, "model.onnx").absolutePath,
                        voices = File(modelDir, "voices.bin").absolutePath,
                        tokens = File(modelDir, "tokens.txt").absolutePath,
                        dataDir = File(modelDir, "espeak-ng-data").absolutePath, // optional, ignored if lexicon used
                        lexicon = listOf("lexicon-us-en.txt","lexicon-gb-en.txt","lexicon-zh.txt").joinToString(",") { File(modelDir, it).absolutePath },
                        lang = "en-us,zh"
                    ),
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                ),
                ruleFsts = listOf("date-zh.fst","number-zh.fst","phone-zh.fst").map { File(modelDir, it).absolutePath }.filter { File(it).exists() }.joinToString(",")
            )
            tts = OfflineTts(config = config)
            withContext(Dispatchers.Main) {
                val n = tts?.numSpeakers() ?: 0
                if (n > 0) {
                    val voices = (0 until n).map { "Speaker $it" }
                    voiceSpinner.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, voices)
                }
                refreshStatus("Engine ready. Speakers: ${tts?.numSpeakers()} | SR: ${tts?.sampleRate()}")
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.Main) { refreshStatus("Init error: ${e.message}") }
        } finally {
            withContext(Dispatchers.Main) { progressBar.isIndeterminate = false }
        }
    }

    private fun onSynth() {
        val text = textInput.text.toString().trim()
        if (text.isEmpty()) { Toast.makeText(this, "Teks kosong", Toast.LENGTH_SHORT).show(); return }
        val engine = tts ?: run { Toast.makeText(this, "Engine belum siap", Toast.LENGTH_SHORT).show(); return }
        val sid = voiceSpinner.selectedItemPosition.coerceAtLeast(0)
        val speed = speedFrom(speedSeek.progress)

        lifecycleScope.launch {
            setBusy(true); progressBar.isIndeterminate = true; refreshStatus("Generating...")
            try {
                val audio = withContext(Dispatchers.Default) { engine.generate(text = text, sid = sid, speed = speed) }
                val wav = withContext(Dispatchers.IO) {
                    val f = File(cacheDir, "kokoros_${System.currentTimeMillis()}.wav")
                    writeWav(f, audio.samples, audio.sampleRate)
                    f
                }
                val saved = withContext(Dispatchers.IO) { saveToDownloads(wav) }
                outputText.text = "Output: $saved"
                refreshStatus("Done. Saved to Downloads/Kokoros")
                play(wav)
            } catch (e: Throwable) {
                refreshStatus("TTS error: ${e.message}")
            } finally { setBusy(false); progressBar.isIndeterminate = false }
        }
    }

    private fun writeWav(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            val bits = 16; val channels = 1
            val byteRate = sampleRate * channels * bits / 8
            val dataSize = samples.size * 2
            out.write("RIFF".toByteArray()); out.write(le32(36 + dataSize)); out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray()); out.write(le32(16)); out.write(le16(1)); out.write(le16(channels))
            out.write(le32(sampleRate)); out.write(le32(byteRate)); out.write(le16(channels * bits / 8)); out.write(le16(bits))
            out.write("data".toByteArray()); out.write(le32(dataSize))
            for (s in samples) {
                val v = (s.coerceIn(-1f, 1f) * 32767f).toInt()
                out.write(v and 0xff); out.write((v shr 8) and 0xff)
            }
        }
    }
    private fun le16(v: Int) = byteArrayOf((v and 0xff).toByte(), ((v shr 8) and 0xff).toByte())
    private fun le32(v: Int) = byteArrayOf((v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(), ((v shr 16) and 0xff).toByte(), ((v shr 24) and 0xff).toByte())

    private fun saveToDownloads(src: File): String {
        val name = src.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Kokoros")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw RuntimeException("MediaStore failed")
            contentResolver.openOutputStream(uri).use { out -> FileInputStream(src).use { it.copyTo(out!!) } }
            values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0); contentResolver.update(uri, values, null, null)
            return "Download/Kokoros/$name"
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Kokoros")
            dir.mkdirs(); val dest = File(dir, name); src.copyTo(dest, overwrite = true); return dest.absolutePath
        }
    }

    private fun play(f: File) = runCatching { mediaPlayer?.release(); mediaPlayer = MediaPlayer().apply { setDataSource(f.absolutePath); prepare(); start() } }

    override fun onDestroy() { mediaPlayer?.release(); tts?.release(); super.onDestroy() }
}
