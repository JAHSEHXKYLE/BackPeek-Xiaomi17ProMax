package com.xiaomieyes.rear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pure-black OLED minimalist cute white-eyes renderer for Xiaomi 17 Pro Max rear screen.
 *
 * - IDLE: ONLY two pure white cute rounded eyes with natural blinks & subtle gaze. Zero clutter.
 * - WORKING: Focused busy eyes scanning rhythmically + tiny pure-white bouncing thinking dots.
 * - COMPLETED: Joyful spring-bouncing smiling crescent eyes (^ ^) + delicate pure-white sparkles.
 */
class RearEyesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var mood: EyeMood = EyeMood.IDLE
    private var moodChangedMs: Long = SystemClock.uptimeMillis()
    private var config: EyeConfig = EyeConfig()
    private var safeInsetLeft = 0f
    private var safeInsetTop = 0f
    private var safeInsetRight = 0f
    private var safeInsetBottom = 0f
    private var renderPaused = false
    private var activeSources: List<String> = emptyList()
    private var lastNonEmptySources: List<String> = emptyList()
    private var logoMix = 0f

    private val agyLogoDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(context, R.drawable.ic_logo_antigravity)?.mutate()
    }
    private val codexLogoDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(context, R.drawable.ic_logo_codex)?.mutate()
    }

    // Smooth animation state
    private var lastFrameMs: Long = SystemClock.uptimeMillis()
    private var gazeX = 0f
    private var gazeY = 0f
    private var targetGazeX = 0f
    private var targetGazeY = 0f
    private var nextGazeMs = SystemClock.uptimeMillis() + 3200L

    private var blink = 0f
    private var blinkPhase = 0 // 0=open, 1=closing, 2=opening
    private var blinkProgress = 0f
    private var doubleBlinkQueued = false
    private var nextBlinkMs = SystemClock.uptimeMillis() + 2600L

    private var workMix = 0f
    private var happyMix = 0f
    private var attentionMix = 0f
    private var workStep = 0
    private var nextWorkStepMs = 0L
    private var popEnergy = 0f
    private var questionPop = 0f

    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val overflowTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
        isFakeBoldText = true
    }
    private val tempRect = RectF()
    private val tempPath = Path()

    private val workScanPositions = floatArrayOf(-0.75f, -0.15f, 0.55f, 0.85f, -0.65f, 0.10f, 0.70f)

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = false
    }

    fun setMood(newMood: EyeMood) {
        if (newMood == mood) return
        mood = newMood
        val now = SystemClock.uptimeMillis()
        moodChangedMs = now
        when (newMood) {
            EyeMood.COMPLETED -> {
                popEnergy = 1.0f
                blinkPhase = 0
                blink = 0f
            }
            EyeMood.WORKING -> {
                workStep = 0
                nextWorkStepMs = now
            }
            EyeMood.NEEDS_ACTION -> {
                questionPop = 1.0f
                targetGazeX = 0.24f
                targetGazeY = -0.22f
                blinkPhase = 0
                blink = 0f
            }
            EyeMood.IDLE -> {
                targetGazeX = 0f
                targetGazeY = 0f
                nextGazeMs = now + 3200L
                blinkPhase = 1
                blinkProgress = 0f
                doubleBlinkQueued = false
            }
        }
        postInvalidateOnAnimation()
    }

    fun setEyeConfig(newConfig: EyeConfig) {
        config = newConfig
        postInvalidateOnAnimation()
    }

    fun setActiveSources(sources: List<String>) {
        activeSources = sources
        if (sources.isNotEmpty()) {
            lastNonEmptySources = sources
        }
        postInvalidateOnAnimation()
    }

    fun setSafeCutoutInsets(left: Int, top: Int, right: Int, bottom: Int) {
        safeInsetLeft = left.toFloat().coerceAtLeast(0f)
        safeInsetTop = top.toFloat().coerceAtLeast(0f)
        safeInsetRight = right.toFloat().coerceAtLeast(0f)
        safeInsetBottom = bottom.toFloat().coerceAtLeast(0f)
        postInvalidateOnAnimation()
    }

    fun setRenderPaused(paused: Boolean) {
        if (renderPaused == paused) return
        renderPaused = paused
        if (!paused) {
            lastFrameMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        } else {
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (renderPaused) {
            canvas.drawColor(Color.BLACK)
            return
        }
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
        lastFrameMs = now

        val t = now / 1000f
        val elapsedMood = (now - moodChangedMs) / 1000f

        updateAnimation(now, dt, t, elapsedMood)

        // True OLED pitch black
        canvas.drawColor(Color.BLACK)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) {
            postInvalidateOnAnimation()
            return
        }

        // Automatically center inside the camera-free cutout safe area on Xiaomi 17 Pro Max rear screen
        val safeW = (w - safeInsetLeft - safeInsetRight).coerceAtLeast(w * 0.4f)
        val safeH = (h - safeInsetTop - safeInsetBottom).coerceAtLeast(h * 0.4f)
        val safeCenterX = safeInsetLeft + safeW * 0.5f
        val safeCenterY = safeInsetTop + safeH * 0.5f

        canvas.save()
        val cx = safeCenterX + config.offsetX * safeW
        val cy = safeCenterY + config.offsetY * safeH
        val burnX = if (config.burnInShift) sin(t * 0.045f) * 3.5f else 0f
        val burnY = if (config.burnInShift) cos(t * 0.032f) * 2.5f else 0f

        canvas.translate(cx + burnX, cy + burnY)
        val questionTiltDeg = (6.5f + sin(t * 2.4f) * 1.8f) * attentionMix
        canvas.rotate(config.rotation.toFloat() + questionTiltDeg)

        val baseUnit = min(safeW, safeH) * 0.36f * config.scale
        val eyeBaseW = baseUnit * 0.72f
        val eyeBaseH = baseUnit * 0.94f
        val gap = baseUnit * 1.18f * config.eyeGap

        // Keep eyes crisp white; allow gentle dim only if user dials brightness low
        val alphaFloat = (0.35f + config.brightness * 0.65f).coerceIn(0.25f, 1.0f)

        val idleBreathY = sin(t * 1.55f) * baseUnit * 0.018f * (1f - workMix) * (1f - happyMix) * (1f - attentionMix)
        val workBobY = abs(sin(t * 7.8f)) * (-baseUnit * 0.045f) * workMix
        val workSquash = sin(t * 7.8f) * 0.045f * workMix

        val happyWave = max(0f, sin(elapsedMood * 5.2f)) * exp(-elapsedMood * 0.28f)
        val happyBounceY = (-baseUnit * 0.14f * happyWave - baseUnit * 0.08f * popEnergy) * happyMix
        val happyScale = 1f + (0.11f * popEnergy + 0.05f * happyWave) * happyMix

        val gazePxX = gazeX * baseUnit * 0.24f
        val gazePxY = gazeY * baseUnit * 0.14f

        val blinkScaleY = lerp(1.0f, 0.06f, blink)
        val blinkScaleX = lerp(1.0f, 1.10f, blink)

        val leftParallax = 1f + (-gazeX).coerceIn(-0.3f, 0.3f) * 0.07f
        val rightParallax = 1f + gazeX.coerceIn(-0.3f, 0.3f) * 0.07f
        val leftScaleW = leftParallax * lerp(1f, 1.08f, attentionMix)
        val leftScaleH = leftParallax * lerp(1f, 1.15f, attentionMix)
        val rightScaleW = rightParallax * lerp(1f, 1.03f, attentionMix)
        val rightScaleH = rightParallax * lerp(1f, 0.72f, attentionMix)

        val leftX = -gap * 0.5f + gazePxX
        val rightX = gap * 0.5f + gazePxX
        val attentionBob = sin(t * 3.0f) * baseUnit * 0.032f * attentionMix
        val commonY = gazePxY + idleBreathY + workBobY + happyBounceY + attentionBob
        val leftEyeY = commonY - baseUnit * 0.085f * attentionMix
        val rightEyeY = commonY + baseUnit * 0.06f * attentionMix

        val curW = eyeBaseW * blinkScaleX * (1f + workSquash) * happyScale
        val curH = eyeBaseH * lerp(1.0f, 0.80f, workMix) * blinkScaleY * (1f - workSquash * 0.8f) * happyScale
        val radius = min(curW, curH) * 0.48f
        val slantLeft = workMix * 0.65f
        val slantRight = -workMix * 0.65f - attentionMix * 0.32f

        // 1) Calm / Busy / Questioning rounded white eyes
        val normalAlpha = alphaFloat * (1f - happyMix)
        if (normalAlpha > 0.01f) {
            drawRoundedEye(canvas, leftX, leftEyeY, curW * leftScaleW, curH * leftScaleH, radius, slantLeft, normalAlpha)
            drawRoundedEye(canvas, rightX, rightEyeY, curW * rightScaleW, curH * rightScaleH, radius, slantRight, normalAlpha)
        }

        // 2) Completed happy crescent eyes (^ ^) + minimal white sparkles
        val happyAlpha = alphaFloat * happyMix
        if (happyAlpha > 0.01f) {
            val arcThick = baseUnit * 0.18f * happyScale
            val arcW = eyeBaseW * 1.12f * happyScale
            val arcH = eyeBaseH * 0.92f * happyScale
            drawHappyCrescent(canvas, leftX, commonY + baseUnit * 0.04f, arcW, arcH, arcThick, happyAlpha)
            drawHappyCrescent(canvas, rightX, commonY + baseUnit * 0.04f, arcW, arcH, arcThick, happyAlpha)

            drawSparkleItem(canvas, -gap * 0.96f, -eyeBaseH * 0.42f + happyBounceY * 0.5f, baseUnit * 0.15f, t, 0.0f, happyAlpha)
            drawSparkleItem(canvas, gap * 0.96f, -eyeBaseH * 0.46f + happyBounceY * 0.5f, baseUnit * 0.17f, t, 1.4f, happyAlpha)
            drawSparkleItem(canvas, gap * 0.84f, eyeBaseH * 0.34f + happyBounceY * 0.5f, baseUnit * 0.11f, t, 2.7f, happyAlpha)
            drawSparkleItem(canvas, -gap * 0.82f, eyeBaseH * 0.32f + happyBounceY * 0.5f, baseUnit * 0.10f, t, 3.9f, happyAlpha)
        }

        // 3) Working minimal pure-white rhythm dots (ONLY visible in WORKING state!)
        if (workMix > 0.02f) {
            val dotBaseX = rightX + eyeBaseW * 0.68f
            val dotBaseY = commonY - eyeBaseH * 0.48f
            val dotR = baseUnit * 0.048f
            val spacing = dotR * 3.1f
            for (i in 0..2) {
                val wave = max(0f, sin(t * 7.5f - i * 0.85f))
                val dy = -wave * dotR * 2.2f
                val dAlpha = (alphaFloat * workMix * (0.35f + 0.65f * wave) * 255f).toInt().coerceIn(0, 255)
                eyePaint.alpha = dAlpha
                canvas.drawCircle(dotBaseX + i * spacing, dotBaseY + dy, dotR * (0.85f + 0.25f * wave), eyePaint)
            }
            eyePaint.alpha = 255
        }

        // 4) Questioning minimal pure-white floating '?' (ONLY visible in NEEDS_ACTION state!)
        if (attentionMix > 0.02f) {
            val qBobY = sin(t * 3.6f) * baseUnit * 0.055f - baseUnit * 0.06f * questionPop
            val qTilt = 9f + sin(t * 2.8f) * 6.5f
            val qSize = baseUnit * 0.60f * (0.70f + 0.30f * attentionMix + 0.16f * questionPop)
            val qx = rightX + eyeBaseW * 0.88f
            val qy = commonY - eyeBaseH * 0.42f + qBobY
            drawQuestionMark(canvas, qx, qy, qSize, qTilt, alphaFloat * attentionMix)
        }

        canvas.restore()

        // 4) Minimalist monochrome active software logo (Antigravity / Codex) at customizable position
        drawAppLogos(canvas, safeCenterX, safeCenterY, safeW, safeH, burnX, burnY, t, alphaFloat)

        postInvalidateOnAnimation()
    }

    private fun drawAppLogos(
        canvas: Canvas,
        safeCenterX: Float,
        safeCenterY: Float,
        safeW: Float,
        safeH: Float,
        burnX: Float,
        burnY: Float,
        t: Float,
        baseAlpha: Float,
    ) {
        if (logoMix <= 0.01f) return
        val list = if (activeSources.isNotEmpty()) activeSources else lastNonEmptySources
        if (list.isEmpty()) return

        val breath = if (mood == EyeMood.WORKING) (0.82f + 0.18f * sin(t * 3.2f)) else 1.0f
        val alphaInt = (baseAlpha * logoMix * breath * 255f).roundToInt().coerceIn(0, 255)
        if (alphaInt <= 2) return

        canvas.save()
        canvas.translate(safeCenterX + burnX, safeCenterY + burnY)
        canvas.rotate(config.rotation.toFloat())

        val rot90 = (config.rotation % 180) != 0
        val rw = if (rot90) safeH else safeW
        val rh = if (rot90) safeW else safeH

        val visibleList = list.take(4)
        val overflowCount = (list.size - visibleList.size).coerceAtLeast(0)
        val crowdScale = if (visibleList.size >= 3) 0.88f else 1.0f
        val logoSize = (min(rw, rh) * 0.145f * config.logoScale * crowdScale).roundToInt().coerceAtLeast(16)
        val logoGap = (logoSize * if (visibleList.size >= 3) 0.20f else 0.26f).roundToInt()

        overflowTextPaint.textSize = logoSize * 0.56f
        overflowTextPaint.alpha = alphaInt
        val overflowText = if (overflowCount > 0) "+$overflowCount" else ""
        val extraWidth = if (overflowCount > 0) {
            logoGap + overflowTextPaint.measureText(overflowText).roundToInt()
        } else 0
        val totalWidth = visibleList.size * logoSize + (visibleList.size - 1).coerceAtLeast(0) * logoGap + extraWidth

        val edgePad = (logoSize * 0.18f).roundToInt()
        val minX = (-rw * 0.5f).roundToInt() + edgePad
        val maxX = ((rw * 0.5f).roundToInt() - edgePad - totalWidth).coerceAtLeast(minX)
        val rawX = (-rw * 0.5f + config.logoX.coerceIn(0f, 0.92f) * rw).roundToInt()
        val startX = rawX.coerceIn(minX, maxX)

        val minY = (-rh * 0.5f).roundToInt() + edgePad
        val maxY = ((rh * 0.5f).roundToInt() - edgePad - logoSize).coerceAtLeast(minY)
        val rawY = (-rh * 0.5f + config.logoY.coerceIn(0f, 0.90f) * rh).roundToInt()
        val startY = rawY.coerceIn(minY, maxY)

        visibleList.forEachIndexed { idx, src ->
            val drawable = when (src) {
                "antigravity" -> agyLogoDrawable
                "codex" -> codexLogoDrawable
                else -> null
            } ?: return@forEachIndexed

            val left = startX + idx * (logoSize + logoGap)
            drawable.setBounds(left, startY, left + logoSize, startY + logoSize)
            drawable.alpha = alphaInt
            drawable.draw(canvas)
        }

        if (overflowCount > 0) {
            val tx = (startX + visibleList.size * (logoSize + logoGap)).toFloat()
            val fm = overflowTextPaint.fontMetrics
            val baseline = startY + logoSize * 0.5f - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(overflowText, tx, baseline, overflowTextPaint)
        }
        canvas.restore()
    }

    private fun updateAnimation(now: Long, dt: Float, t: Float, elapsedMood: Float) {
        val smooth = 1f - exp(-dt * 9.5f)
        workMix = lerp(workMix, if (mood == EyeMood.WORKING) 1f else 0f, smooth)
        happyMix = lerp(happyMix, if (mood == EyeMood.COMPLETED) 1f else 0f, smooth)
        attentionMix = lerp(attentionMix, if (mood == EyeMood.NEEDS_ACTION) 1f else 0f, smooth)
        val wantLogo = config.showAppLogo && activeSources.isNotEmpty()
        logoMix = lerp(logoMix, if (wantLogo) 1f else 0f, smooth)
        popEnergy *= exp(-dt * 5.2f)
        questionPop *= exp(-dt * 5.2f)

        when (mood) {
            EyeMood.IDLE -> {
                if (now >= nextGazeMs) {
                    val roll = Random.nextFloat()
                    when {
                        roll < 0.45f -> {
                            targetGazeX = 0f
                            targetGazeY = 0f
                        }
                        roll < 0.72f -> {
                            val dir = if (Random.nextBoolean()) 1f else -1f
                            targetGazeX = dir * (0.45f + Random.nextFloat() * 0.45f)
                            targetGazeY = (Random.nextFloat() - 0.5f) * 0.30f
                        }
                        else -> {
                            targetGazeX = (Random.nextFloat() - 0.5f) * 0.70f
                            targetGazeY = -0.35f + Random.nextFloat() * 0.55f
                        }
                    }
                    nextGazeMs = now + 3200L + Random.nextLong(4800L)
                }
                if (blinkPhase == 0 && now >= nextBlinkMs) {
                    blinkPhase = 1
                    blinkProgress = 0f
                    doubleBlinkQueued = Random.nextFloat() < 0.22f
                }
            }
            EyeMood.WORKING -> {
                val cycle = elapsedMood % 4.4f
                if (cycle < 3.0f) {
                    if (now >= nextWorkStepMs) {
                        val idx = workStep % workScanPositions.size
                        targetGazeX = workScanPositions[idx]
                        targetGazeY = if (workStep % 4 < 2) -0.10f else 0.14f
                        workStep++
                        nextWorkStepMs = now + 260L + if (idx == 3) 140L else 0L
                    }
                } else {
                    targetGazeX = sin(t * 3.8f) * 0.35f
                    targetGazeY = -0.45f
                }
                if (blinkPhase == 0 && now >= nextBlinkMs) {
                    blinkPhase = 1
                    blinkProgress = 0f
                    doubleBlinkQueued = false
                }
            }
            EyeMood.NEEDS_ACTION -> {
                targetGazeX = sin(t * 1.8f) * 0.28f
                targetGazeY = -0.16f
                if (blinkPhase == 0 && now >= nextBlinkMs) {
                    blinkPhase = 1
                    blinkProgress = 0f
                    doubleBlinkQueued = false
                }
            }
            EyeMood.COMPLETED -> {
                targetGazeX = 0f
                targetGazeY = 0f
            }
        }

        when (blinkPhase) {
            1 -> {
                blinkProgress += dt / 0.075f
                if (blinkProgress >= 1f) {
                    blinkProgress = 1f
                    blinkPhase = 2
                }
                blink = blinkProgress * blinkProgress
            }
            2 -> {
                blinkProgress -= dt / 0.11f
                if (blinkProgress <= 0f) {
                    blinkProgress = 0f
                    blink = 0f
                    if (doubleBlinkQueued) {
                        doubleBlinkQueued = false
                        blinkPhase = 1
                    } else {
                        blinkPhase = 0
                        nextBlinkMs = now + (if (mood == EyeMood.WORKING) 3200L else 2800L) + Random.nextLong(2800L)
                    }
                } else {
                    blink = blinkProgress * blinkProgress
                }
            }
        }

        val gazeSpeed = if (mood == EyeMood.WORKING) 14.0f else 5.5f
        val gSmooth = 1f - exp(-dt * gazeSpeed)
        gazeX = lerp(gazeX, targetGazeX, gSmooth)
        gazeY = lerp(gazeY, targetGazeY, gSmooth)
    }

    private fun drawRoundedEye(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        radius: Float,
        slantTop: Float,
        alpha: Float,
    ) {
        val halfW = w * 0.5f
        val halfH = h * 0.5f
        val r = radius.coerceIn(2f, min(halfW, halfH))

        eyePaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
        tempRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        canvas.drawRoundRect(tempRect, r, r, eyePaint)

        // Subtle cute determined inner brow slant when busy (carved cleanly in OLED black)
        if (abs(slantTop) > 0.005f) {
            val cutDepth = h * 0.34f * abs(slantTop)
            tempPath.reset()
            if (slantTop > 0f) {
                tempPath.moveTo(cx - halfW - 2f, cy - halfH - 2f)
                tempPath.lineTo(cx + halfW + 2f, cy - halfH - 2f)
                tempPath.lineTo(cx + halfW + 2f, cy - halfH + cutDepth)
            } else {
                tempPath.moveTo(cx - halfW - 2f, cy - halfH - 2f)
                tempPath.lineTo(cx + halfW + 2f, cy - halfH - 2f)
                tempPath.lineTo(cx - halfW - 2f, cy - halfH + cutDepth)
            }
            tempPath.close()
            canvas.drawPath(tempPath, maskPaint)
        }
    }

    private fun drawHappyCrescent(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        thickness: Float,
        alpha: Float,
    ) {
        arcPaint.strokeWidth = thickness
        arcPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
        val halfW = w * 0.46f
        val archH = h * 0.34f
        tempPath.reset()
        tempPath.moveTo(cx - halfW, cy + archH * 0.45f)
        tempPath.quadTo(cx, cy - archH * 1.15f, cx + halfW, cy + archH * 0.45f)
        canvas.drawPath(tempPath, arcPaint)
    }

    private fun drawSparkleItem(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        maxSize: Float,
        t: Float,
        phase: Float,
        happyAlpha: Float,
    ) {
        val pulse = 0.5f + 0.5f * sin(t * 5.2f + phase)
        val size = maxSize * (0.45f + 0.55f * pulse) * happyMix
        val alpha = happyAlpha * (0.25f + 0.75f * pulse)
        if (alpha <= 0.01f || size <= 1f) return

        eyePaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
        val inner = size * 0.24f
        tempPath.reset()
        for (i in 0 until 8) {
            val ang = i * PI / 4.0
            val r = if (i % 2 == 0) size else inner
            val px = cx + (cos(ang) * r).toFloat()
            val py = cy + (sin(ang) * r).toFloat()
            if (i == 0) tempPath.moveTo(px, py) else tempPath.lineTo(px, py)
        }
        tempPath.close()
        canvas.drawPath(tempPath, eyePaint)
    }

    private fun drawQuestionMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
        tiltDeg: Float,
        alpha: Float,
    ) {
        if (alpha <= 0.01f || size <= 2f) return
        val alphaInt = (alpha * 255f).roundToInt().coerceIn(0, 255)
        val stroke = (size * 0.20f).coerceAtLeast(2.5f)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(tiltDeg)

        arcPaint.strokeWidth = stroke
        arcPaint.alpha = alphaInt
        tempPath.reset()
        tempPath.moveTo(-0.24f * size, -0.24f * size)
        tempPath.cubicTo(
            -0.24f * size, -0.58f * size,
            0.28f * size, -0.58f * size,
            0.28f * size, -0.24f * size,
        )
        tempPath.cubicTo(
            0.28f * size, -0.02f * size,
            0.0f, -0.02f * size,
            0.0f, 0.16f * size,
        )
        canvas.drawPath(tempPath, arcPaint)

        eyePaint.alpha = alphaInt
        canvas.drawCircle(0f, 0.43f * size, stroke * 0.62f, eyePaint)
        eyePaint.alpha = 255
        canvas.restore()
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
