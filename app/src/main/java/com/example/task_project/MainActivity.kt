package com.example.task_project

import android.content.ComponentCallbacks2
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.task_project.model.ModelCatalog
import com.example.task_project.model.ModelInstance
import com.example.task_project.model.ModelSpec
import com.example.task_project.render.FilamentEngineHost
import com.example.task_project.ui.ModelCanvasOverlayView
import com.example.task_project.ui.ModelPickerAdapter
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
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
    private lateinit var emptyStateContainer: LinearLayout
    private lateinit var btnAddModel: MaterialButton
    private lateinit var pickerBackdrop: FrameLayout
    private lateinit var pickerSheet: LinearLayout
    private lateinit var btnClosePicker: ImageButton
    private lateinit var rvModels: RecyclerView
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var tvLoadingText: TextView

    private lateinit var engineHost: FilamentEngineHost
    private lateinit var pickerAdapter: ModelPickerAdapter

    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0
    private var isLoadingModel = false
    private var lastReportedFps = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        bindViews()
        setupInsets()
        setupPicker()
        setupEngineHost()
        updateEmptyState()
        updateHudStats()
    }

    private fun bindViews() {
        surfaceView = findViewById(R.id.surfaceView)
        overlayView = findViewById(R.id.overlayView)
        topHudBar = findViewById(R.id.topHudBar)
        tvHudStats = findViewById(R.id.tvHudStats)
        emptyStateContainer = findViewById(R.id.emptyStateContainer)
        btnAddModel = findViewById(R.id.btnAddModel)
        pickerBackdrop = findViewById(R.id.pickerBackdrop)
        pickerSheet = findViewById(R.id.pickerSheet)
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

            val btnParams = btnAddModel.layoutParams as FrameLayout.LayoutParams
            btnParams.bottomMargin = bars.bottom + (16f * density).toInt()
            btnAddModel.layoutParams = btnParams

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

        val topBound = max(insetTop.toFloat(), topHudBar.bottom.toFloat())
        val bottomBound = (h - insetBottom.toFloat()).coerceAtLeast(topBound + 1f)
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

    private fun setupPicker() {
        pickerAdapter = ModelPickerAdapter(ModelCatalog.models) { spec ->
            hidePicker()
            loadModel(spec)
        }
        rvModels.layoutManager = LinearLayoutManager(this)
        rvModels.adapter = pickerAdapter

        btnAddModel.setOnClickListener {
            if (isLoadingModel) return@setOnClickListener
            showPicker()
        }
        btnClosePicker.setOnClickListener { hidePicker() }
        pickerBackdrop.setOnClickListener { hidePicker() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (pickerBackdrop.visibility == View.VISIBLE) {
                    hidePicker()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun showPicker() {
        val counts = HashMap<String, Int>(ModelCatalog.models.size)
        val activeModels = engineHost.getModels()
        for (i in activeModels.indices) {
            val id = activeModels[i].spec.id
            counts[id] = (counts[id] ?: 0) + 1
        }
        pickerAdapter.updateActiveCounts(counts)
        pickerBackdrop.visibility = View.VISIBLE
    }

    private fun hidePicker() {
        pickerBackdrop.visibility = View.GONE
    }

    private fun setupEngineHost() {
        engineHost = FilamentEngineHost(
            surfaceView = surfaceView,
            onSurfaceReady = { _, _ ->
                syncSafeBounds()
            },
            onFrameRendered = { fps ->
                lastReportedFps = fps
                updateHudStats()
            },
            onLabelsProjected = {
                overlayView.invalidate()
            }
        )
        engineHost.headerHeightPx = overlayView.headerHeightPx
        overlayView.bindModels(engineHost.getModels())
    }

    private fun loadModel(spec: ModelSpec) {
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
                updateEmptyState()
                updateHudStats()
            } catch (oom: OutOfMemoryError) {
                Toast.makeText(
                    this@MainActivity,
                    "Low memory — close a model before adding another.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@MainActivity,
                    "Failed to load ${spec.displayName}: ${e.localizedMessage ?: "unknown error"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                isLoadingModel = false
                loadingOverlay.visibility = View.GONE
            }
        }
    }

    private data class RectPlacement(val x: Float, val y: Float, val width: Float, val height: Float)

    /**
     * Places each newly added model at a clean staggered position so up to 5+ models
     * are immediately visible side-by-side / cascaded without hiding behind one another.
     */
    private fun computeStaggeredPlacement(existingCount: Int): RectPlacement {
        val density = resources.displayMetrics.density
        val surfaceW = if (overlayView.width > 0) overlayView.width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
        val surfaceH = if (overlayView.height > 0) overlayView.height.toFloat() else resources.displayMetrics.heightPixels.toFloat()
        val safeTop = max(insetTop.toFloat(), topHudBar.bottom.toFloat())
        val safeBottom = (surfaceH - insetBottom - 76f * density).coerceAtLeast(safeTop + 200f * density)
        val availW = (surfaceW - insetLeft - insetRight).coerceAtLeast(overlayView.minContainerWidthPx)
        val availH = (safeBottom - safeTop).coerceAtLeast(overlayView.minContainerHeightPx)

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

    private fun updateEmptyState() {
        emptyStateContainer.visibility = if (engineHost.getModels().isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateHudStats() {
        val count = engineHost.getModels().size
        tvHudStats.text = if (count > 0 && lastReportedFps > 0f) {
            getString(R.string.hud_format, count, lastReportedFps.roundToInt())
        } else {
            resources.getQuantityString(R.plurals.model_count, count, count)
        }
    }

    // region ModelCanvasOverlayView.Listener

    override fun onBringToFront(instance: ModelInstance) {
        engineHost.bringToFront(instance)
    }

    override fun onToggleInteraction(instance: ModelInstance) {
        instance.isInteractionMode = !instance.isInteractionMode
        engineHost.updateModeVisual(instance)
        overlayView.invalidate()
    }

    override fun onToggleLabels(instance: ModelInstance) {
        instance.labelsVisible = !instance.labelsVisible
        engineHost.requestRender()
        overlayView.invalidate()
    }

    override fun onCloseModel(instance: ModelInstance) {
        engineHost.removeModel(instance)
        overlayView.invalidate()
        updateEmptyState()
        updateHudStats()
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
