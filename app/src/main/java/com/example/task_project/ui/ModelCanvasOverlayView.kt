package com.example.task_project.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.example.task_project.R
import com.example.task_project.model.ModelInstance
import com.example.task_project.render.MathUtils
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Single lightweight overlay view placed directly on top of the shared SurfaceView.
 *
 * Drawing all container chrome, the three always-visible buttons, and all 2D part
 * labels on one Canvas avoids inflating dozens of nested Android Views and eliminates
 * measure/layout passes during drags, resizes, rotations, and zooms.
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
        fun onTransformChanged()
    }

    private enum class GestureState {
        NONE,
        BUTTON_PRESS,
        SINGLE_DRAG,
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
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // Dimension constants in pixels.
    val headerHeightPx: Float = 38f * density
    val minContainerWidthPx: Float = 160f * density
    val minContainerHeightPx: Float = 165f * density
    private val btnSizePx: Float = 28f * density
    private val btnGapPx: Float = 5f * density
    private val btnPaddingEndPx: Float = 6f * density
    private val iconSizePx: Float = 16f * density
    private val borderWidthNormalPx: Float = 1.5f * density
    private val borderWidthActivePx: Float = 2.0f * density
    private val gripLengthPx: Float = 12f * density
    private val gripInsetPx: Float = 5f * density
    private val labelPadHPx: Float = 6f * density
    private val labelPadVPx: Float = 3f * density
    private val labelOffsetPx: Float = 22f * density
    private val labelGapPx: Float = 4f * density
    private val anchorDotRadiusPx: Float = 3.2f * density
    private val labelEdgeMarginPx: Float = 6f * density
    private val badgePadHPx: Float = 8f * density
    private val badgePadVPx: Float = 3f * density
    private val badgeBottomMarginPx: Float = 8f * density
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
    private val headerPaintNormal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E6182234")
    }
    private val headerPaintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EE0B2A36")
    }
    private val headerDividerPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#33FFFFFF")
    }
    private val borderPaintNormal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthNormalPx
        color = Color.parseColor("#6664748B")
    }
    private val borderPaintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthActivePx
        color = Color.parseColor("#FF22D3EE")
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#AA94A3B8")
    }
    private val btnFillInactive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#33FFFFFF")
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
        color = Color.parseColor("#38EF4444")
    }
    private val btnFillPressed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#66FFFFFF")
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF1F5F9")
        textSize = 11.5f * scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CC083344")
    }
    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#AA22D3EE")
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF67E8F9")
        textSize = 9.5f * scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E60B1220")
    }
    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#9938BDF8")
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF8FAFC")
        textSize = 10f * scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val connectorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#AA020617")
    }
    private val connectorLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#EE38BDF8")
    }
    private val anchorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#DD020617")
    }
    private val anchorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFF59E0B")
    }

    // Pre-allocated scratch rects & index buffers for zero-alloc onDraw/layout.
    private val tmpRect = RectF()
    private val btnRectInteraction = RectF()
    private val btnRectLabel = RectF()
    private val btnRectClose = RectF()
    private val labelFontMetrics = Paint.FontMetrics()
    private val titleFontMetrics = Paint.FontMetrics()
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
        badgeTextPaint.getFontMetrics(badgeFontMetrics)

        for (i in models.indices) {
            val m = models[i]
            drawModelContainer(canvas, m)
        }
    }

    private fun drawModelContainer(canvas: Canvas, m: ModelInstance) {
        val left = m.x
        val top = m.y
        val right = m.x + m.width
        val bottom = m.y + m.height
        val headerBottom = top + headerHeightPx

        // 1. Draw part labels clipped strictly to the 3D viewport below the header bar.
        if (m.labelsVisible && m.labels.isNotEmpty()) {
            canvas.save()
            canvas.clipRect(left, headerBottom, right, bottom)
            drawLabels(canvas, m, left, headerBottom, right, bottom)
            canvas.restore()
        }

        // 2. Subtle mode cue badge in Interaction mode.
        if (m.isInteractionMode) {
            val badgeText = "3D ROTATE · ZOOM"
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
            // Subtle bottom-left and bottom-right corner brackets cue pinch-to-resize in Normal mode.
            drawResizeGrips(canvas, left, bottom, right)
        }

        // 3. Draw header bar.
        canvas.drawRect(
            left,
            top,
            right,
            headerBottom,
            if (m.isInteractionMode) headerPaintActive else headerPaintNormal
        )
        canvas.drawLine(left, headerBottom, right, headerBottom, headerDividerPaint)

        // 4. Compute & draw the 3 always-visible header buttons.
        computeButtonRects(m)
        val isActiveTarget = activeModel === m && gestureState == GestureState.BUTTON_PRESS

        // Interaction toggle button
        drawHeaderButton(
            canvas = canvas,
            rect = btnRectInteraction,
            fillPaint = when {
                isActiveTarget && pressedButton == ButtonType.INTERACTION -> btnFillPressed
                m.isInteractionMode -> btnFillInteractionActive
                else -> btnFillInactive
            },
            icon = iconInteraction,
            iconTint = if (m.isInteractionMode) Color.parseColor("#FF04151C") else Color.parseColor("#FFE2E8F0")
        )

        // Label toggle button
        drawHeaderButton(
            canvas = canvas,
            rect = btnRectLabel,
            fillPaint = when {
                isActiveTarget && pressedButton == ButtonType.LABEL -> btnFillPressed
                m.labelsVisible -> btnFillLabelActive
                else -> btnFillInactive
            },
            icon = iconLabel,
            iconTint = if (m.labelsVisible) Color.parseColor("#FF1F1200") else Color.parseColor("#FFE2E8F0")
        )

        // Close button
        drawHeaderButton(
            canvas = canvas,
            rect = btnRectClose,
            fillPaint = if (isActiveTarget && pressedButton == ButtonType.CLOSE) btnFillPressed else btnFillClose,
            icon = iconClose,
            iconTint = Color.parseColor("#FFFCA5A5")
        )

        // 5. Draw model title ellipsized neatly to the left of the buttons.
        val titleMaxW = (btnRectInteraction.left - (left + 10f * density) - 6f * density).coerceAtLeast(0f)
        if (titleMaxW > 12f * density) {
            val ellipsized = TextUtils.ellipsize(
                m.spec.displayName,
                titlePaint,
                titleMaxW,
                TextUtils.TruncateAt.END
            )
            val baseline = (top + headerBottom) * 0.5f - (titleFontMetrics.ascent + titleFontMetrics.descent) * 0.5f
            canvas.drawText(ellipsized, 0, ellipsized.length, left + 10f * density, baseline, titlePaint)
        }

        // 6. Outer border frame.
        val borderPaint = if (m.isInteractionMode) borderPaintActive else borderPaintNormal
        val halfStroke = borderPaint.strokeWidth * 0.5f
        tmpRect.set(left + halfStroke, top + halfStroke, right - halfStroke, bottom - halfStroke)
        canvas.drawRect(tmpRect, borderPaint)
    }

    private fun drawHeaderButton(
        canvas: Canvas,
        rect: RectF,
        fillPaint: Paint,
        icon: Drawable?,
        iconTint: Int
    ) {
        val radius = rect.height() * 0.5f
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        if (icon != null) {
            val halfIcon = (iconSizePx * 0.5f).toInt()
            val cx = rect.centerX().toInt()
            val cy = rect.centerY().toInt()
            icon.setTint(iconTint)
            icon.setBounds(cx - halfIcon, cy - halfIcon, cx + halfIcon, cy + halfIcon)
            icon.draw(canvas)
        }
    }

    private fun drawResizeGrips(canvas: Canvas, left: Float, bottom: Float, right: Float) {
        val rx = right - gripInsetPx
        val ry = bottom - gripInsetPx
        canvas.drawLine(rx - gripLengthPx, ry, rx, ry, gripPaint)
        canvas.drawLine(rx, ry - gripLengthPx, rx, ry, gripPaint)

        val lx = left + gripInsetPx
        canvas.drawLine(lx, ry, lx + gripLengthPx, ry, gripPaint)
        canvas.drawLine(lx, ry - gripLengthPx, lx, ry, gripPaint)
    }

    private fun drawLabels(
        canvas: Canvas,
        m: ModelInstance,
        vpLeft: Float,
        vpTop: Float,
        vpRight: Float,
        vpBottom: Float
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
            // Skip anchors wildly outside the viewport.
            if (anchor.screenX < vpLeft - 24f || anchor.screenX > vpRight + 24f ||
                anchor.screenY < vpTop - 24f || anchor.screenY > vpBottom + 24f
            ) {
                continue
            }

            if (anchor.textWidth <= 0f) {
                anchor.textWidth = labelTextPaint.measureText(anchor.text)
            }
            val pillW = min(anchor.textWidth + labelPadHPx * 2f, maxPillW)

            // Push pill radially away from viewport center so the connector line reads clearly.
            val onRight = anchor.screenX >= vpCenterX
            var dy = anchor.screenY - vpCenterY
            val dirY = if (dy >= 0f) 1f else -1f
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

        // Prevent overlapping pills on each half with a tiny allocation-free insertion sort + push.
        resolveVerticalCollisions(labels, leftIndices, leftCount, pillH, minY, maxY)
        resolveVerticalCollisions(labels, rightIndices, rightCount, pillH, minY, maxY)

        // Draw connector lines & anchor dots first so pills sit crisply on top.
        for (i in 0 until leftCount) {
            drawConnectorAndDot(canvas, labels[leftIndices[i]], isRight = false)
        }
        for (i in 0 until rightCount) {
            drawConnectorAndDot(canvas, labels[rightIndices[i]], isRight = true)
        }

        // Draw pills & text.
        val cornerR = pillH * 0.5f
        for (i in 0 until leftCount) {
            drawLabelPill(canvas, labels[leftIndices[i]], cornerR)
        }
        for (i in 0 until rightCount) {
            drawLabelPill(canvas, labels[rightIndices[i]], cornerR)
        }
    }

    private fun resolveVerticalCollisions(
        labels: List<com.example.task_project.model.LabelAnchor>,
        indices: IntArray,
        count: Int,
        pillH: Float,
        minY: Float,
        maxY: Float
    ) {
        if (count <= 1) return
        // Insertion sort by target center Y (n <= 12 -> blazing fast, zero allocation).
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
        // Forward push down.
        for (i in 1 until count) {
            val prev = labels[indices[i - 1]]
            val curr = labels[indices[i]]
            val minAllowed = prev.labelCenterY + minStep
            if (curr.labelCenterY < minAllowed) {
                curr.labelCenterY = minAllowed
            }
        }
        // Clamp bottom & push back up.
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
        // Sync pillTop / pillBottom.
        val minCenterY = minY + pillH * 0.5f
        for (i in 0 until count) {
            val a = labels[indices[i]]
            val cy = MathUtils.clamp(a.labelCenterY, minCenterY, maxCenterY)
            a.labelCenterY = cy
            a.pillTop = cy - pillH * 0.5f
            a.pillBottom = cy + pillH * 0.5f
        }
    }

    private fun drawConnectorAndDot(
        canvas: Canvas,
        anchor: com.example.task_project.model.LabelAnchor,
        isRight: Boolean
    ) {
        val edgeX = if (isRight) anchor.pillLeft else anchor.pillRight
        val edgeY = anchor.labelCenterY
        canvas.drawLine(anchor.screenX, anchor.screenY, edgeX, edgeY, connectorHaloPaint)
        canvas.drawLine(anchor.screenX, anchor.screenY, edgeX, edgeY, connectorLinePaint)
        canvas.drawCircle(anchor.screenX, anchor.screenY, anchorDotRadiusPx + 1.2f * density, anchorHaloPaint)
        canvas.drawCircle(anchor.screenX, anchor.screenY, anchorDotRadiusPx, anchorDotPaint)
    }

    private fun drawLabelPill(
        canvas: Canvas,
        anchor: com.example.task_project.model.LabelAnchor,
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

                listener?.onBringToFront(target)

                // Hit-test the 3 always-visible header buttons first.
                val btn = hitTestHeaderButton(target, tx, ty)
                if (btn != ButtonType.NONE) {
                    gestureState = GestureState.BUTTON_PRESS
                    pressedButton = btn
                    invalidate()
                } else {
                    gestureState = GestureState.SINGLE_DRAG
                    pressedButton = ButtonType.NONE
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
                            // Keep button canceled if user slid away intentionally.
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
                    // Lock out single-finger continuation to prevent accidental jumps after pinch.
                    gestureState = GestureState.LOCKED_AFTER_PINCH
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val target = activeModel
                if (target != null && gestureState == GestureState.BUTTON_PRESS) {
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
        invalidate()
    }

    private fun moveContainerBy(m: ModelInstance, dx: Float, dy: Float) {
        val effRight = if (safeRight > safeLeft) safeRight else width.toFloat()
        val effBottom = if (safeBottom > safeTop) safeBottom else height.toFloat()
        m.x = MathUtils.clamp(m.x + dx, safeLeft, max(safeLeft, effRight - m.width))
        m.y = MathUtils.clamp(m.y + dy, safeTop, max(safeTop, effBottom - m.height))
        m.viewportDirty = true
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
        val btnTop = m.y + (headerHeightPx - btnSizePx) * 0.5f
        val btnBottom = btnTop + btnSizePx

        val closeRight = m.x + m.width - btnPaddingEndPx
        btnRectClose.set(closeRight - btnSizePx, btnTop, closeRight, btnBottom)

        val labelRight = btnRectClose.left - btnGapPx
        btnRectLabel.set(labelRight - btnSizePx, btnTop, labelRight, btnBottom)

        val interactionRight = btnRectLabel.left - btnGapPx
        btnRectInteraction.set(interactionRight - btnSizePx, btnTop, interactionRight, btnBottom)
    }

    private fun hitTestHeaderButton(m: ModelInstance, x: Float, y: Float): ButtonType {
        // Generous vertical hit slop matching the entire header bar height.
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
