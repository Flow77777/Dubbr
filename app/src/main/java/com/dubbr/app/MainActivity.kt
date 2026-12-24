package com.dubbr.app

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import android.util.TypedValue
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.dubbr.app.data.Project
import com.dubbr.app.data.ProjectStore
import com.dubbr.app.data.SettingsStore
import com.dubbr.app.databinding.ActivityMainBinding
import com.dubbr.app.pipeline.DubbingPipeline
import com.dubbr.app.pipeline.ModelManager
import com.dubbr.app.pipeline.PreflightException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Dubbr v2.0.0 — aplicativo de dublagem 100% local para Português do Brasil.
 * Somente arquivo de vídeo; nenhuma API, endpoint ou chave.
 * Essência do autodub.crx adaptada para vídeos arbitrários do aparelho.
 */
class MainActivity : AppCompatActivity() {
    private val MAX_LOG_LINES = 60
    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: SettingsStore
    private lateinit var projectStore: ProjectStore

    private var videoUri: Uri? = null
    private var videoTitle = ""
    private var resultMp4: File? = null
    private var resultSrt: File? = null
    private var selectedProjectName: String? = null
    private var busy = false

    private val pickVideo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            videoUri = uri
            videoTitle = displayName(uri)
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Throwable) {
                // Alguns provedores não concedem permissão persistente.
            }
            binding.videoName.text = "Vídeo: $videoTitle"
            binding.lblStatus.text = "Vídeo pronto para dublar."
            updateDubEnabled()
        }
    }

    private val pickImport = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val json = contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(StandardCharsets.UTF_8)
                    } ?: error("Não foi possível ler o arquivo.")
                    val count = projectStore.importAll(json)
                    withContext(Dispatchers.Main) {
                        refreshProjectsUi()
                        refreshPreviousSpinner()
                        toast("$count projeto(s) importado(s).")
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) { toast("Falha ao importar: ${t.message}") }
                }
            }
        }
    }

    private val createExport = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(uri)?.use {
                        it.write(projectStore.exportAll().toByteArray(StandardCharsets.UTF_8))
                    }
                    withContext(Dispatchers.Main) { toast("Backup exportado.") }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) { toast("Falha ao exportar: ${t.message}") }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = SettingsStore(this)
        projectStore = ProjectStore(this)
        loadSettingsUi()
        refreshProjectsUi()
        refreshPreviousSpinner()

        installNavListener()

        binding.btnChoose.setOnClickListener { pickVideo.launch("video/*") }
        binding.chkContinuation.setOnCheckedChangeListener { _, checked ->
            val v = if (checked) View.VISIBLE else View.GONE
            binding.lblPrevious.visibility = v
            binding.spinnerPrevious.visibility = v
            if (checked) {
                refreshPreviousSpinner()
                selectedProjectName?.let { selectPrevious(it) }
            }
        }
        binding.btnDub.setOnClickListener { startDub() }
        binding.btnOpen.setOnClickListener { resultMp4?.let { openFile(it, "video/mp4", "Abrir vídeo dublado") } }
        binding.btnOpenSrt.setOnClickListener { resultSrt?.let { openFile(it, "text/plain", "Abrir legendas") } }
        binding.btnShare.setOnClickListener { resultMp4?.let { shareFile(it) } }

        // Projetos
        binding.btnNewProject.setOnClickListener { promptNewProject() }
        binding.btnExportProjects.setOnClickListener {
            createExport.launch("dubbr-projetos-${System.currentTimeMillis()}.json")
        }
        binding.btnImportProjects.setOnClickListener { pickImport.launch("application/json") }
        binding.btnBackProjects.setOnClickListener { refreshProjectsUi() }
        binding.btnContinueProject.setOnClickListener {
            val name = selectedProjectName ?: return@setOnClickListener
            binding.editProject.setText(name)
            binding.chkContinuation.isChecked = true
            showTab(0)
            refreshPreviousSpinner()
            selectPrevious(name)
            toast("Vozes de '$name' serão reutilizadas.")
        }
        binding.btnDeleteProject.setOnClickListener {
            val name = selectedProjectName ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("Excluir projeto?")
                .setMessage("'$name' e suas vozes permanentes serão removidos deste aparelho.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Excluir") { _, _ ->
                    projectStore.delete(name)
                    selectedProjectName = null
                    refreshProjectsUi()
                    refreshPreviousSpinner()
                    toast("Projeto excluído.")
                }
                .show()
        }

        // Ajustes
        binding.btnSaveSettings.setOnClickListener { saveSettingsUi() }
        binding.btnResetSettings.setOnClickListener {
            settings.speechRate = 1.5f
            settings.dubVolume = 100
            settings.originalAudio = "duck"
            settings.duckLevel = 25
            settings.subtitleMode = "bilingual"
            settings.subtitleSize = 100
            settings.transcript = true
            settings.defaultGender = "F"
            settings.sourceLanguage = ""
            loadSettingsUi()
            toast("Padrões do AutoDub restaurados.")
        }
        setupSeekbarLabels()

        // Vídeo compartilhado com o app (Share -> vídeo).
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            videoUri = intent.data
            videoTitle = displayName(videoUri!!)
            binding.videoName.text = "Vídeo: $videoTitle"
            updateDubEnabled()
        }
    }

    private fun installNavListener() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_dub -> showTab(0)
                R.id.nav_projects -> { showTab(1); refreshProjectsUi() }
                R.id.nav_settings -> { showTab(2); loadSettingsUi() }
                else -> return@setOnItemSelectedListener false
            }
            true
        }
    }

    private fun showTab(index: Int) {
        binding.tabDub.visibility = if (index == 0) View.VISIBLE else View.GONE
        binding.tabProjects.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.tabSettings.visibility = if (index == 2) View.VISIBLE else View.GONE
        binding.bottomNav.setOnItemSelectedListener(null)
        binding.bottomNav.selectedItemId = when (index) {
            1 -> R.id.nav_projects
            2 -> R.id.nav_settings
            else -> R.id.nav_dub
        }
        installNavListener()
    }

    private fun updateDubEnabled() {
        binding.btnDub.isEnabled = videoUri != null && !busy
    }

    private fun displayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else uri.lastPathSegment }
                ?: uri.lastPathSegment ?: "vídeo"
        } catch (t: Throwable) {
            uri.lastPathSegment ?: "vídeo"
        }
    }

    private fun selectPrevious(name: String) {
        val pos = (binding.spinnerPrevious.adapter as? ArrayAdapter<String>)?.getPosition(name) ?: -1
        if (pos >= 0) binding.spinnerPrevious.setSelection(pos)
    }

    private fun refreshPreviousSpinner() {
        val names = projectStore.listProjects().map { it.name }
        binding.spinnerPrevious.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    }

    private fun setupSeekbarLabels() {
        val rateListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                val rate = (80 + p) / 100.0f
                binding.lblRateValue.text = String.format(java.util.Locale.PT, "%.2fx", rate) +
                    if (kotlin.math.abs(rate - 1.5f) < 0.01f) " (mantém o ritmo do vídeo)" else ""
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
        binding.seekRate.setOnSeekBarChangeListener(rateListener)
        binding.seekDubVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                binding.lblDubVolumeValue.text = "$p%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        binding.seekDuck.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                binding.lblDuckValue.text = "$p%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        binding.seekSubSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                binding.lblSubSizeValue.text = "${p + 60}%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun promptNewProject() {
        val input = EditText(this).apply { hint = "Nome do projeto" }
        AlertDialog.Builder(this)
            .setTitle("Novo projeto")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Criar") { _, _ ->
                val name = ProjectStore.sanitize(input.text?.toString().orEmpty())
                projectStore.create(name)
                refreshProjectsUi()
                refreshPreviousSpinner()
                toast("Projeto '$name' criado.")
            }
            .show()
    }

    private fun refreshProjectsUi() {
        val projects = projectStore.listProjects()
        binding.projectsSummary.text =
            "${projects.size} projeto(s) · cada projeto mantém as vozes fixas dos seus personagens."
        binding.projectsListHeader.visibility = View.VISIBLE
        binding.projectsScroll.visibility = View.VISIBLE
        binding.projectDetail.visibility = View.GONE
        binding.projectsList.removeAllViews()

        if (projects.isEmpty()) {
            binding.projectsList.addView(TextView(this).apply {
                text = "Nenhum projeto ainda. Dublique um vídeo ou toque em 'Novo projeto'."
                textSize = 14f
                setPadding(0, 24, 0, 24)
            })
            return
        }
        for (p in projects) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 14, 16, 14)
                setBackgroundColor(android.graphics.Color.parseColor("#1F7C4DFF"))
            }
            val title = TextView(this).apply {
                text = p.name
                textSize = 16f
                setTextColor(themeColor(android.R.attr.colorPrimary))
                setPadding(0, 0, 0, 4)
            }
            val info = TextView(this).apply {
                text = "${p.videos.size} vídeo(s) · ${p.characters.size} personagem/voz(es) · 100% offline"
                textSize = 12f
                setTextColor(themeColor(android.R.attr.textColorSecondary))
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 8, 0, 0)
            }
            val btnOpen = android.widget.Button(this).apply {
                text = "Abrir"
                setOnClickListener { showProjectDetail(p.name) }
            }
            val btnCont = android.widget.Button(this).apply {
                text = "Continuar"
                setOnClickListener {
                    binding.editProject.setText(p.name)
                    binding.chkContinuation.isChecked = true
                    showTab(0)
                    refreshPreviousSpinner()
                    selectPrevious(p.name)
                    toast("Continuando '${p.name}' com as mesmas vozes.")
                }
            }
            row.addView(btnOpen)
            row.addView(btnCont)
            card.addView(title)
            card.addView(info)
            card.addView(row)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
            binding.projectsList.addView(card, lp)
        }
    }

    private fun showProjectDetail(name: String) {
        val p: Project = projectStore.load(name) ?: run { refreshProjectsUi(); return }
        selectedProjectName = p.name
        binding.projectsListHeader.visibility = View.GONE
        binding.projectsScroll.visibility = View.GONE
        binding.projectDetail.visibility = View.VISIBLE
        binding.detailTitle.text = p.name
        val voices = if (p.characters.isEmpty()) "Nenhum personagem criado ainda."
                     else p.characters.joinToString("\n") { c ->
                         "• ${c.name} — voz travada · Offline (sid ${c.sid})"
                     }
        binding.detailVoices.text = "Personagens e vozes permanentes:\n$voices"
        val vids = if (p.videos.isEmpty()) "Nenhum vídeo dublado ainda."
                   else p.videos.joinToString("\n") { v ->
                       "• ${v.title} (${v.sourceLanguage}, ${v.lines} falas, ${v.characters} personagens)"
                   }
        binding.detailVideos.text = "Vídeos dublados:\n$vids"
    }

    private fun startDub() {
        val uri = videoUri ?: run { toast(R.string.status_no_video); return }
        if (busy) return
        val continuation = binding.chkContinuation.isChecked
        val inheritedName = binding.spinnerPrevious.selectedItem as? String
        val projectName = ProjectStore.sanitize(
            if (continuation && !inheritedName.isNullOrBlank()) inheritedName
            else binding.editProject.text?.toString().orEmpty().ifBlank { videoTitle.ifBlank { "Meu Projeto" } }
        )
        if (continuation && (projectStore.load(projectName)?.characters?.isEmpty() != false)) {
            toast("Projeto anterior sem vozes salvas. Dublique primeiro para criar as vozes.")
            return
        }
        binding.editProject.setText(projectName)
        busy = true
        binding.btnDub.isEnabled = false
        binding.progress.progress = 0
        binding.log.text = ""
        binding.lblStatus.text = "Preparando dublagem local..."

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                log("Verificando modelos locais (1ª vez pode demorar)...")
                ModelManager.ensureModels(this@MainActivity) { p, msg ->
                    runOnUiThread {
                        binding.progress.progress = p.coerceAtMost(40)
                        if (!msg.isNullOrBlank() && !msg.contains('%')) {
                            binding.lblStatus.text = msg
                            log(msg)
                        }
                    }
                }
                log("Dublando em português (100% no aparelho, sem API)...")
                val res = DubbingPipeline.run(
                    context = this@MainActivity,
                    videoUri = uri,
                    seriesName = projectName,
                    onProgress = { p, msg ->
                        runOnUiThread {
                            binding.progress.progress = 40 + (p * 0.6).toInt()
                            if (!msg.isNullOrBlank()) {
                                binding.lblStatus.text = msg
                                if (isMilestone(msg)) log(msg)
                            }
                        }
                    },
                    options = DubbingPipeline.DubbingOptions(
                        continuation = continuation,
                        title = videoTitle,
                        settings = settings.snapshot(),
                    ),
                )
                resultMp4 = res.outputFile
                resultSrt = res.srtFile
                withContext(Dispatchers.Main) {
                    binding.progress.progress = 100
                    binding.lblStatus.text = "Concluído: ${res.outputFile.name}"
                    binding.btnOpen.isEnabled = true
                    binding.btnShare.isEnabled = true
                    binding.btnOpenSrt.isEnabled = res.srtFile.exists() && res.srtFile.length() > 0
                    log("Vídeo dublado: ${res.outputFile.name}")
                    if (settings.transcript) showTranscript(res.transcript)
                    refreshProjectsUi()
                    refreshPreviousSpinner()
                    toast("Dublagem concluída!")
                }
            } catch (t: PreflightException) {
                val msg = t.message ?: "Não foi possível iniciar a dublagem."
                withContext(Dispatchers.Main) {
                    binding.lblStatus.text = msg
                    log("BLOQUEADO: $msg")
                    toast(msg)
                }
            } catch (t: Throwable) {
                val isOom = t is OutOfMemoryError ||
                    t.message?.contains("OutOfMemory", ignoreCase = true) == true
                val friendly = if (isOom) "Memória insuficiente para este vídeo. Tente um vídeo mais curto."
                               else "Falha: ${t.message ?: "erro desconhecido"}"
                withContext(Dispatchers.Main) {
                    binding.lblStatus.text = friendly
                    log("ERRO: $friendly")
                    toast(friendly)
                }
            } finally {
                withContext(Dispatchers.Main) {
                    busy = false
                    updateDubEnabled()
                    binding.progress.progress = 0
                }
            }
        }
    }

    private fun showTranscript(lines: List<DubbingPipeline.DubbedLine>) {
        binding.transcriptTitle.visibility = View.VISIBLE
        binding.scrollTranscript.visibility = View.VISIBLE
        binding.transcriptText.text = if (lines.isEmpty()) "Nenhuma fala reconhecida."
        else lines.joinToString("\n\n") { "${it.speaker}: ${it.translated}" }
    }

    private fun loadSettingsUi() {
        binding.seekRate.progress = ((settings.speechRate * 100).toInt() - 80).coerceIn(0, 120)
        binding.seekDubVolume.progress = settings.dubVolume
        binding.spinnerOriginalAudio.setSelection(
            when (settings.originalAudio) { "keep" -> 1; "silence" -> 2; else -> 0 }
        )
        binding.seekDuck.progress = settings.duckLevel
        binding.spinnerSubtitles.setSelection(
            when (settings.subtitleMode) { "translated" -> 1; "hidden" -> 2; else -> 0 }
        )
        binding.seekSubSize.progress = (settings.subtitleSize - 60).coerceIn(0, 100)
        binding.chkTranscript.isChecked = settings.transcript
        binding.spinnerGender.setSelection(if (settings.defaultGender == "M") 1 else 0)
        binding.editSourceLang.setText(settings.sourceLanguage)
        setupSeekbarLabels()
        binding.lblDubVolumeValue.text = "${settings.dubVolume}%"
        binding.lblDuckValue.text = "${settings.duckLevel}%"
        binding.lblSubSizeValue.text = "${settings.subtitleSize}%"
        binding.aboutVersion.text =
            "Dubbr v${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE}) · " +
                "100% offline, sem API e sem chave · essência adaptada de autodub.crx"
    }

    private fun saveSettingsUi() {
        settings.speechRate = (80 + binding.seekRate.progress) / 100.0f
        settings.dubVolume = binding.seekDubVolume.progress
        settings.originalAudio = when (binding.spinnerOriginalAudio.selectedItemPosition) {
            1 -> "keep"
            2 -> "silence"
            else -> "duck"
        }
        settings.duckLevel = binding.seekDuck.progress
        settings.subtitleMode = when (binding.spinnerSubtitles.selectedItemPosition) {
            1 -> "translated"
            2 -> "hidden"
            else -> "bilingual"
        }
        settings.subtitleSize = 60 + binding.seekSubSize.progress
        settings.transcript = binding.chkTranscript.isChecked
        settings.defaultGender = if (binding.spinnerGender.selectedItemPosition == 1) "M" else "F"
        settings.sourceLanguage = binding.editSourceLang.text?.toString().orEmpty()
        binding.settingsStatus.text = "Ajustes salvos neste aparelho."
        toast("Ajustes salvos.")
    }

    private fun uriFor(file: File): Uri =
        androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)

    private fun openFile(file: File, mime: String, title: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uriFor(file), mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, title))
    }

    private fun shareFile(file: File) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uriFor(file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Compartilhar vídeo dublado"))
    }

    private fun isMilestone(msg: String): Boolean = !msg.contains('%')

    private fun log(msg: String) {
        runOnUiThread {
            val lines = binding.log.text.toString().lines().filter { it.isNotBlank() }
            val kept = (if (lines.size >= MAX_LOG_LINES) lines.takeLast(MAX_LOG_LINES - 1) else lines).toMutableList()
            kept.add(msg)
            binding.log.text = kept.joinToString("\n")
            binding.scrollLog.post { binding.scrollLog.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun themeColor(attr: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return tv.data
    }

    private fun toast(msg: Any) {
        when (msg) {
            is Int -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(this, msg.toString(), Toast.LENGTH_LONG).show()
        }
    }
}
