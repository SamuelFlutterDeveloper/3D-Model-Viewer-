package com.example.task_project

import android.content.ComponentCallbacks2
import android.net.Uri
import android.os.Bundle
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.task_project.model.ImportedModelStore
import com.example.task_project.model.ModelCatalog
import com.example.task_project.model.ModelInstance
import com.example.task_project.model.ModelSpec
import com.example.task_project.render.FilamentEngineHost
import com.example.task_project.ui.ModelCanvasOverlayView
import com.example.task_project.ui.ModelPickerAdapter
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Single-activity 3D Model Viewer.
 *
 * No Fragments or secondary Activities are used. All models share a single Filament
 * Engine and full-screen SurfaceView while rendering into independent sub-viewports.
 */
class MainActivity : AppCompatActivity(), ModelCanvasOverlayView.Listener {

    private lateinit var surfaceView: SurfaceView
    private lateinit var overlayView: ModelCanvasOverlayView
    private lateinit var topHudBar: LinearLayout
    private lateinit var tvHudStats: TextView
    private lateinit var perfPanel: LinearLayout
    private lateinit var tvPerfMetrics: TextView
    private lateinit var emptyStateContainer: LinearLayout
    private lateinit var contextControlBar: LinearLayout
    private lateinit var tvContextModeLabel: TextView
    private lateinit var btnStepDown: ImageButton
    private lateinit var btnStepUp: ImageButton
    private lateinit var btnContextAction: ImageButton
    private lateinit var bottomDock: LinearLayout
    private lateinit var btnAddModel: MaterialButton
    private lateinit var btnArrange: ImageButton
    private lateinit var btnClearAll: ImageButton
    private lateinit var pickerBackdrop: FrameLayout
    private lateinit var pickerSheet: LinearLayout
    private lateinit var btnLoadAll: MaterialButton
    private lateinit var btnImportGlb: MaterialButton
    private lateinit var btnClosePicker: ImageButton
    private lateinit var rvModels: RecyclerView
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var tvLoadingText: TextView

    private lateinit var engineHost: FilamentEngineHost
    private lateinit var pickerAdapter: ModelPickerAdapter

    private val sheetInterpolator = FastOutSlowInInterpolator()

    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0
    private var isLoadingModel = false
    private var lastReportedFps = 0f
    private var lastFrameTimeMs = 0f
    private var perfPanelVisible = false

    // Storage Access Framework launcher for importing custom .glb files (no permissions needed).
    private val importGlbLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importCustomModel(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        bindViews()
        setupInsets()
        setupPickerAndDock()
        setupEngineHost()
        updateUiChrome()
    }

    private fun bindViews() {
        surfaceView = findViewById(R.id.surfaceView)
        overlayView = findViewById(R.id.overlayView)
        topHudBar = findViewById(R.id.topHudBar)
        tvHudStats = findViewById(R.id.tvHudStats)
        perfPanel = findViewById(R.id.perfPanel)
        tvPerfMetrics = findViewById(R.id.tvPerfMetrics)
        emptyStateContainer = findViewById(R.id.emptyStateContainer)
        contextControlBar = findViewById(R.id.contextControlBar)
        tvContextModeLabel = findViewById(R.id.tvContextModeLabel)
        btnStepDown = findViewById(R.id.btnStepDown)
        btnStepUp = findViewById(R.id.btnStepUp)
        btnContextAction = findViewById(R.id.btnContextAction)
        bottomDock = findViewById(R.id.bottomDock)
        btnAddModel = findViewById(R.id.btnAddModel)
        btnArrange = findViewById(R.id.btnArrange)
        btnClearAll = findViewById(R.id.btnClearAll)
        pickerBackdrop = findViewById(R.id.pickerBackdrop)
        pickerSheet = findViewById(R.id.pickerSheet)
        btnLoadAll = findViewById(R.id.btnLoadAll)
        btnImportGlb = findViewById(R.id.btnImportGlb)
        btnClosePicker = findViewById(R.id.btnClosePicker)
        rvModels = findViewById(R.id.rvModels)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        tvLoadingText = findViewById(R.id.tvLoadingText)

        overlayView.listener = this
    }

