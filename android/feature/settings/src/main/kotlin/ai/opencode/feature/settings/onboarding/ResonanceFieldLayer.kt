package ai.opencode.feature.settings.onboarding

import ai.opencode.core.ui.gl.GlPass
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.opengl.GLES30
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.ceil

/**
 * Where the Resonance field's ground and mark shaders paint: the AGSL passes on Android 13+
 * (API 33), and on Android 12 the same shaders ported to GLSL ES 3.0
 * ([RESONANCE_GROUND_GLSL], [RESONANCE_MARK_GLSL]), rendered off-screen by [GlPass] and
 * composited as bitmaps by [ResonanceFieldRenderer]. If GLES is unusable the shaders draw
 * nothing; the field's needles still draw.
 */
internal class ResonanceFieldLayer : ResonanceFieldShaders {
    private val renderer: ResonanceFieldShaders =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) AgslFieldShaders() else GlFieldShaders()

    override fun drawGround(canvas: Canvas, frame: ResonanceFieldFrame, width: Float, height: Float, k: Float, wc: Float, we: Float) =
        renderer.drawGround(canvas, frame, width, height, k, wc, we)

    override fun drawMark(
        canvas: Canvas,
        frame: ResonanceFieldFrame,
        k: Float,
        wc: Float,
        we: Float,
        markAlpha: Float,
        cx: Float,
        cy: Float,
        reachX: Float,
        reachY: Float,
    ) = renderer.drawMark(canvas, frame, k, wc, we, markAlpha, cx, cy, reachX, reachY)

    override fun close() = renderer.close()
}

/** The shaders' paint hooks: ground behind the needles, mark over them. */
internal interface ResonanceFieldShaders {
    fun drawGround(canvas: Canvas, frame: ResonanceFieldFrame, width: Float, height: Float, k: Float, wc: Float, we: Float)

    fun drawMark(
        canvas: Canvas,
        frame: ResonanceFieldFrame,
        k: Float,
        wc: Float,
        we: Float,
        markAlpha: Float,
        cx: Float,
        cy: Float,
        reachX: Float,
        reachY: Float,
    )

    fun close() {}
}

/** The AGSL passes, API 33+: the renderer's original path, unchanged. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class AgslFieldShaders : ResonanceFieldShaders {
    private val ground = RuntimeShader(ResonanceGroundShaderSource)
    private val mark = RuntimeShader(ResonanceMarkShaderSource)
    private val groundPaint = Paint()
    private val markPaint = Paint()

    override fun drawGround(canvas: Canvas, frame: ResonanceFieldFrame, width: Float, height: Float, k: Float, wc: Float, we: Float) {
        val c = frame.cells
        ground.setFloatUniform("k", k)
        ground.setFloatUniform("mc", c.markX, c.markY)
        ground.setFloatUniform("dark", frame.dark)
        ground.setFloatUniform("wc", wc)
        ground.setFloatUniform("we", we)
        ground.setFloatUniform("vis", frame.visible)
        ground.setFloatUniform("ground", 1f - frame.over)
        ground.setFloatUniform("paper", frame.paperR, frame.paperG, frame.paperB)
        ground.setFloatUniform("ember", frame.emberR, frame.emberG, frame.emberB)
        groundPaint.shader = ground
        canvas.drawRect(0f, 0f, width, height, groundPaint)
    }

    override fun drawMark(
        canvas: Canvas,
        frame: ResonanceFieldFrame,
        k: Float,
        wc: Float,
        we: Float,
        markAlpha: Float,
        cx: Float,
        cy: Float,
        reachX: Float,
        reachY: Float,
    ) {
        val c = frame.cells
        mark.setFloatUniform("k", k)
        mark.setFloatUniform("mc", c.markX, c.markY)
        mark.setFloatUniform("mu", ResonanceFieldRenderer.MU.toFloat())
        mark.setFloatUniform("dark", frame.dark)
        mark.setFloatUniform("wp", ResonanceFieldCells.sat(c.wp))
        mark.setFloatUniform("wc", wc)
        mark.setFloatUniform("we", we)
        mark.setFloatUniform("vis", 1f)
        mark.setFloatUniform("tc", c.sinceConnected)
        mark.setFloatUniform("te", c.sinceError)
        mark.setFloatUniform("phase", c.markPhase)
        mark.setFloatUniform("breath", c.breathPhase)
        mark.setFloatUniform("alpha", markAlpha)
        mark.setFloatUniform("ember", frame.emberR, frame.emberG, frame.emberB)
        markPaint.shader = mark
        canvas.drawRect(cx - reachX, cy - reachY, cx + reachX, cy + reachY, markPaint)
    }
}

/** The GLSL ES 3.0 ports, Android 12: the same passes off-screen on [GlPass], composited as bitmaps. */
private class GlFieldShaders : ResonanceFieldShaders {
    private val ground = GlPass(RESONANCE_GROUND_GLSL)
    private val mark = GlPass(RESONANCE_MARK_GLSL)
    private val paint = Paint().apply { isFilterBitmap = true }
    private var groundUnavailable = false
    private var markUnavailable = false

