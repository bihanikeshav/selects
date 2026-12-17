package app.selects.mobile.ml

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.selects.mobile.LastCrash
import app.selects.mobile.ANALYSIS_WORK
import app.selects.mobile.Folders
import app.selects.mobile.MediaAccess
import app.selects.mobile.PhotoStore
import app.selects.mobile.SCAN_WORK
import app.selects.mobile.SMARTS_WORK
import app.selects.mobile.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ModelStatus {
    NOT_INSTALLED,
    QUEUED,
    DOWNLOADING,
    READY,
    UPDATE_AVAILABLE,
    FAILED,
}

data class ModelRow(
    val spec: ModelSpec,
    val installed: String?,
    val status: ModelStatus,
    val done: Long = 0,
    val total: Long = 0,
    val error: String? = null,
    val speed: SpeedResult? = null,
    val testing: Boolean = false,
)

/** A health line. [reenableNpu] = a model id whose NPU use was turned off after a crash. */
data class HealthRow(val label: String, val value: String, val ok: Boolean? = null, val reenableNpu: String? = null)

data class ModelsUi(
    val source: String = "",
    val lastChecked: Long = 0,
    val checking: Boolean = false,
    val message: String? = null,
    val rows: List<ModelRow> = emptyList(),
    val health: List<HealthRow> = emptyList(),
)

class ModelsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val store = ModelStore(application)
    private val work = WorkManager.getInstance(application)
    private val mutable = MutableStateFlow(ModelsUi(source = store.source, lastChecked = store.lastChecked))
    val state = mutable.asStateFlow()
    private var downloads: List<WorkInfo> = emptyList()
    private val testing = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            work.getWorkInfosByTagFlow(ModelDownloads.TAG).collect {
                downloads = it
                // A finished download changes the installed version: read again each time.
                rebuild()
            }
        }
        viewModelScope.launch {
            rebuild()
            health()
            if (store.stale()) check()
        }
    }

    private fun rebuild() {
        val catalog = store.catalog()
        val rows =
            catalog?.models.orEmpty().map { spec ->
                val installed = store.installedVersion(spec.id)
                val info =
                    downloads
                        .filter { "model:${spec.id}" in it.tags }
                        .maxByOrNull { if (it.state.isFinished) 0 else 1 }
                val running = info != null && !info.state.isFinished
                val status =
                    when {
                        info?.state == WorkInfo.State.RUNNING -> ModelStatus.DOWNLOADING
                        running -> ModelStatus.QUEUED
                        installed == spec.version && store.installed(spec) != null -> ModelStatus.READY
                        info?.state == WorkInfo.State.FAILED -> ModelStatus.FAILED
                        installed != null -> ModelStatus.UPDATE_AVAILABLE
                        else -> ModelStatus.NOT_INSTALLED
                    }
                ModelRow(
                    spec,
                    installed,
                    status,
                    info?.progress?.getLong("done", 0) ?: 0,
                    info?.progress?.getLong("total", spec.bytes) ?: spec.bytes,
                    info?.outputData?.getString("error")?.takeIf { status == ModelStatus.FAILED },
                    store.speed(spec.id),
                    spec.id in testing,
                )
            }
        mutable.update { it.copy(rows = rows, lastChecked = store.lastChecked) }
    }

    fun setSource(value: String) {
        store.source = value
        mutable.update { it.copy(source = store.source) }
    }

    fun check() =
        viewModelScope.launch {
            mutable.update { it.copy(checking = true, message = null) }
            val error = ModelDownloads.refreshCatalog(app)
            mutable.update {
                it.copy(
                    checking = false,
                    message = error ?: store.catalog()?.let { c -> "${c.models.size} models listed" },
                )
            }
            rebuild()
        }

    fun download(id: String) = ModelDownloads.start(app, id)

    fun downloadAll() =
        state.value.rows
            .filter { it.status in setOf(ModelStatus.NOT_INSTALLED, ModelStatus.UPDATE_AVAILABLE, ModelStatus.FAILED) }
            .forEach { download(it.spec.id) }

    fun cancel(id: String) = ModelDownloads.cancel(app, id)

    fun delete(id: String) =
        viewModelScope.launch {
            ModelDownloads.cancel(app, id)
            withContext(Dispatchers.IO) { store.delete(id) }
            rebuild()
            health()
        }

    /** Runs the model on 20 real camera photos and records the processor and speed. */
    fun test(id: String) =
        viewModelScope.launch {
            if (analysing()) return@launch busy()
            all?.join()
            runTest(id)
        }

    /**
     * Every ready model, one after another, never in parallel: each NPU compile is heavy, and many at
     * once took a phone down. While photos are being analysed the NPU is already busy: say so and
     * keep the speeds already measured.
     */
    fun testAll() {
        if (all?.isActive == true) return
        all =
            viewModelScope.launch {
                if (analysing()) return@launch busy()
                sequentially(state.value.rows.filter { it.status == ModelStatus.READY }.map { it.spec.id }) { runTest(it) }
            }
    }

    private var all: Job? = null

    private fun busy() = mutable.update { it.copy(message = "Busy analysing photos, try again after") }

    /** Work that reads photos is running right now, and so may be using the same chip and memory. */
    private suspend fun analysing(): Boolean =
        withContext(Dispatchers.IO) {
            BUSY_WORK.any { name -> work.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.RUNNING } }
        }

    /** The owner's "Re-enable" after an NPU crash: the next run tries the NPU again. */
    fun reenableNpu(id: String) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { NpuGuard.reenable(app, id) }
            health()
        }

    private suspend fun runTest(id: String) {
        val spec = store.catalog()?.models?.firstOrNull { it.id == id } ?: return
        val file = store.installed(spec) ?: return
        if (id in testing) return
        testing += id
        rebuild()
        val result =
            withContext(Dispatchers.Default) {
                runCatching {
                    val photos =
                        PhotoStore(app).use { photoStore ->
                            val tracked = Folders.tracked(app).orEmpty()
                            photoStore.catalog().filter { it.source == "gallery" && it.albumId in tracked }.takeLast(400)
                        }
                    SpeedTest.run(app, spec, file, photos)
                }
            }
        testing -= id
        result
            // A model still loaded from earlier reports no load time: the one measured when it loaded stays.
            .onSuccess { r -> store.saveSpeed(id, if (r.loadMs > 0) r else r.copy(loadMs = store.speed(id)?.takeIf { it.accelerator == r.accelerator }?.loadMs ?: 0.0)) }
            .onFailure { error -> mutable.update { it.copy(message = "${spec.name}: ${error.message}") } }
        rebuild()
        health()
    }

    fun health() =
        viewModelScope.launch {
            val rows =
                withContext(Dispatchers.IO) {
                    val (total, analyzed, queued) =
                        PhotoStore(app).use { s ->
                            val catalog = s.catalog().filter { it.source == "gallery" }
                            Triple(catalog.size, catalog.count { it.status == "ready" }, catalog.count { it.status == "queued" })
                        }
                    val infos = work.getWorkInfosForUniqueWork(SCAN_WORK).get() + work.getWorkInfosForUniqueWork(ANALYSIS_WORK).get()
                    val busy = infos.any { !it.state.isFinished } || analysing()
                    val catalog = store.catalog()
                    val speeds = catalog?.models.orEmpty().mapNotNull { store.speed(it.id) }
                    val unsafe = NpuGuard.unsafeModels(app)
                    val names = catalog?.models.orEmpty().associate { it.id to it.name }
                    val npu =
                        when {
                            !Engines.qualcomm() -> "Not a Qualcomm chip: models use the GPU or CPU"
                            speeds.any { it.accelerator == "NPU" } -> "Working"
                            speeds.isNotEmpty() -> "Not used: models fell back to ${speeds.first().accelerator}"
                            else -> "Not tested yet"
                        }
                    listOf(
                        HealthRow("Chip", catalog?.chip ?: Engines.chip()),
                        HealthRow("Memory", "${Device.current(app).ramGb} GB"),
                        HealthRow("Last crash", LastCrash.line(app) ?: "None"),
                        HealthRow("Qualcomm NPU", npu, speeds.any { it.accelerator == "NPU" }.takeIf { speeds.isNotEmpty() }),
                    ) +
                    unsafe.sorted().map { id ->
                        val chip = if (id.endsWith(NpuGuard.GPU)) "Graphics chip" else "AI chip"
                        HealthRow(chip, "Off for ${id.removeSuffix(NpuGuard.GPU).let { names[it] ?: it }} after a crash", false, reenableNpu = id)
                    } +
                    listOf(
                        HealthRow(
                            "Photo access",
                            if (MediaAccess.full(app)) "All photos" else if (MediaAccess.any(app)) "Selected photos only" else "Off",
                            MediaAccess.full(app),
                        ),
                        HealthRow("Photo locations", if (MediaAccess.location(app)) "Allowed" else "Off", MediaAccess.location(app)),
                        HealthRow("Notifications", if (Work.canNotify(app)) "Allowed" else "Off", Work.canNotify(app)),
                        HealthRow(
                            "Background work",
                            when {
                                Work.paused(app) -> "Paused"
                                busy -> "Running"
                                else -> "Idle"
                            },
                            !Work.paused(app),
                        ),
                        HealthRow("Photos analyzed", "%,d of %,d (%,d waiting)".format(analyzed, total, queued), queued == 0),
                        HealthRow("Models on this phone", app.mobileSize(store.sizeOnDisk())),
                        HealthRow("Database", app.mobileSize(app.getDatabasePath("selects.db").length())),
                        HealthRow("Internet", "Model downloads only. Photos never leave the phone."),
                    )
                }
            mutable.update { it.copy(health = rows) }
        }
}

/** The photo models and the face models run in these two, the older checks in the others. */
internal val BUSY_WORK = listOf(SCAN_WORK, ANALYSIS_WORK, SMARTS_WORK, app.selects.mobile.faces.Faces.WORK, app.selects.mobile.LookWorker.WORK)

/** Runs [one] for each id in turn: the next starts only when the last has finished. */
internal suspend fun sequentially(ids: List<String>, one: suspend (String) -> Unit) {
    for (id in ids) one(id)
}

private fun Application.mobileSize(bytes: Long) = android.text.format.Formatter.formatShortFileSize(this, bytes)
