package com.example.task_project.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.example.task_project.R
import com.example.task_project.model.LabelAnchor
import com.example.task_project.model.ModelInstance
import com.example.task_project.render.MathUtils
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Single lightweight studio overlay view placed directly on top of the shared SurfaceView.
 *
 * Renders all container chrome, color-coded headers, three always-visible buttons,
 * mode indicators, and CAD-style elbowed 2D part labels on one Canvas to avoid
 * nested ViewGroup inflation and layout/measure passes during gestures.
 */
class ModelCanvasOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onBringToFront(instance: ModelInstance)
        fun onToggleInteraction(instance: ModelInstance)
        fun onToggleLabels(instance: ModelInstance)
        fun onCloseModel(instance: ModelInstance)
        fun onResetOrbit(instance: ModelInstance)
        fun onTransformChanged()
    }

    private enum class GestureState {
        NONE,
        BUTTON_PRESS,
        SINGLE_DRAG,
        CORNER_RESIZE,
        PINCH,
        LOCKED_AFTER_PINCH
    }

    private enum class ButtonType {
        NONE,
        INTERACTION,
        LABEL,
        CLOSE
    }

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong()

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    // Dimension constants in pixels.
    val headerHeightPx: Float = 42f * density
    val minContainerWidthPx: Float = 166f * density
    val minContainerHeightPx: Float = 172f * density
    private val btnSizePx: Float = 28f * density
    private val btnGapPx: Float = 5f * density
    private val btnPaddingEndPx: Float = 7f * density
    private val iconSizePx: Float = 15.5f * density
    private val borderWidthNormalPx: Float = 1.25f * density
    private val borderWidthFocusedPx: Float = 1.6f * density
    private val borderWidthActivePx: Float = 2.1f * density
    private val gripLengthPx: Float = 15f * density
    private val gripInsetPx: Float = 6f * density
    private val cornerHitSizePx: Float = 30f * density
    private val labelPadHPx: Float = 6.5f * density
    private val labelPadVPx: Float = 3.2f * density
    private val labelOffsetPx: Float = 22f * density
    private val labelShelfPx: Float = 8f * density
    private val labelGapPx: Float = 4f * density
    private val anchorDotRadiusPx: Float = 3.3f * density
    private val labelEdgeMarginPx: Float = 6f * density
    private val badgePadHPx: Float = 8f * density
    private val badgePadVPx: Float = 3f * density
    private val badgeBottomMarginPx: Float = 8f * density
    private val accentDotRadiusPx: Float = 4f * density
    private val rotationDegPerPx: Float = 0.42f

    // Safe interactive area (updated from WindowInsets).
    private var safeLeft: Float = 0f
    private var safeTop: Float = 0f
    private var safeRight: Float = 0f
    private var safeBottom: Float = 0f

    private var models: List<ModelInstance> = emptyList()
    var listener: Listener? = null

    // Reusable vector icons.
    private val iconInteraction: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_3d_rotate)?.mutate()
    private val iconLabel: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_label)?.mutate()
    private val iconClose: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_close)?.mutate()

    // Pre-allocated Paints (zero allocation during onDraw).
    private val outerShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * density
        color = Color.parseColor("#55000000")
    }
    private val headerPaintNormal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F0151D2B")
    }
    private val headerPaintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F20A2835")
    }
    private val headerDividerPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#24FFFFFF")
    }
    private val borderPaintNormal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthNormalPx
        color = Color.parseColor("#5564748B")
    }
    private val borderPaintFocused = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthFocusedPx
        color = Color.parseColor("#AA94A3B8")
    }
    private val borderPaintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthActivePx
        color = Color.parseColor("#FF22D3EE")
    }
    private val borderGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f * density
        color = Color.parseColor("#3022D3EE")
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#9994A3B8")
    }
    private val accentBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val btnFillInactive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#24FFFFFF")
    }
    private val btnStrokeInactive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
        color = Color.parseColor("#2EFFFFFF")
    }
    private val btnFillInteractionActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF22D3EE")
    }
    private val btnFillLabelActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFF59E0B")
    }
    private val btnFillClose = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#30EF4444")
    }
    private val btnStrokeClose = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
        color = Color.parseColor("#55EF4444")
    }
    private val btnFillPressed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#66FFFFFF")
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF8FAFC")
        textSize = sp(11.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF94A3B8")
        textSize = sp(9f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#D9062A38")
    }
    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#9922D3EE")
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF67E8F9")
        textSize = sp(9f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val zoomBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CC0F172A")
    }
    private val zoomTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFE2E8F0")
        textSize = sp(9f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EB0A101C")
    }
    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF8FAFC")
        textSize = sp(9.8f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val connectorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#BB020617")
    }
    private val connectorLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val anchorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E6020617")
    }
    private val anchorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Pre-allocated scratch geometry & buffers for zero-alloc onDraw/layout.
    private val tmpRect = RectF()
    private val btnRectInteraction = RectF()
    private val btnRectLabel = RectF()
    private val btnRectClose = RectF()
    private val leaderPath = Path()
    private val labelFontMetrics = Paint.FontMetrics()
    private val titleFontMetrics = Paint.FontMetrics()
    private val subtitleFontMetrics = Paint.FontMetrics()
    private val badgeFontMetrics = Paint.FontMetrics()
    private var leftIndices = IntArray(32)
    private var rightIndices = IntArray(32)

    // Gesture tracking state.
    private var gestureState = GestureState.NONE
    private var activeModel: ModelInstance? = null
    private var pressedButton = ButtonType.NONE
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastPinchSpan = 0f
    private var totalDragDist = 0f

    // Double-tap tracking for Interaction mode orbit/zoom reset.
    private var lastTapTimeMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var lastTapModelId = -1

    fun bindModels(modelList: List<ModelInstance>) {
        models = modelList
        invalidate()
    }

    fun setSafeBounds(left: Float, top: Float, right: Float, bottom: Float) {
        safeLeft = left
        safeTop = top
        safeRight = right
        safeBottom = bottom
        clampAllModelsToSafeBounds()
        invalidate()
    }

    fun clampAllModelsToSafeBounds() {
        val effRight = if (safeRight > safeLeft) safeRight else width.toFloat()
        val effBottom = if (safeBottom > safeTop) safeBottom else height.toFloat()
        if (effRight <= safeLeft || effBottom <= safeTop) return

        val maxW = max(minContainerWidthPx, effRight - safeLeft)
        val maxH = max(minContainerHeightPx, effBottom - safeTop)

        for (i in models.indices) {
            val m = models[i]
            m.width = MathUtils.clamp(m.width, minContainerWidthPx, maxW)
            m.height = MathUtils.clamp(m.height, minContainerHeightPx, maxH)
            m.x = MathUtils.clamp(m.x, safeLeft, max(safeLeft, effRight - m.width))
            m.y = MathUtils.clamp(m.y, safeTop, max(safeTop, effBottom - m.height))
            m.viewportDirty = true
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (safeRight <= safeLeft) safeRight = w.toFloat()
        if (safeBottom <= safeTop) safeBottom = h.toFloat()
        clampAllModelsToSafeBounds()
    }

    // region Drawing

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (models.isEmpty()) return

        labelTextPaint.getFontMetrics(labelFontMetrics)
        titlePaint.getFontMetrics(titleFontMetrics)
        subtitlePaint.getFontMetrics(subtitleFontMetrics)
        badgeTextPaint.getFontMetrics(badgeFontMetrics)

        val lastIdx = models.lastIndex
        for (i in models.indices) {
            drawModelContainer(canvas, models[i], isFocused = (i == lastIdx))
        }
    }

    private fun drawModelContainer(canvas: Canvas, m: ModelInstance, isFocused: Boolean) {
        val left = m.x
        val top = m.y
        val right = m.x + m.width
        val bottom = m.y + m.height
        val headerBottom = top + headerHeightPx
        val accent = m.spec.accentColor

        // 0. Subtle fake-elevation outer shadow ring.
        tmpRect.set(left - 1f * density, top - 1f * density, right + 1f * density, bottom + 1f * density)
        canvas.drawRect(tmpRect, outerShadowPaint)

        // 1. Draw CAD-style part labels clipped strictly to the 3D viewport below the header.
        if (m.labelsVisible && m.labels.isNotEmpty()) {
            canvas.save()
            canvas.clipRect(left, headerBottom, right, bottom)
            drawLabels(canvas, m, left, headerBottom, right, bottom, accent)
            canvas.restore()
        }

        // 2. Mode cues & zoom readout inside viewport.
        if (m.isInteractionMode) {
            // Live zoom pill in top-right of viewport when zoomed.
            if (abs(m.orbit.zoom - 1f) > 0.03f) {
                val zoomLabel = String.format(Locale.US, "%.1f×", m.orbit.zoom)
                val zw = zoomTextPaint.measureText(zoomLabel) + 12f * density
                val zh = (badgeFontMetrics.descent - badgeFontMetrics.ascent) + 5f * density
                tmpRect.set(right - zw - 8f * density, headerBottom + 7f * density, right - 8f * density, headerBottom + 7f * density + zh)
                canvas.drawRoundRect(tmpRect, zh * 0.5f, zh * 0.5f, zoomBgPaint)
                val zBase = tmpRect.centerY() - (badgeFontMetrics.ascent + badgeFontMetrics.descent) * 0.5f
                canvas.drawText(zoomLabel, tmpRect.centerX(), zBase, zoomTextPaint)
            }

            // Bottom status micro-pill reminding user of isolated 3D gesture mode + double-tap reset.
            val badgeText = "3D ORBIT · ZOOM"
            val textW = badgeTextPaint.measureText(badgeText)
            val bw = textW + badgePadHPx * 2f
            val bh = (badgeFontMetrics.descent - badgeFontMetrics.ascent) + badgePadVPx * 2f
            val cx = (left + right) * 0.5f
            val bBottom = bottom - badgeBottomMarginPx
            if (bBottom - bh > headerBottom + 4f * density) {
                tmpRect.set(cx - bw * 0.5f, bBottom - bh, cx + bw * 0.5f, bBottom)
                canvas.drawRoundRect(tmpRect, bh * 0.5f, bh * 0.5f, badgeBgPaint)
                canvas.drawRoundRect(tmpRect, bh * 0.5f, bh * 0.5f, badgeBorderPaint)
                val baseline = tmpRect.centerY() - (badgeFontMetrics.ascent + badgeFontMetrics.descent) * 0.5f
                canvas.drawText(badgeText, cx, baseline, badgeTextPaint)
            }
        } else {
            // Subtle bottom corner resize brackets cue pinch-to-resize in Normal mode.
            drawResizeGrips(canvas, left, bottom, right, if (isFocused) accent else 0x9994A3B8.toInt())
        }

        // 3. Draw sleek header bar with color-coded accent bar.
        canvas.drawRect(
            left,
            top,
            right,
            headerBottom,
            if (m.isInteractionMode) headerPaintActive else headerPaintNormal
        )
        accentBarPaint.color = if (m.isInteractionMode) 0xFF22D3EE.toInt() else accent
        canvas.drawRect(left, top, right, top + 2.2f * density, accentBarPaint)
        canvas.drawLine(left, headerBottom, right, headerBottom, headerDividerPaint)

        // 4. Compute & draw the 3 always-visible circular header buttons.
        computeButtonRects(m)
        val isActiveTarget = activeModel === m && gestureState == GestureState.BUTTON_PRESS

        drawHeaderButton(
            canvas = canvas,
            rect = btnRectInteraction,
            fillPaint = when {
                isActiveTarget && pressedButton == ButtonType.INTERACTION -> btnFillPressed
                m.isInteractionMode -> btnFillInteractionActive
                else -> btnFillInactive
            },
            strokePaint = if (m.isInteractionMode) null else btnStrokeInactive,
            icon = iconInteraction,
            iconTint = if (m.isInteractionMode) 0xFF04151C.toInt() else 0xFFE2E8F0.toInt()
        )

        drawHeaderButton(
            canvas = canvas,
            rect = btnRectLabel,
            fillPaint = when {
                isActiveTarget && pressedButton == ButtonType.LABEL -> btnFillPressed
                m.labelsVisible -> btnFillLabelActive
                else -> btnFillInactive
            },
            strokePaint = if (m.labelsVisible) null else btnStrokeInactive,
            icon = iconLabel,
            iconTint = if (m.labelsVisible) 0xFF1F1200.toInt() else 0xFFE2E8F0.toInt()
        )

        drawHeaderButton(
            canvas = canvas,
            rect = btnRectClose,
            fillPaint = if (isActiveTarget && pressedButton == ButtonType.CLOSE) btnFillPressed else btnFillClose,
            strokePaint = btnStrokeClose,
            icon = iconClose,
            iconTint = 0xFFFCA5A5.toInt()
        )

        // 5. Color dot + model title + part-count subtitle neatly ellipsized.
        val dotCx = left + 11f * density
        val headerMidY = (top + headerBottom) * 0.5f + 1f * density
        accentBarPaint.color = accent
        canvas.drawCircle(dotCx, headerMidY, accentDotRadiusPx, accentBarPaint)

        val textStartX = dotCx + accentDotRadiusPx + 6f * density
        val titleMaxW = (btnRectInteraction.left - textStartX - 6f * density).coerceAtLeast(0f)
        if (titleMaxW > 14f * density) {
            val ellipsized = TextUtils.ellipsize(
                m.spec.displayName,
                titlePaint,
                titleMaxW,
                TextUtils.TruncateAt.END
            )
            if (titleMaxW > 52f * density && m.labels.isNotEmpty()) {
                val titleBaseline = headerMidY - 2f * density
                canvas.drawText(ellipsized, 0, ellipsized.length, textStartX, titleBaseline, titlePaint)
                val subText = if (m.labelsVisible) {
                    "${m.labels.size} labels on"
                } else {
                    "${m.labels.size} parts"
                }
                val subBaseline = titleBaseline + (subtitleFontMetrics.descent - subtitleFontMetrics.ascent) + 0.5f * density
                canvas.drawText(subText, textStartX, subBaseline, subtitlePaint)
            } else {
                val baseline = headerMidY - (titleFontMetrics.ascent + titleFontMetrics.descent) * 0.5f
                canvas.drawText(ellipsized, 0, ellipsized.length, textStartX, baseline, titlePaint)
            }
        }

        // 6. Outer border frame (glowing cyan in Interaction mode, crisp slate/focused in Normal mode).
        if (m.isInteractionMode) {
            val halfGlow = borderGlowPaint.strokeWidth * 0.5f
            tmpRect.set(left + halfGlow, top + halfGlow, right - halfGlow, bottom - halfGlow)
            canvas.drawRect(tmpRect, borderGlowPaint)
        }
        val borderPaint = when {
            m.isInteractionMode -> borderPaintActive
            isFocused -> borderPaintFocused
            else -> borderPaintNormal
        }
        val halfStroke = borderPaint.strokeWidth * 0.5f
        tmpRect.set(left + halfStroke, top + halfStroke, right - halfStroke, bottom - halfStroke)
        canvas.drawRect(tmpRect, borderPaint)
    }

    private fun drawHeaderButton(
        canvas: Canvas,
        rect: RectF,
        fillPaint: Paint,
        strokePaint: Paint?,
        icon: Drawable?,
        iconTint: Int
    ) {
        val radius = rect.height() * 0.5f
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        if (strokePaint != null) {
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
        }
        if (icon != null) {
            val halfIcon = (iconSizePx * 0.5f).toInt()
            val cx = rect.centerX().toInt()
            val cy = rect.centerY().toInt()
            icon.setTint(iconTint)
            icon.setBounds(cx - halfIcon, cy - halfIcon, cx + halfIcon, cy + halfIcon)
            icon.draw(canvas)
        }
    }

    private fun drawResizeGrips(canvas: Canvas, left: Float, bottom: Float, right: Float, color: Int) {
        gripPaint.color = (color and 0x00FFFFFF) or 0xCC000000.toInt()
        val rx = right - gripInsetPx
        val ry = bottom - gripInsetPx
        gripPaint.strokeWidth = 2.6f * density
        canvas.drawLine(rx - gripLengthPx, ry, rx, ry, gripPaint)
        canvas.drawLine(rx, ry - gripLengthPx, rx, ry, gripPaint)

        gripPaint.strokeWidth = 1.6f * density
        gripPaint.color = (color and 0x00FFFFFF) or 0x66000000.toInt()
        val lx = left + gripInsetPx
        canvas.drawLine(lx, ry, lx + gripLengthPx * 0.7f, ry, gripPaint)
        canvas.drawLine(lx, ry - gripLengthPx * 0.7f, lx, ry, gripPaint)
        gripPaint.strokeWidth = 2f * density
    }

    private fun drawLabels(
        canvas: Canvas,
        m: ModelInstance,
        vpLeft: Float,
        vpTop: Float,
        vpRight: Float,
        vpBottom: Float,
        accentColor: Int
    ) {
        val labels = m.labels
        val count = labels.size
        if (leftIndices.size < count) leftIndices = IntArray(count)
        if (rightIndices.size < count) rightIndices = IntArray(count)

        val vpCenterX = (vpLeft + vpRight) * 0.5f
        val vpCenterY = (vpTop + vpBottom) * 0.5f
        val pillH = (labelFontMetrics.descent - labelFontMetrics.ascent) + labelPadVPx * 2f
        val minY = vpTop + labelEdgeMarginPx
        val maxY = vpBottom - labelEdgeMarginPx
        val minX = vpLeft + labelEdgeMarginPx
        val maxX = vpRight - labelEdgeMarginPx
        val maxPillW = (vpRight - vpLeft - labelEdgeMarginPx * 2f).coerceAtLeast(32f * density)

        var leftCount = 0
        var rightCount = 0

        for (i in 0 until count) {
            val anchor = labels[i]
            if (!anchor.visible) continue
            if (anchor.screenX < vpLeft - 24f || anchor.screenX > vpRight + 24f ||
                anchor.screenY < vpTop - 24f || anchor.screenY > vpBottom + 24f
            ) {
                continue
            }

            if (anchor.textWidth <= 0f) {
                anchor.textWidth = labelTextPaint.measureText(anchor.text)
            }
            val pillW = min(anchor.textWidth + labelPadHPx * 2f, maxPillW)

            val onRight = anchor.screenX >= vpCenterX
            val dirY = if (anchor.screenY >= vpCenterY) 1f else -1f
            val targetCy = MathUtils.clamp(
                anchor.screenY + dirY * 6f * density,
                minY + pillH * 0.5f,
                maxY - pillH * 0.5f
            )

            val pLeft: Float
            val pRight: Float
            if (onRight) {
                pLeft = MathUtils.clamp(anchor.screenX + labelOffsetPx, minX, max(minX, maxX - pillW))
                pRight = pLeft + pillW
                rightIndices[rightCount++] = i
            } else {
                pRight = MathUtils.clamp(anchor.screenX - labelOffsetPx, min(maxX, minX + pillW), maxX)
                pLeft = pRight - pillW
                leftIndices[leftCount++] = i
            }

            anchor.pillLeft = pLeft
            anchor.pillRight = pRight
            anchor.pillTop = targetCy - pillH * 0.5f
            anchor.pillBottom = targetCy + pillH * 0.5f
            anchor.labelCenterX = (pLeft + pRight) * 0.5f
            anchor.labelCenterY = targetCy
        }

        resolveVerticalCollisions(labels, leftIndices, leftCount, pillH, minY, maxY)
        resolveVerticalCollisions(labels, rightIndices, rightCount, pillH, minY, maxY)

        connectorLinePaint.color = (accentColor and 0x00FFFFFF) or 0xDD000000.toInt()
        anchorDotPaint.color = accentColor
        labelBorderPaint.color = (accentColor and 0x00FFFFFF) or 0xAA000000.toInt()

        for (i in 0 until leftCount) {
            drawElbowConnectorAndDot(canvas, labels[leftIndices[i]], isRight = false)
        }
        for (i in 0 until rightCount) {
            drawElbowConnectorAndDot(canvas, labels[rightIndices[i]], isRight = true)
        }

        val cornerR = pillH * 0.5f
        for (i in 0 until leftCount) {
            drawLabelPill(canvas, labels[leftIndices[i]], cornerR)
        }
        for (i in 0 until rightCount) {
            drawLabelPill(canvas, labels[rightIndices[i]], cornerR)
        }
    }

    private fun resolveVerticalCollisions(
        labels: List<LabelAnchor>,
        indices: IntArray,
        count: Int,
        pillH: Float,
        minY: Float,
        maxY: Float
    ) {
        if (count <= 1) return
        for (i in 1 until count) {
            val keyIdx = indices[i]
            val keyY = labels[keyIdx].labelCenterY
            var j = i - 1
            while (j >= 0 && labels[indices[j]].labelCenterY > keyY) {
                indices[j + 1] = indices[j]
                j--
            }
            indices[j + 1] = keyIdx
        }

        val minStep = pillH + labelGapPx
        for (i in 1 until count) {
            val prev = labels[indices[i - 1]]
            val curr = labels[indices[i]]
            val minAllowed = prev.labelCenterY + minStep
            if (curr.labelCenterY < minAllowed) {
                curr.labelCenterY = minAllowed
            }
        }
        val last = labels[indices[count - 1]]
        val maxCenterY = max(minY + pillH * 0.5f, maxY - pillH * 0.5f)
        if (last.labelCenterY > maxCenterY) {
            last.labelCenterY = maxCenterY
            for (i in count - 2 downTo 0) {
                val next = labels[indices[i + 1]]
                val curr = labels[indices[i]]
                val maxAllowed = next.labelCenterY - minStep
                if (curr.labelCenterY > maxAllowed) {
                    curr.labelCenterY = maxAllowed
                }
            }
        }
        val minCenterY = minY + pillH * 0.5f
        for (i in 0 until count) {
            val a = labels[indices[i]]
            val cy = MathUtils.clamp(a.labelCenterY, minCenterY, maxCenterY)
            a.labelCenterY = cy
            a.pillTop = cy - pillH * 0.5f
            a.pillBottom = cy + pillH * 0.5f
        }
    }

    /**
     * Draws a crisp CAD-style elbowed leader line (anchor -> angled knee -> horizontal shelf -> pill)
     * plus a ringed anchor dot glued directly on the projected 3D node position.
     */
    private fun drawElbowConnectorAndDot(
        canvas: Canvas,
        anchor: LabelAnchor,
        isRight: Boolean
    ) {
        val edgeX = if (isRight) anchor.pillLeft else anchor.pillRight
        val edgeY = anchor.labelCenterY
        val kneeX = if (isRight) {
            max(anchor.screenX, edgeX - labelShelfPx)
        } else {
            min(anchor.screenX, edgeX + labelShelfPx)
        }

        leaderPath.reset()
        leaderPath.moveTo(anchor.screenX, anchor.screenY)
        leaderPath.lineTo(kneeX, edgeY)
        leaderPath.lineTo(edgeX, edgeY)

        canvas.drawPath(leaderPath, connectorHaloPaint)
        canvas.drawPath(leaderPath, connectorLinePaint)

        canvas.drawCircle(anchor.screenX, anchor.screenY, anchorDotRadiusPx + 1.4f * density, anchorHaloPaint)
        canvas.drawCircle(anchor.screenX, anchor.screenY, anchorDotRadiusPx, anchorDotPaint)
    }

    private fun drawLabelPill(
        canvas: Canvas,
        anchor: LabelAnchor,
        cornerR: Float
    ) {
        tmpRect.set(anchor.pillLeft, anchor.pillTop, anchor.pillRight, anchor.pillBottom)
        canvas.drawRoundRect(tmpRect, cornerR, cornerR, labelBgPaint)
        canvas.drawRoundRect(tmpRect, cornerR, cornerR, labelBorderPaint)

        val maxTextW = (anchor.pillRight - anchor.pillLeft - labelPadHPx * 2f).coerceAtLeast(8f * density)
        val drawText = if (anchor.textWidth > maxTextW) {
            val countChars = labelTextPaint.breakText(anchor.text, true, maxTextW, null)
            if (countChars < anchor.text.length && countChars > 1) {
                anchor.text.substring(0, countChars - 1) + "…"
            } else {
                anchor.text
            }
        } else {
            anchor.text
        }
        val baseline = anchor.labelCenterY - (labelFontMetrics.ascent + labelFontMetrics.descent) * 0.5f
        canvas.drawText(drawText, anchor.pillLeft + labelPadHPx, baseline, labelTextPaint)
    }

    // endregion

    // region Touch & Strict Mode Separation

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val tx = event.x
                val ty = event.y
                val target = findTopModelAt(tx, ty) ?: return false

                activeModel = target
                activePointerId = event.getPointerId(0)
                downX = tx
                downY = ty
                lastX = tx
                lastY = ty
                totalDragDist = 0f

                listener?.onBringToFront(target)

                val btn = hitTestHeaderButton(target, tx, ty)
                gestureState = when {
                    btn != ButtonType.NONE -> {
                        pressedButton = btn
                        invalidate()
                        GestureState.BUTTON_PRESS
                    }
                    !target.isInteractionMode && isInBottomRightResizeCorner(target, tx, ty) -> {
                        pressedButton = ButtonType.NONE
                        GestureState.CORNER_RESIZE
                    }
                    else -> {
                        pressedButton = ButtonType.NONE
                        GestureState.SINGLE_DRAG
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val target = activeModel ?: return false
                if (event.pointerCount >= 2 && gestureState != GestureState.BUTTON_PRESS) {
                    val span = computePinchSpan(event)
                    if (span > 1f) {
                        lastPinchSpan = span
                        gestureState = GestureState.PINCH
                    }
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val target = activeModel ?: return false
                when (gestureState) {
                    GestureState.BUTTON_PRESS -> {
                        val moveDist = hypot(event.x - downX, event.y - downY)
                        if (moveDist > touchSlop * 1.6f) {
                            pressedButton = ButtonType.NONE
                            gestureState = GestureState.NONE
                            invalidate()
                        }
                    }

                    GestureState.SINGLE_DRAG -> {
                        val pIdx = event.findPointerIndex(activePointerId)
                        if (pIdx >= 0) {
                            val cx = event.getX(pIdx)
                            val cy = event.getY(pIdx)
                            val dx = cx - lastX
                            val dy = cy - lastY
                            lastX = cx
                            lastY = cy
                            totalDragDist += hypot(dx, dy)

                            if (target.isInteractionMode) {
                                // Interaction mode: 1-finger drag rotates 3D model ONLY.
                                target.orbit.rotateBy(dx * rotationDegPerPx, dy * rotationDegPerPx)
                                target.transformDirty = true
                            } else {
                                // Normal mode: 1-finger drag moves container ONLY.
                                moveContainerBy(target, dx, dy)
                            }
                            listener?.onTransformChanged()
                            invalidate()
                        }
                    }

                    GestureState.CORNER_RESIZE -> {
                        val pIdx = event.findPointerIndex(activePointerId)
                        if (pIdx >= 0 && !target.isInteractionMode) {
                            val cx = event.getX(pIdx)
                            val cy = event.getY(pIdx)
                            val dx = cx - lastX
                            val dy = cy - lastY
                            lastX = cx
                            lastY = cy
                            resizeContainerFromCorner(target, dx, dy)
                            listener?.onTransformChanged()
                            invalidate()
                        }
                    }

                    GestureState.PINCH -> {
                        if (event.pointerCount >= 2) {
                            val span = computePinchSpan(event)
                            if (lastPinchSpan > 1f && span > 1f) {
                                val factor = MathUtils.clamp(span / lastPinchSpan, 0.7f, 1.4f)
                                if (target.isInteractionMode) {
                                    // Interaction mode: 2-finger pinch zooms 3D model ONLY.
                                    target.orbit.zoomBy(factor)
                                    target.transformDirty = true
                                } else {
                                    // Normal mode: 2-finger pinch resizes container ONLY.
                                    resizeContainerBy(target, factor)
                                }
                                listener?.onTransformChanged()
                                invalidate()
                            }
                            lastPinchSpan = span
                        }
                    }

                    GestureState.LOCKED_AFTER_PINCH, GestureState.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (gestureState == GestureState.PINCH && event.pointerCount <= 2) {
                    gestureState = GestureState.LOCKED_AFTER_PINCH
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val target = activeModel
                if (target != null) {
                    when (gestureState) {
                        GestureState.BUTTON_PRESS -> {
                            val releaseBtn = hitTestHeaderButton(target, event.x, event.y)
                            if (releaseBtn == pressedButton) {
                                when (releaseBtn) {
                                    ButtonType.INTERACTION -> listener?.onToggleInteraction(target)
                                    ButtonType.LABEL -> listener?.onToggleLabels(target)
                                    ButtonType.CLOSE -> listener?.onCloseModel(target)
                                    ButtonType.NONE -> Unit
                                }
                            }
                        }

                        GestureState.SINGLE_DRAG -> {
                            // Double-tap in Interaction mode resets 3D orbit & zoom only.
                            if (target.isInteractionMode && totalDragDist < touchSlop && event.y > target.y + headerHeightPx) {
                                val now = SystemClock.uptimeMillis()
                                val dt = now - lastTapTimeMs
                                val dist = hypot(event.x - lastTapX, event.y - lastTapY)
                                if (lastTapModelId == target.instanceId && dt in 40L..doubleTapTimeoutMs && dist < 44f * density) {
                                    listener?.onResetOrbit(target)
                                    lastTapTimeMs = 0L
                                } else {
                                    lastTapTimeMs = now
                                    lastTapX = event.x
                                    lastTapY = event.y
                                    lastTapModelId = target.instanceId
                                }
                            }
                        }

                        else -> Unit
                    }
                }
                resetGesture()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                resetGesture()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun resetGesture() {
        gestureState = GestureState.NONE
        activeModel = null
        pressedButton = ButtonType.NONE
        activePointerId = MotionEvent.INVALID_POINTER_ID
        lastPinchSpan = 0f
        totalDragDist = 0f
        invalidate()
    }

    private fun moveContainerBy(m: ModelInstance, dx: Float, dy: Float) {
        val effRight = if (safeRight > safeLeft) safeRight else width.toFloat()
        val effBottom = if (safeBottom > safeTop) safeBottom else height.toFloat()
        m.x = MathUtils.clamp(m.x + dx, safeLeft, max(safeLeft, effRight - m.width))
        m.y = MathUtils.clamp(m.y + dy, safeTop, max(safeTop, effBottom - m.height))
        m.isExpanded = false
        m.viewportDirty = true
    }

    private fun resizeContainerFromCorner(m: ModelInstance, dx: Float, dy: Float) {
        val effRight = if (safeRight > safeLeft) safeRight else width.toFloat()
        val effBottom = if (safeBottom > safeTop) safeBottom else height.toFloat()
        val maxW = max(minContainerWidthPx, effRight - m.x)
        val maxH = max(minContainerHeightPx, effBottom - m.y)
        m.width = MathUtils.clamp(m.width + dx, minContainerWidthPx, maxW)
        m.height = MathUtils.clamp(m.height + dy, minContainerHeightPx, maxH)
        m.isExpanded = false
        m.viewportDirty = true
    }

    fun stepResize(m: ModelInstance, scaleFactor: Float) {
        resizeContainerBy(m, scaleFactor)
        m.isExpanded = false
        listener?.onTransformChanged()
        invalidate()
    }

    fun toggleExpand(m: ModelInstance, bottomReservePx: Float) {
        val effRight = if (safeRight > safeLeft) safeRight else width.toFloat()
        val effBottom = (if (safeBottom > safeTop) safeBottom else height.toFloat()) - bottomReservePx
        val pad = 8f * density
        val targetLeft = safeLeft + pad
        val targetTop = safeTop + pad * 0.5f
        val targetW = max(minContainerWidthPx, effRight - targetLeft - pad)
        val targetH = max(minContainerHeightPx, effBottom - targetTop)

        if (!m.isExpanded) {
            m.savedX = m.x
            m.savedY = m.y
            m.savedWidth = m.width
            m.savedHeight = m.height
            m.x = targetLeft
            m.y = targetTop
            m.width = targetW
            m.height = targetH
            m.isExpanded = true
        } else {
            m.x = MathUtils.clamp(m.savedX, safeLeft, max(safeLeft, effRight - minContainerWidthPx))
            m.y = MathUtils.clamp(m.savedY, safeTop, max(safeTop, effBottom - minContainerHeightPx))
            m.width = MathUtils.clamp(m.savedWidth, minContainerWidthPx, max(minContainerWidthPx, effRight - m.x))
            m.height = MathUtils.clamp(m.savedHeight, minContainerHeightPx, max(minContainerHeightPx, effBottom - m.y))
            m.isExpanded = false
        }
        m.viewportDirty = true
        listener?.onTransformChanged()
        invalidate()
    }

    private fun isInBottomRightResizeCorner(m: ModelInstance, x: Float, y: Float): Boolean {
        val right = m.x + m.width
        val bottom = m.y + m.height
        return x >= right - cornerHitSizePx && x <= right &&
            y >= bottom - cornerHitSizePx && y <= bottom
    }

    private fun resizeContainerBy(m: ModelInstance, scaleFactor: Float) {
        val effRight = if (safeRight > safeLeft) safeRight else width.toFloat()
        val effBottom = if (safeBottom > safeTop) safeBottom else height.toFloat()
        val maxW = max(minContainerWidthPx, effRight - safeLeft)
        val maxH = max(minContainerHeightPx, effBottom - safeTop)

        val centerX = m.x + m.width * 0.5f
        val centerY = m.y + m.height * 0.5f

        val newW = MathUtils.clamp(m.width * scaleFactor, minContainerWidthPx, maxW)
        val newH = MathUtils.clamp(m.height * scaleFactor, minContainerHeightPx, maxH)

        m.width = newW
        m.height = newH
        m.x = MathUtils.clamp(centerX - newW * 0.5f, safeLeft, max(safeLeft, effRight - newW))
        m.y = MathUtils.clamp(centerY - newH * 0.5f, safeTop, max(safeTop, effBottom - newH))
        m.isExpanded = false
        m.viewportDirty = true
    }

    private fun computePinchSpan(event: MotionEvent): Float {
        val dx = event.getX(0) - event.getX(1)
        val dy = event.getY(0) - event.getY(1)
        return hypot(dx, dy)
    }

    private fun findTopModelAt(x: Float, y: Float): ModelInstance? {
        for (i in models.lastIndex downTo 0) {
            val m = models[i]
            if (x >= m.x && x <= m.x + m.width && y >= m.y && y <= m.y + m.height) {
                return m
            }
        }
        return null
    }

    private fun computeButtonRects(m: ModelInstance) {
        val btnTop = m.y + (headerHeightPx - btnSizePx) * 0.5f + 1f * density
        val btnBottom = btnTop + btnSizePx

        val closeRight = m.x + m.width - btnPaddingEndPx
        btnRectClose.set(closeRight - btnSizePx, btnTop, closeRight, btnBottom)

        val labelRight = btnRectClose.left - btnGapPx
        btnRectLabel.set(labelRight - btnSizePx, btnTop, labelRight, btnBottom)

        val interactionRight = btnRectLabel.left - btnGapPx
        btnRectInteraction.set(interactionRight - btnSizePx, btnTop, interactionRight, btnBottom)
    }

    private fun hitTestHeaderButton(m: ModelInstance, x: Float, y: Float): ButtonType {
        if (y < m.y || y > m.y + headerHeightPx + 4f * density) return ButtonType.NONE
        computeButtonRects(m)
        val halfGap = btnGapPx * 0.5f
        return when {
            x >= btnRectClose.left - halfGap && x <= btnRectClose.right + btnPaddingEndPx -> ButtonType.CLOSE
            x >= btnRectLabel.left - halfGap && x <= btnRectLabel.right + halfGap -> ButtonType.LABEL
            x >= btnRectInteraction.left - halfGap && x <= btnRectInteraction.right + halfGap -> ButtonType.INTERACTION
            else -> ButtonType.NONE
        }
    }

    // endregion
}