    override fun drawGround(canvas: Canvas, frame: ResonanceFieldFrame, width: Float, height: Float, k: Float, wc: Float, we: Float) {
        if (groundUnavailable) return
        val w = ceil(width).toInt()
        val h = ceil(height).toInt()
        if (w < 1 || h < 1) return
        val c = frame.cells
        val bitmap = ground.renderPersisted(w, h) { gl ->
            GLES30.glUniform1f(gl.location("k"), k)
            GLES30.glUniform2f(gl.location("mc"), c.markX, c.markY)
            GLES30.glUniform1f(gl.location("dark"), frame.dark)
            GLES30.glUniform1f(gl.location("wc"), wc)
            GLES30.glUniform1f(gl.location("we"), we)
            GLES30.glUniform1f(gl.location("vis"), frame.visible)
            GLES30.glUniform1f(gl.location("ground"), 1f - frame.over)
            GLES30.glUniform3f(gl.location("paper"), frame.paperR, frame.paperG, frame.paperB)
            GLES30.glUniform3f(gl.location("ember"), frame.emberR, frame.emberG, frame.emberB)
            GLES30.glUniform2f(gl.location("uSize"), width, height)
        }
        if (bitmap == null) {
            groundUnavailable = true
            return
        }
        // The readback's rows run bottom-up; the transform lands them upright.
        canvas.save()
        canvas.clipRect(0f, 0f, width, height)
        canvas.translate(0f, height)
        canvas.scale(1f, -1f)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        canvas.restore()
    }

    override fun drawMark(
        canvas: Canvas,
        frame: ResonanceFieldFrame,
        k: Float,
        wc: Float,
        we: Float,
        markAlpha: Float,
        cx: Float,
        cy: Float,
        reachX: Float,
        reachY: Float,
    ) {
        if (markUnavailable) return
        val w = ceil(2f * reachX).toInt()
        val h = ceil(2f * reachY).toInt()
        if (w < 1 || h < 1) return
        val c = frame.cells
        val left = cx - reachX
        val top = cy - reachY
        val bitmap = mark.renderPersisted(w, h) { gl ->
            GLES30.glUniform1f(gl.location("k"), k)
            GLES30.glUniform2f(gl.location("mc"), c.markX, c.markY)
            GLES30.glUniform1f(gl.location("mu"), ResonanceFieldRenderer.MU.toFloat())
            GLES30.glUniform1f(gl.location("dark"), frame.dark)
            GLES30.glUniform1f(gl.location("wp"), ResonanceFieldCells.sat(c.wp))
            GLES30.glUniform1f(gl.location("wc"), wc)
            GLES30.glUniform1f(gl.location("we"), we)
            GLES30.glUniform1f(gl.location("vis"), 1f)
            GLES30.glUniform1f(gl.location("tc"), c.sinceConnected)
            GLES30.glUniform1f(gl.location("te"), c.sinceError)
            GLES30.glUniform1f(gl.location("phase"), c.markPhase)
            GLES30.glUniform1f(gl.location("breath"), c.breathPhase)
            GLES30.glUniform1f(gl.location("alpha"), markAlpha)
            GLES30.glUniform3f(gl.location("ember"), frame.emberR, frame.emberG, frame.emberB)
            GLES30.glUniform2f(gl.location("uSize"), w.toFloat(), h.toFloat())
            GLES30.glUniform2f(gl.location("uOrigin"), left, top)
        }
        if (bitmap == null) {
            markUnavailable = true
            return
        }
        canvas.save()
        canvas.clipRect(left, top, left + w, top + h)
        canvas.translate(left, top + h)
        canvas.scale(1f, -1f)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        canvas.restore()
    }

    override fun close() {
        ground.close()
        mark.close()
    }
}
