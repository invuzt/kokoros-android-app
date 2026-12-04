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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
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
    private var downloadJob: Job? = null

    private val modelDir: File by lazy { File(filesDir, "kokoro-multi-lang-v1_0") }
    private val espeakDir: File by lazy { File(filesDir, "espeak-ng-data") }
    private val baseUrl = "https://huggingface.co/csukuangfj/kokoro-multi-lang-v1_0/resolve/main"
    private val espeakUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/espeak-ng-data.tar.bz2"

    // Kokoro v1.0 fp32 for better quality; also accept model.int8.onnx if user imports it.
    private val requiredFiles = listOf(
        "voices.bin", "tokens.txt",
        "lexicon-us-en.txt", "lexicon-gb-en.txt", "lexicon-zh.txt",
        "date-zh.fst", "number-zh.fst", "phone-zh.fst"
    )
    private val modelCandidates = listOf("model.onnx", "model.int8.onnx")

    private val voiceNames = listOf(
        "af_alloy","af_aoede","af_bella","af_heart","af_jessica","af_kore","af_nicole","af_nova","af_river","af_sarah","af_sky",
        "am_adam","am_echo","am_eric","am_fenrir","am_liam","am_michael","am_onyx","am_puck","am_santa",
        "bf_alice","bf_emma","bf_isabella","bf_lily",
        "bm_daniel","bm_fable","bm_george","bm_lewis",
        "ef_dora","em_alex","ff_siwis",
        "hf_alpha","hf_beta","hm_omega","hm_psi",
        "if_sara","im_nicola",
        "jf_alpha","jf_gongitsune","jf_nezumi","jf_tebukuro","jm_kumo",
        "pf_dora","pm_alex","pm_santa",
        "zf_xiaobei","zf_xiaoni","zf_xiaoxiao","zf_xiaoyi",
        "zm_yunjian","zm_yunxi","zm_yunxia","zm_yunyang","em_santa"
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
        pickDirBtn.text = "Pilih Folder Model"

        voiceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, voiceNames)
        voiceSpinner.setSelection(voiceNames.indexOf("af_heart").coerceAtLeast(0))

        speedSeek.setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                speedLabel.text = "Speed: %.2fx".format(speedFrom(progress))
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        downloadBtn.setOnClickListener { toggleDownload() }
        pickDirBtn.setOnClickListener { pickModelDir.launch(null) }
        initBtn.setOnClickListener { lifecycleScope.launch { initEngine() } }
        synthBtn.setOnClickListener { onSynth() }

        refreshStatus()
        if (hasRequiredFiles()) lifecycleScope.launch { initEngine() }
    }

    private fun speedFrom(p: Int) = 0.5f + (p / 100f)

    private fun hasEspeakData(): Boolean =
        File(espeakDir, "phontab").exists() && File(espeakDir, "phonindex").exists() &&
            File(espeakDir, "phondata").exists() && File(espeakDir, "intonations").exists()

    private fun isFileOk(f: File, minBytes: Long = 1000L): Boolean = f.exists() && f.length() >= minBytes
    private fun resolveModelFile(): File? = modelCandidates
        .map { File(modelDir, it) }
        .firstOrNull { isFileOk(it) }

    private fun hasModelFiles(): Boolean = resolveModelFile() != null && requiredFiles.all { isFileOk(File(modelDir, it), if (it.endsWith(".txt") || it.endsWith(".fst")) 10L else 1000L) }
    private fun hasRequiredFiles(): Boolean = hasEspeakData() && hasModelFiles()
        val modelOk = resolveModelFile() != null
        return hasEspeakData() && modelOk && baseOk
    }

    private fun refreshStatus(msg: String? = null) {
        val ok = requiredFiles.count { File(modelDir, it).exists() && it.length() > 0 }
        val model = resolveModelFile()?.name ?: "missing"
        val es = if (hasEspeakData()) "ok" else "missing"
        statusText.text = msg ?: "Model: $model | files: $ok/${requiredFiles.size} | espeak: $es | Engine: ${if (tts != null) "ready" else "not initialized"}\nDir: ${modelDir.absolutePath}"
    }

    private fun setBusy(busy: Boolean) {
        pickDirBtn.isEnabled = !busy
        initBtn.isEnabled = !busy
        synthBtn.isEnabled = !busy
        downloadBtn.text = if (downloadJob?.isActive == true) "Stop Download" else "Download Model & Voices"
        downloadBtn.isEnabled = true
    }

    private fun toggleDownload() {
        if (downloadJob?.isActive == true) {
            downloadJob?.cancel()
            refreshStatus("Download dibatalkan.")
            setBusy(false)
            return
        }
        downloadJob = lifecycleScope.launch {
            try {
                setBusy(true)
                downloadBtn.text = "Stop Download"
                modelDir.mkdirs()
                ensureEspeakData()
                val downloadList = listOf("model.onnx") + requiredFiles
                for ((i, name) in downloadList.withIndex()) {
                    val dest = File(modelDir, name)
                    if (dest.exists() && dest.length() > (if (name.endsWith(".txt") || name.endsWith(".fst")) 10L else 1000L)) continue
                    downloadFile("$baseUrl/$name", dest, name, i + 1, downloadList.size)
                }
                refreshStatus("Download selesai. Initializing engine...")
                initEngine()
            } catch (e: Exception) {
                refreshStatus("Download/Init error: ${e.message ?: e.toString()}")
            } finally {
                downloadJob = null
                downloadBtn.text = "Download Model & Voices"
                progressBar.isIndeterminate = false
                setBusy(false)
            }
        }
    }

    private suspend fun ensureEspeakData() {
        if (hasEspeakData()) return
        val tarFile = File(cacheDir, "espeak-ng-data.tar.bz2")
        downloadFile(espeakUrl, tarFile, "espeak-ng-data.tar.bz2", 0, 0)
        withContext(Dispatchers.IO) {
            withContext(Dispatchers.Main) { progressBar.isIndeterminate = true; statusText.text = "Extracting espeak-ng-data..." }
            extractTarBz2(tarFile, filesDir)
            tarFile.delete()
        }
        if (!hasEspeakData()) throw RuntimeException("espeak-ng-data extract gagal/incomplete")
    }

    private fun extractTarBz2(tarBz2: File, outDir: File) {
        BufferedInputStream(FileInputStream(tarBz2)).use { bi ->
            BZip2CompressorInputStream(bi).use { bzi ->
                TarArchiveInputStream(bzi).use { tar ->
                    var entry = tar.nextEntry
                    val outCanonical = outDir.canonicalFile
                    while (entry != null) {
                        val outFile = File(outDir, entry.name)
                        val canon = outFile.canonicalFile
                        if (!canon.path.startsWith(outCanonical.path + File.separator)) throw RuntimeException("Bad tar entry: ${entry.name}")
                        if (entry.isDirectory) {
                            canon.mkdirs()
                        } else {
                            canon.parentFile?.mkdirs()
                            FileOutputStream(canon).use { os -> tar.copyTo(os) }
                        }
                        entry = tar.nextEntry
                    }
                }
            }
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
                    if (read % (256 * 1024) == 0L || n < buf.size) {
                        val pct = if (len > 0) ((read * 100) / len).toInt() else -1
                        withContext(Dispatchers.Main) {
                            progressBar.isIndeterminate = len <= 0
                            if (pct >= 0) progressBar.progress = pct
                            val prefix = if (idx > 0) "$idx/$total: " else ""
                            statusText.text = "Downloading $prefix$label ${if (pct>=0) "$pct%" else "${read/1024/1024}MB"}"
                        }
                    }
                }
                out.flush()
            }}
        }
        if (dest.exists()) dest.delete()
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
                refreshStatus("Import error: ${e.message ?: e.toString()}")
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
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
    }

    private suspend fun initEngine() = withContext(Dispatchers.Default) {
        if (!hasEspeakData()) {
            withContext(Dispatchers.Main) { refreshStatus("espeak-ng-data belum ada. Klik Download (akan ikut diunduh).") }
            return@withContext
        }
        val modelFileObj = resolveModelFile()
        if (modelFileObj == null || !hasModelFiles()) {
            withContext(Dispatchers.Main) { refreshStatus("File model belum lengkap. Download atau pilih folder model.") }
            return@withContext
        }
        withContext(Dispatchers.Main) { progressBar.isIndeterminate = true; refreshStatus("Initializing engine... (pertama kali bisa lama, model fp32 besar)") }
        try {
            val old = tts; tts = null; old?.release()

            val modelFile = modelFileObj.absolutePath
            val voicesFile = File(modelDir, "voices.bin").absolutePath
            val tokensFile = File(modelDir, "tokens.txt").absolutePath
            val lexicon = listOf("lexicon-us-en.txt","lexicon-gb-en.txt","lexicon-zh.txt")
                .map { File(modelDir, it) }.filter { it.exists() }.joinToString(",") { it.absolutePath }
            val ruleFsts = listOf("date-zh.fst","number-zh.fst","phone-zh.fst")
                .map { File(modelDir, it) }.filter { it.exists() }.joinToString(",") { it.absolutePath }
            val dataDirPath = espeakDir.absolutePath
            val langValue = langInput.text.toString().trim().ifBlank { "en-us" }.split(",")[0].trim().ifBlank { "en-us" }

            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = modelFile,
                        voices = voicesFile,
                        tokens = tokensFile,
                        dataDir = dataDirPath,
                        lexicon = lexicon,
                        lang = langValue
                    ),
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                ),
                ruleFsts = ruleFsts
            )
            val newTts = OfflineTts(config = config)
            tts = newTts
            withContext(Dispatchers.Main) {
                val n = newTts.numSpeakers()
                val labels = (0 until n).map { i -> if (i < voiceNames.size) "${voiceNames[i]} ($i)" else "Speaker $i" }
                if (labels.isNotEmpty()) {
                    voiceSpinner.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels)
                    val defaultIdx = voiceNames.indexOf("af_heart").let { if (it in 0 until n) it else 0 }
                    voiceSpinner.setSelection(defaultIdx)
                }
                refreshStatus("Engine ready. Model: ${modelFileObj.name} | Speakers: $n | SR: ${newTts.sampleRate()}")
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.Main) { refreshStatus("Init error: ${e.message ?: e.toString()}") }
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
                    writeWav(f, audio.samples, audio.sampleRate); f
                }
                val saved = withContext(Dispatchers.IO) { saveToDownloads(wav) }
                outputText.text = "Output: $saved"
                refreshStatus("Done. Saved to Downloads/Kokoros")
                play(wav)
            } catch (e: Throwable) {
                refreshStatus("TTS error: ${e.message ?: e.toString()}")
            } finally { setBusy(false); progressBar.isIndeterminate = false }
        }
    }

    private fun writeWav(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            val dataSize = samples.size * 2
            out.write("RIFF".toByteArray()); out.write(le32(36 + dataSize)); out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray()); out.write(le32(16)); out.write(le16(1)); out.write(le16(1))
            out.write(le32(sampleRate)); out.write(le32(sampleRate * 2)); out.write(le16(2)); out.write(le16(16))
            out.write("data".toByteArray()); out.write(le32(dataSize))
            for (s in samples) { val v = (s.coerceIn(-1f, 1f) * 32767f).toInt(); out.write(v and 0xff); out.write((v shr 8) and 0xff) }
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
