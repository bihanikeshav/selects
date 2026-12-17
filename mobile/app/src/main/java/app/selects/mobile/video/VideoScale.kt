package app.selects.mobile.video

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * A sharp downscale on the GPU: Lanczos-2, one pass across and one down. The stock resize samples
 * bilinearly, which measured on this phone's 4K clips as visibly softer on a 4K screen (VMAF 91)
 * than a Lanczos one (99); the copies' bitrate was not what held them back.
 */
object VideoScale {
    /** The two passes that bring a frame's short side to [shortSide]. */
    fun effects(shortSide: Int): List<GlEffect> {
        val plan = Plan(shortSide)
        return listOf(Pass(plan, horizontal = true), Pass(plan, horizontal = false))
    }

    /** Shared between the passes: the across pass decides the final size, the down pass uses it. */
    private class Plan(val shortSide: Int) {
        var out: Pair<Int, Int> = 0 to 0
    }

    private class Pass(private val plan: Plan, private val horizontal: Boolean) : GlEffect {
        override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Program(plan, horizontal, useHdr)

        override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = minOf(inputWidth, inputHeight) <= plan.shortSide
    }

    private class Program(private val plan: Plan, private val horizontal: Boolean, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
        private val program =
            GlProgram(VERTEX, FRAGMENT).apply {
                setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
            }
        private var inW = 0
        private var inH = 0
        private var scale = 1f

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            inW = inputWidth
            inH = inputHeight
            return if (horizontal) {
                plan.out = Videos.targetSize(inputWidth, inputHeight, plan.shortSide)
                scale = inputWidth.toFloat() / plan.out.first
                Size(plan.out.first, inputHeight)
            } else {
                scale = inputHeight.toFloat() / plan.out.second
                Size(inputWidth, plan.out.second)
            }
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatsUniform("uInSize", floatArrayOf(inW.toFloat(), inH.toFloat()))
            program.setFloatsUniform("uDir", if (horizontal) floatArrayOf(1f, 0f) else floatArrayOf(0f, 1f))
            program.setFloatUniform("uScale", scale.coerceAtLeast(1f))
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        override fun release() {
            super.release()
            program.delete()
        }
    }

    private const val VERTEX =
        """
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

    // Lanczos-2 widened by the scale, so every source pixel contributes (no aliasing), weights
    // normalised. Samples sit on texel centres, so the texture's own filtering never blends them.
    private const val FRAGMENT =
        """
precision highp float;
uniform sampler2D uTexSampler;
uniform vec2 uInSize;
uniform vec2 uDir;
uniform float uScale;
varying vec2 vTexSamplingCoord;
const float A = 2.0;
const float PI = 3.14159265;
float lanczos(float x) {
  x = abs(x);
  if (x < 1e-4) return 1.0;
  if (x >= A) return 0.0;
  float px = PI * x;
  return A * sin(px) * sin(px / A) / (px * px);
}
void main() {
  vec2 p = vTexSamplingCoord * uInSize;
  float c = dot(p, uDir);
  float support = A * uScale;
  float first = floor(c - support);
  vec4 sum = vec4(0.0);
  float wsum = 0.0;
  for (int i = 0; i < 40; i++) {
    float x = first + float(i) + 0.5;
    if (x > c + support) break;
    float w = lanczos((x - c) / uScale);
    vec2 at = p * (vec2(1.0) - uDir) + uDir * clamp(x, 0.5, dot(uInSize, uDir) - 0.5);
    sum += texture2D(uTexSampler, at / uInSize) * w;
    wsum += w;
  }
  gl_FragColor = max(sum / wsum, vec4(0.0));
}
"""
}