    private fun setupInsets() {
        val root = findViewById<View>(R.id.main)
        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            insetLeft = bars.left
            insetTop = bars.top
            insetRight = bars.right
            insetBottom = bars.bottom

            topHudBar.setPadding(
                bars.left + (14f * density).toInt(),
                bars.top + (8f * density).toInt(),
                bars.right + (14f * density).toInt(),
                (8f * density).toInt()
            )

            val dockParams = bottomDock.layoutParams as FrameLayout.LayoutParams
            dockParams.bottomMargin = bars.bottom + (14f * density).toInt()
            bottomDock.layoutParams = dockParams

            val ctxParams = contextControlBar.layoutParams as FrameLayout.LayoutParams
            ctxParams.bottomMargin = bars.bottom + (76f * density).toInt()
            contextControlBar.layoutParams = ctxParams

            val sheetParams = pickerSheet.layoutParams as FrameLayout.LayoutParams
            val pad = (14f * density).toInt()
            sheetParams.setMargins(
                bars.left + pad,
                bars.top + pad,
                bars.right + pad,
                bars.bottom + pad
            )
            pickerSheet.layoutParams = sheetParams

            root.post { syncSafeBounds() }
            insets
        }

        topHudBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncSafeBounds()
        }
    }

    private fun syncSafeBounds() {
        val w = overlayView.width.toFloat()
        val h = overlayView.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val topBound = max(insetTop.toFloat(), topHudBar.bottom.toFloat())
        val bottomBound = (h - insetBottom.toFloat()).coerceAtLeast(topBound + 1f)

        val perfParams = perfPanel.layoutParams as FrameLayout.LayoutParams
        perfParams.topMargin = topBound.toInt() + (4f * density).toInt()
        perfParams.marginEnd = insetRight + (14f * density).toInt()
        perfPanel.layoutParams = perfParams

        overlayView.setSafeBounds(
            left = insetLeft.toFloat(),
            top = topBound,
            right = (w - insetRight.toFloat()).coerceAtLeast(insetLeft + 1f),
            bottom = bottomBound
        )
        if (::engineHost.isInitialized) {
            engineHost.markAllViewportsDirty()
        }
    }

    private fun setupPickerAndDock() {
        pickerAdapter = ModelPickerAdapter(
            onSelect = { spec ->
                hidePicker()
                loadSingleModel(spec)
            },
            onDeleteImported = { spec ->
                val deleted = ImportedModelStore.deleteImportedModel(spec)
                if (deleted) {
                    showToast("Removed ${spec.displayName}")
                    refreshPickerData()
                }
            }
        )
        rvModels.layoutManager = LinearLayoutManager(this)
        rvModels.adapter = pickerAdapter

        btnAddModel.setOnClickListener {
            if (isLoadingModel) return@setOnClickListener
            showPicker()
        }
        btnArrange.setOnClickListener {
            arrangeModelsInGrid()
            updateContextControlBar()
        }
        btnClearAll.setOnClickListener {
            engineHost.clearAllModels()
            lastReportedFps = 0f
            lastFrameTimeMs = 0f
            overlayView.invalidate()
            updateUiChrome()
        }
        tvHudStats.setOnClickListener {
            perfPanelVisible = !perfPanelVisible
            perfPanel.visibility = if (perfPanelVisible) View.VISIBLE else View.GONE
            if (perfPanelVisible) updateHudStats()
        }
        btnLoadAll.setOnClickListener {
            hidePicker()
            loadAllFiveModels()
        }
        btnImportGlb.setOnClickListener {
            if (isLoadingModel) return@setOnClickListener
            hidePicker()
            importGlbLauncher.launch(arrayOf("*/*"))
        }
        btnClosePicker.setOnClickListener { hidePicker() }
        pickerBackdrop.setOnClickListener { hidePicker() }

        // Mode-aware quick controls bar strictly honors Normal vs Interaction mode separation.
        btnStepDown.setOnClickListener {
            val focused = engineHost.getFocusedModel() ?: return@setOnClickListener
            if (focused.isInteractionMode) {
                focused.orbit.zoomBy(1f / 1.25f)
                focused.transformDirty = true
                engineHost.requestRender()
                overlayView.invalidate()
            } else {
                overlayView.stepResize(focused, 1f / 1.2f)
            }
            updateContextControlBar()
        }

        btnStepUp.setOnClickListener {
            val focused = engineHost.getFocusedModel() ?: return@setOnClickListener
            if (focused.isInteractionMode) {
                focused.orbit.zoomBy(1.25f)
                focused.transformDirty = true
                engineHost.requestRender()
                overlayView.invalidate()
            } else {
                overlayView.stepResize(focused, 1.2f)
            }
            updateContextControlBar()
        }

        btnContextAction.setOnClickListener {
            val focused = engineHost.getFocusedModel() ?: return@setOnClickListener
            if (focused.isInteractionMode) {
                engineHost.resetModelOrbit(focused)
                overlayView.invalidate()
            } else {
                val reservePx = insetBottom + 124f * resources.displayMetrics.density
                overlayView.toggleExpand(focused, reservePx)
            }
            updateContextControlBar()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    pickerBackdrop.visibility == View.VISIBLE -> hidePicker()
                    perfPanelVisible -> {
                        perfPanelVisible = false
                        perfPanel.visibility = View.GONE
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun refreshPickerData() {
        val counts = HashMap<String, Int>(ModelCatalog.models.size + 4)
        val activeModels = engineHost.getModels()
        for (i in activeModels.indices) {
            val id = activeModels[i].spec.id
            counts[id] = (counts[id] ?: 0) + 1
        }
        val combined = ArrayList<ModelSpec>(ModelCatalog.models.size + 8).apply {
            addAll(ModelCatalog.models)
            addAll(ImportedModelStore.listImportedModels(this@MainActivity))
        }
        pickerAdapter.submit(combined, counts)
    }

    private fun showPicker() {
        refreshPickerData()
        pickerBackdrop.alpha = 0f
        pickerSheet.translationY = 48f * resources.displayMetrics.density
        pickerBackdrop.visibility = View.VISIBLE
        pickerBackdrop.animate().alpha(1f).setDuration(160L).start()
        pickerSheet.animate()
            .translationY(0f)
            .setDuration(200L)
            .setInterpolator(sheetInterpolator)
            .start()
    }

    private fun hidePicker() {
        if (pickerBackdrop.visibility != View.VISIBLE) return
        pickerBackdrop.animate()
            .alpha(0f)
            .setDuration(130L)
            .withEndAction { pickerBackdrop.visibility = View.GONE }
            .start()
    }

    private fun setupEngineHost() {
        engineHost = FilamentEngineHost(
            surfaceView = surfaceView,
            onSurfaceReady = { _, _ ->
                syncSafeBounds()
            },
            onFrameRendered = { fps, frameTimeMs ->
                lastReportedFps = fps
                lastFrameTimeMs = frameTimeMs
                updateHudStats()
            },
            onLabelsProjected = {
                overlayView.invalidate()
            }
        )
        engineHost.headerHeightPx = overlayView.headerHeightPx
        overlayView.bindModels(engineHost.getModels())
    }

    private fun importCustomModel(uri: Uri) {
        if (isLoadingModel) return
        isLoadingModel = true
        loadingOverlay.visibility = View.VISIBLE
        tvLoadingText.text = getString(R.string.importing_model)

        val placement = computeStaggeredPlacement(engineHost.getModels().size)

        lifecycleScope.launch {
            try {
                val (spec, buffer) = withContext(Dispatchers.IO) {
                    ImportedModelStore.importFromUri(this@MainActivity, uri)
                }
                engineHost.loadModelFromBuffer(
                    glbBuffer = buffer,
                    spec = spec,
                    initialX = placement.x,
                    initialY = placement.y,
                    initialWidth = placement.width,
                    initialHeight = placement.height
                )
                overlayView.invalidate()
                updateUiChrome()
                showToast("Imported ${spec.displayName} (${spec.labelCount} labels)")
            } catch (_: OutOfMemoryError) {
                showToast("Out of memory — try a smaller .glb model or close existing models.")
            } catch (e: Exception) {
                showToast(e.localizedMessage ?: "Failed to import .glb model.")
            } finally {
                isLoadingModel = false
                loadingOverlay.visibility = View.GONE
            }
        }
    }

    private fun loadSingleModel(spec: ModelSpec) {
        if (isLoadingModel) return
        isLoadingModel = true
        loadingOverlay.visibility = View.VISIBLE
        tvLoadingText.text = getString(R.string.loading_model, spec.displayName)

        val placement = computeStaggeredPlacement(engineHost.getModels().size)

        lifecycleScope.launch {
            try {
                engineHost.loadModel(
                    assets = assets,
                    spec = spec,
                    initialX = placement.x,
                    initialY = placement.y,
                    initialWidth = placement.width,
                    initialHeight = placement.height
                )
                overlayView.invalidate()
                updateUiChrome()
            } catch (_: OutOfMemoryError) {
                showToast("Low memory — close a model before adding another.")
            } catch (e: Exception) {
                showToast("Failed to load ${spec.displayName}: ${e.localizedMessage ?: "unknown error"}")
            } finally {
                isLoadingModel = false
                loadingOverlay.visibility = View.GONE
            }
        }
    }

    private fun loadAllFiveModels() {
        if (isLoadingModel) return
        val existingIds = engineHost.getModels().mapTo(HashSet()) { it.spec.id }
        val toLoad = ModelCatalog.models.filter { it.id !in existingIds }.ifEmpty {
            showToast("All 5 models are already loaded.")
            arrangeModelsInGrid()
            updateContextControlBar()
            return
        }

        isLoadingModel = true
        loadingOverlay.visibility = View.VISIBLE

        lifecycleScope.launch {
            try {
                toLoad.forEachIndexed { idx, spec ->
                    tvLoadingText.text = getString(R.string.loading_batch, idx + 1, toLoad.size, spec.displayName)
                    val placement = computeStaggeredPlacement(engineHost.getModels().size)
                    engineHost.loadModel(
                        assets = assets,
                        spec = spec,
                        initialX = placement.x,
                        initialY = placement.y,
                        initialWidth = placement.width,
                        initialHeight = placement.height
                    )
                    arrangeModelsInGrid()
                    updateUiChrome()
                }
            } catch (_: OutOfMemoryError) {
                showToast("Low memory — stopped loading further models.")
            } catch (e: Exception) {
                showToast("Failed while loading models: ${e.localizedMessage ?: "unknown error"}")
            } finally {
                isLoadingModel = false
                loadingOverlay.visibility = View.GONE
            }
        }
    }

    private fun arrangeModelsInGrid() {
        val list = engineHost.getModels()
        val count = list.size
        if (count == 0) return

        val density = resources.displayMetrics.density
        val gap = 6f * density
        val pad = 8f * density
        val surfaceW = if (overlayView.width > 0) overlayView.width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
        val surfaceH = if (overlayView.height > 0) overlayView.height.toFloat() else resources.displayMetrics.heightPixels.toFloat()

        val areaLeft = insetLeft + pad
        val areaRight = surfaceW - insetRight - pad
        val areaTop = max(insetTop.toFloat(), topHudBar.bottom.toFloat()) + 4f * density
        val bottomReserve = insetBottom + 128f * density
        val areaBottom = (surfaceH - bottomReserve).coerceAtLeast(areaTop + overlayView.minContainerHeightPx)

        val availW = (areaRight - areaLeft).coerceAtLeast(overlayView.minContainerWidthPx)
        val availH = (areaBottom - areaTop).coerceAtLeast(overlayView.minContainerHeightPx)

        val isLandscape = availW > availH
        val cols = when {
            count == 1 -> 1
            count == 2 -> if (isLandscape) 2 else 1
            isLandscape -> min(count, 3)
            else -> 2
        }
        val rows = ceil(count.toDouble() / cols).toInt()

        val cellW = ((availW - gap * (cols - 1)) / cols).coerceAtLeast(overlayView.minContainerWidthPx)
        val cellH = ((availH - gap * (rows - 1)) / rows).coerceAtLeast(overlayView.minContainerHeightPx)

        for (i in 0 until count) {
            val r = i / cols
            val c = i % cols
            val itemsInRow = if (r == rows - 1) count - r * cols else cols
            val rowWidth = itemsInRow * cellW + (itemsInRow - 1) * gap
            val rowStartX = areaLeft + max(0f, (availW - rowWidth) * 0.5f)

            val m = list[i]
            m.width = min(cellW, availW)
            m.height = min(cellH, availH)
            m.x = (rowStartX + c * (cellW + gap)).coerceIn(insetLeft.toFloat(), max(insetLeft.toFloat(), surfaceW - insetRight - m.width))
            m.y = (areaTop + r * (cellH + gap)).coerceIn(areaTop - 4f * density, max(areaTop - 4f * density, surfaceH - insetBottom - m.height))
            m.isExpanded = false
            m.viewportDirty = true
        }

        engineHost.requestRender()
        overlayView.invalidate()
    }

    private data class RectPlacement(val x: Float, val y: Float, val width: Float, val height: Float)

    private fun computeStaggeredPlacement(existingCount: Int): RectPlacement {
        val density = resources.displayMetrics.density
        val surfaceW = if (overlayView.width > 0) overlayView.width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
        val surfaceH = if (overlayView.height > 0) overlayView.height.toFloat() else resources.displayMetrics.heightPixels.toFloat()
        val safeTop = max(insetTop.toFloat(), topHudBar.bottom.toFloat())
        val safeBottom = (surfaceH - insetBottom - 130f * density).coerceAtLeast(safeTop + 200f * density)
        val availW = (surfaceW - insetLeft - insetRight).coerceAtLeast(overlayView.minContainerWidthPx)
        val availH = (safeBottom - safeTop).coerceAtLeast(overlayView.minContainerHeightPx)

        // Start the first model larger and cleanly centered for an impressive first impression.
        if (existingCount == 0) {
            val w = (availW * 0.78f).coerceIn(overlayView.minContainerWidthPx, min(availW - 16f * density, 340f * density))
            val h = (availH * 0.62f).coerceIn(overlayView.minContainerHeightPx, min(availH - 16f * density, 400f * density))
            val x = insetLeft + (availW - w) * 0.5f
            val y = safeTop + (availH - h) * 0.45f
            return RectPlacement(x, y, w, h)
        }

        val targetW = (availW * 0.48f).coerceIn(overlayView.minContainerWidthPx, min(availW, 250f * density))
        val targetH = (targetW * 1.12f).coerceIn(overlayView.minContainerHeightPx, min(availH, 290f * density))

        val colCount = max(1, (availW / (targetW * 0.85f)).toInt().coerceAtMost(2))
        val slot = existingCount % 6
        val col = slot % colCount
        val row = (slot / colCount) % 3
        val offsetPx = (existingCount / 6) * 18f * density

        val startX = insetLeft + (if (colCount == 1) (availW - targetW) * 0.5f else if (col == 0) 8f * density else availW - targetW - 8f * density) + offsetPx
        val startY = safeTop + 8f * density + row * (targetH * 0.62f) + offsetPx

        val clampedX = startX.coerceIn(insetLeft.toFloat(), max(insetLeft.toFloat(), surfaceW - insetRight - targetW))
        val clampedY = startY.coerceIn(safeTop, max(safeTop, safeBottom - targetH))
        return RectPlacement(clampedX, clampedY, targetW, targetH)
    }

    private fun updateUiChrome() {
        val count = engineHost.getModels().size
        emptyStateContainer.visibility = if (count == 0) View.VISIBLE else View.GONE
        btnArrange.visibility = if (count >= 2) View.VISIBLE else View.GONE
        btnClearAll.visibility = if (count >= 1) View.VISIBLE else View.GONE
        updateContextControlBar()
        updateHudStats()
    }

    private fun updateContextControlBar() {
        val focused = engineHost.getFocusedModel()
        if (focused == null) {
            contextControlBar.visibility = View.GONE
            return
        }
        contextControlBar.visibility = View.VISIBLE
        if (focused.isInteractionMode) {
            tvContextModeLabel.text = getString(R.string.mode_zoom)
            tvContextModeLabel.setTextColor(0xFF22D3EE.toInt())
            btnContextAction.setImageResource(R.drawable.ic_reset)
            btnContextAction.contentDescription = getString(R.string.reset_orbit)
        } else {
            tvContextModeLabel.text = getString(R.string.mode_size)
            tvContextModeLabel.setTextColor(0xFF94A3B8.toInt())
            btnContextAction.setImageResource(
                if (focused.isExpanded) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen
            )
            btnContextAction.contentDescription = getString(R.string.expand_model)
        }
    }

    private fun updateHudStats() {
        val list = engineHost.getModels()
        val count = list.size
        tvHudStats.text = if (count > 0 && lastReportedFps > 0f) {
            getString(R.string.hud_format, count, lastReportedFps.roundToInt())
        } else {
            resources.getQuantityString(R.plurals.model_count, count, count)
        }

        if (perfPanelVisible) {
            var totalLabels = 0
            var visibleLabels = 0
            for (i in list.indices) {
                totalLabels += list[i].labels.size
                if (list[i].labelsVisible) visibleLabels += list[i].labels.size
            }
            val rt = Runtime.getRuntime()
            val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
            val maxHeapMb = rt.maxMemory() / (1024f * 1024f)
            val fpsText = if (lastReportedFps > 0f) "${lastReportedFps.roundToInt()} fps" else "idle"
            val msText = if (lastFrameTimeMs > 0f) String.format(Locale.US, "%.2f ms", lastFrameTimeMs) else "—"

            tvPerfMetrics.text = buildString {
                append("Models   : $count active\n")
                append("FPS      : $fpsText\n")
                append("CPU Frame: $msText\n")
                append("JVM Heap : ")
                append(String.format(Locale.US, "%.1f / %.0f MB\n", usedHeapMb, maxHeapMb))
                append("Labels   : $visibleLabels / $totalLabels shown")
            }
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // region ModelCanvasOverlayView.Listener

    override fun onBringToFront(instance: ModelInstance) {
        engineHost.bringToFront(instance)
        updateContextControlBar()
    }

    override fun onToggleInteraction(instance: ModelInstance) {
        instance.isInteractionMode = !instance.isInteractionMode
        engineHost.updateModeVisual(instance)
        overlayView.invalidate()
        updateContextControlBar()
    }

    override fun onToggleLabels(instance: ModelInstance) {
        instance.labelsVisible = !instance.labelsVisible
        engineHost.requestRender()
        overlayView.invalidate()
        if (perfPanelVisible) updateHudStats()
    }

    override fun onCloseModel(instance: ModelInstance) {
        engineHost.removeModel(instance)
        overlayView.invalidate()
        updateUiChrome()
    }

    override fun onResetOrbit(instance: ModelInstance) {
        engineHost.resetModelOrbit(instance)
        overlayView.invalidate()
    }

    override fun onTransformChanged() {
        engineHost.requestRender()
    }

    // endregion

    override fun onResume() {
        super.onResume()
        engineHost.onResume()
    }

    override fun onPause() {
        engineHost.onPause()
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            engineHost.requestRender()
        }
    }

    override fun onDestroy() {
        engineHost.destroy()
        super.onDestroy()
    }
}
