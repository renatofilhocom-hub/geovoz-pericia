package com.geovoz.pericia

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Xml
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.io.File
import java.io.OutputStreamWriter
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : Activity() {
    private lateinit var db: PericiaDbHelper
    private lateinit var fused: FusedLocationProviderClient
    private lateinit var status: TextView
    private lateinit var captureButton: Button
    private lateinit var recordButton: Button
    private lateinit var playButton: Button
    private lateinit var saveButton: Button
    private var location: Location? = null
    private var pending: CancellationTokenSource? = null
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var draft: File? = null
    private var player: MediaPlayer? = null
    private var exporting = false
    private var stopped = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        db = PericiaDbHelper(this)
        fused = LocationServices.getFusedLocationProviderClient(this)
        status = findViewById(R.id.status)
        captureButton = findViewById(R.id.capture)
        recordButton = findViewById(R.id.record)
        playButton = findViewById(R.id.playDraft)
        saveButton = findViewById(R.id.save)
        @Suppress("DEPRECATION")
        location = savedInstanceState?.getParcelable("location")
        draft = savedInstanceState?.getString("draft")?.let { File(audioDir(), it) }?.takeIf { it.isFile }
        captureButton.setOnClickListener { capture() }
        recordButton.setOnClickListener {
            if (recorder != null) stopRecording() else if (draft != null) {
                android.app.AlertDialog.Builder(this).setMessage("Substituir a nota de áudio ainda não salva?")
                    .setNegativeButton("Cancelar", null).setPositiveButton("Substituir") { _, _ -> requestAudio() }.show()
            } else requestAudio()
        }
        playButton.setOnClickListener { draft?.let { play(it) } }
        saveButton.setOnClickListener { savePoint() }
        findViewById<Button>(R.id.exportKml).setOnClickListener { export("kml") }
        findViewById<Button>(R.id.exportCsv).setOnClickListener { export("csv") }
        findViewById<Button>(R.id.exportZip).setOnClickListener { export("zip") }
        showLocation(); controls(); refreshHistory()
    }

    override fun onStart() { super.onStart(); stopped = false }
    private fun allowed(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun notifyUser(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun input(id: Int) = findViewById<EditText>(id).text.toString().trim()
    private fun audioDir() = File(filesDir, "audio").apply { mkdirs() }
    private fun iso(t: Long) = Instant.ofEpochMilli(t).toString()
    private fun fmt(n: Double) = String.format(Locale.US, "%.8f", n)
    private fun mock(l: Location): Boolean = if (Build.VERSION.SDK_INT >= 31) l.isMock else {
        @Suppress("DEPRECATION")
        l.isFromMockProvider
    }
    private fun showLocation() {
        val l = location
        status.text = if (l == null) "Nenhuma coordenada capturada." else
            "Latitude: ${fmt(l.latitude)}\nLongitude: ${fmt(l.longitude)}\n" +
            "Precisão horizontal estimada: ${if (l.hasAccuracy()) "${l.accuracy} m" else "indisponível"}\n" +
            "Altitude elipsoidal WGS 84: ${if (l.hasAltitude()) "${l.altitude} m" else "indisponível"}\n" +
            "Data UTC: ${iso(l.time)}\nOrigem: ${l.provider ?: "fused"}" +
            if (mock(l)) "\nATENÇÃO: localização simulada" else ""
    }
    private fun controls() {
        captureButton.isEnabled = pending == null && recorder == null
        recordButton.text = if (recorder == null) "Gravar nota de áudio" else "Parar gravação"
        playButton.isEnabled = draft != null && recorder == null
        saveButton.isEnabled = location != null && pending == null && recorder == null
    }
    private fun capture() {
        if (!allowed(Manifest.permission.ACCESS_FINE_LOCATION)) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 10)
        } else captureNow()
    }
    @Suppress("MissingPermission")
    private fun captureNow() {
        if (!allowed(Manifest.permission.ACCESS_FINE_LOCATION)) { notifyUser("Autorize a localização precisa."); return }
        pending?.cancel()
        location = null
        val token = CancellationTokenSource()
        pending = token
        status.text = "Obtendo localização atual…"
        controls()
        val request = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_HIGH_ACCURACY).setMaxUpdateAgeMillis(0L)
            .setDurationMillis(30000L).build()
        try {
            fused.getCurrentLocation(request, token.token).addOnCompleteListener { task ->
                if (pending !== token || stopped || isDestroyed) return@addOnCompleteListener
                pending = null
                location = if (task.isSuccessful) task.result else null
                if (location == null) notifyUser("Sem localização. Ative o GPS e tente em céu aberto.")
                showLocation(); controls()
            }
        } catch (e: Exception) { pending = null; showLocation(); controls(); notifyUser("Erro de localização: ${e.message}") }
    }
    private fun requestAudio() {
        if (!allowed(Manifest.permission.RECORD_AUDIO)) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 11)
        else startRecording()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            10 -> if (allowed(Manifest.permission.ACCESS_FINE_LOCATION)) captureNow() else notifyUser("Localização precisa não autorizada. Ajuste nas permissões do aplicativo.")
            11 -> if (allowed(Manifest.permission.RECORD_AUDIO)) startRecording() else notifyUser("Microfone não autorizado.")
        }
    }
    @Suppress("DEPRECATION")
    private fun startRecording() {
        if (recorder != null) return
        releasePlayer()
        val file = File(audioDir(), "${UUID.randomUUID()}.m4a")
        var r: MediaRecorder? = null
        try {
            val m = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            r = m
            m.setAudioSource(MediaRecorder.AudioSource.MIC)
            m.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            m.setOutputFile(file.absolutePath)
            m.prepare(); m.start()
            recorder = m; recordingFile = file
            controls(); notifyUser("Gravação iniciada.")
        } catch (e: Exception) { runCatching { r?.release() }; file.delete(); notifyUser("Erro ao gravar: ${e.message}") }
    }
    private fun stopRecording() {
        val r = recorder ?: return
        val file = recordingFile
        recorder = null; recordingFile = null
        val ok = runCatching { r.stop() }.isSuccess
        runCatching { r.release() }
        if (ok && file != null && file.length() > 0) {
            draft?.delete(); draft = file; notifyUser("Áudio pronto. Salve o ponto para vinculá-lo.")
        } else { file?.delete(); notifyUser("Áudio não concluído. Grave novamente.") }
        controls()
    }
    private fun releasePlayer() { runCatching { player?.release() }; player = null }
    private fun play(file: File) {
        if (recorder != null) return
        releasePlayer()
        try {
            val p = MediaPlayer(); player = p
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { releasePlayer() }
            p.prepare(); p.start()
        } catch (e: Exception) { releasePlayer(); notifyUser("Não foi possível reproduzir o áudio.") }
    }
    private fun savePoint() {
        val l = location ?: return
        if (recorder != null) return
        val age = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L
        if (age > 120000L) {
            android.app.AlertDialog.Builder(this).setMessage("Coordenada capturada há mais de dois minutos. Salvar mesmo assim com o horário original?")
                .setNegativeButton("Capturar novamente") { _, _ -> capture() }
                .setPositiveButton("Salvar") { _, _ -> persist(l) }.show()
        } else persist(l)
    }
    private fun persist(l: Location) {
        try {
            db.inserir(Ponto(trabalho = input(R.id.caseName), nome = input(R.id.pointName).ifBlank { "Ponto ${iso(l.time)}" },
                nota = input(R.id.note), latitude = l.latitude, longitude = l.longitude,
                altitude = if (l.hasAltitude()) l.altitude else null, precisao = if (l.hasAccuracy()) l.accuracy else null,
                dataUtc = l.time, salvoUtc = System.currentTimeMillis(), audio = draft?.name,
                origem = l.provider ?: "fused", simulada = mock(l)))
            draft = null; location = null; releasePlayer()
            findViewById<EditText>(R.id.pointName).text.clear(); findViewById<EditText>(R.id.note).text.clear()
            showLocation(); controls(); refreshHistory(); notifyUser("Ponto salvo.")
        } catch (e: Exception) { notifyUser("Não foi possível salvar: ${e.message}") }
    }
    private fun refreshHistory() {
        val pontos = db.listar()
        findViewById<TextView>(R.id.count).text = "${pontos.size} ponto(s) salvo(s)"
        val history = findViewById<LinearLayout>(R.id.history)
        history.removeAllViews()
        pontos.asReversed().take(100).forEach { p ->
            history.addView(TextView(this).apply {
                text = "#${p.id} · ${p.nome}\n${p.trabalho}\n${fmt(p.latitude)}, ${fmt(p.longitude)}\n${iso(p.dataUtc)}\n${p.nota}"
                setPadding(12, 18, 12, 8); setTextIsSelectable(true)
            })
            p.audio?.let { name -> history.addView(Button(this).apply { text = "Ouvir áudio #${p.id}"; setOnClickListener { play(File(audioDir(), name)) } }) }
        }
    }
    private fun csvCell(s: String): String {
        // Neutraliza fórmulas em campos de texto abertos em planilhas.
        val safe = if (s.trimStart().firstOrNull() in listOf('=', '+', '-', '@', '\t', '\r')) "'" + s else s
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }
    private fun writeCsv(file: File, points: List<Ponto>) {
        file.outputStream().bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("\uFEFFid,trabalho,nome,nota,latitude,longitude,altitude_elipsoidal_m,precisao_horizontal_m,captura_utc,salvo_utc,origem,simulada,audio\r\n")
            points.forEach { p ->
                w.write(listOf(p.id.toString(), csvCell(p.trabalho), csvCell(p.nome), csvCell(p.nota), fmt(p.latitude), fmt(p.longitude),
                    p.altitude?.toString().orEmpty(), p.precisao?.toString().orEmpty(), iso(p.dataUtc), iso(p.salvoUtc),
                    csvCell(p.origem), p.simulada.toString(), csvCell(p.audio?.let { "audio/$it" }.orEmpty())).joinToString(",") + "\r\n")
            }
        }
    }
    private fun writeKml(file: File, points: List<Ponto>) {
        file.outputStream().use { stream ->
            val x = Xml.newSerializer(); x.setOutput(OutputStreamWriter(stream, Charsets.UTF_8)); x.startDocument("UTF-8", true)
            fun tag(n: String, v: String) { x.startTag(null,n); x.text(v); x.endTag(null,n) }
            x.startTag(null,"kml"); x.attribute(null,"xmlns","http://www.opengis.net/kml/2.2")
            x.startTag(null,"Document"); tag("name","GeoVoz Perícia")
            points.forEach { p ->
                x.startTag(null,"Placemark"); tag("name",p.nome)
                tag("description", "Trabalho: ${p.trabalho}\n${p.nota}\nPrecisão estimada: ${p.precisao ?: "indisponível"} m\nAltitude elipsoidal: ${p.altitude ?: "indisponível"} m\nÁudio: ${p.audio?.let { "audio/$it" } ?: "sem áudio"}\nOrigem: ${p.origem}\nSimulada: ${p.simulada}")
                x.startTag(null,"TimeStamp"); tag("when",iso(p.dataUtc)); x.endTag(null,"TimeStamp")
                x.startTag(null,"Point"); tag("altitudeMode","clampToGround"); tag("coordinates","${fmt(p.longitude)},${fmt(p.latitude)}"); x.endTag(null,"Point")
                x.endTag(null,"Placemark")
            }
            x.endTag(null,"Document"); x.endTag(null,"kml"); x.endDocument(); x.flush()
        }
    }
    private fun export(kind: String) {
        if (exporting || recorder != null) { notifyUser("Finalize a gravação ou exportação primeiro."); return }
        val points = db.listar()
        if (points.isEmpty()) { notifyUser("Nenhum ponto salvo."); return }
        exporting = true
        Thread {
            val dir = File(cacheDir, "exports/${UUID.randomUUID()}").apply { mkdirs() }
            val result = runCatching {
                val base = "GeoVoz_Pericia"
                val file = File(dir,"$base.$kind")
                when (kind) {
                    "kml" -> writeKml(file,points)
                    "csv" -> writeCsv(file,points)
                    "zip" -> {
                        val kml = File(dir,"$base.kml"); val csv = File(dir,"$base.csv")
                        writeKml(kml,points); writeCsv(csv,points)
                        ZipOutputStream(file.outputStream().buffered()).use { zip ->
                            fun add(f: File, name: String) {
                                require(f.isFile) { "Arquivo ausente: $name" }
                                zip.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                            }
                            add(kml,kml.name); add(csv,csv.name)
                            points.mapNotNull { it.audio }.distinct().forEach { add(File(audioDir(),it),"audio/$it") }
                        }
                    }
                    else -> error("Formato desconhecido")
                }
                file
            }
            runOnUiThread {
                exporting = false
                if (!isDestroyed && !stopped) result.onSuccess { f ->
                    runCatching { share(f,kind) }.onFailure { notifyUser("Erro ao compartilhar: ${it.message}") }
                }.onFailure { notifyUser("Erro na exportação: ${it.message}") }
            }
        }.start()
    }
    private fun share(file: File, kind: String) {
        val uri = FileProvider.getUriForFile(this,"$packageName.fileprovider",file)
        val mime = when(kind) { "kml" -> "application/vnd.google-earth.kml+xml"; "csv" -> "text/csv"; else -> "application/zip" }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime; putExtra(Intent.EXTRA_STREAM,uri); clipData = ClipData.newRawUri(file.name,uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent,"Compartilhar arquivo"))
    }
    override fun onSaveInstanceState(outState: Bundle) {
        if (recorder != null) stopRecording()
        outState.putParcelable("location", location); outState.putString("draft",draft?.name)
        super.onSaveInstanceState(outState)
    }
    override fun onStop() {
        stopped = true; pending?.cancel(); pending = null
        if (recorder != null) stopRecording()
        releasePlayer(); showLocation(); controls(); super.onStop()
    }
    override fun onDestroy() { pending?.cancel(); releasePlayer(); db.close(); super.onDestroy() }
}
