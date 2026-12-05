package com.example.globe

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.example.model.LiveSatelliteState
import com.example.model.OrbitTrack
import com.example.orbital.Sgp4Propagator
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class EarthGlobeRenderer(
    private val context: Context,
    private val onSelectedScreenPos: (x: Float, y: Float, visible: Boolean) -> Unit,
) : GLSurfaceView.Renderer {

    // Camera spherical coordinates around origin
    @Volatile var yawRad: Float = 0.6f
    @Volatile var pitchRad: Float = 0.35f
    @Volatile var distance: Float = 3.1f

    // Fly-to target
    private var targetYawRad: Float? = null
    private var targetPitchRad: Float? = null
    private var targetDistance: Float? = null
    @Volatile var followSelected: Boolean = false

    // Viewport & matrices (protected by lock for tap hit-testing on UI thread)
    private val matrixLock = Any()
    private val viewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private val eyePos = FloatArray(3)
    private var viewportW = 1
    private var viewportH = 1

    // Live data snapshot
    @Volatile private var satellites: List<LiveSatelliteState> = emptyList()
    @Volatile private var selectedNoradId: Int? = null
    @Volatile private var selectedOrbitTrack: OrbitTrack? = null

    // Textures
    private var pendingDayBitmap: Bitmap? = null
    private var pendingNightBitmap: Bitmap? = null
    private var dayTexId = 0
    private var nightTexId = 0

    // GL Programs
    private var earthProgram = 0
    private var atmoProgram = 0
    private var starProgram = 0
    private var satProgram = 0
    private var lineProgram = 0

    // Geometry buffers
    private lateinit var earthVertBuf: FloatBuffer
    private lateinit var earthIdxBuf: ShortBuffer
    private var earthIndexCount = 0

    private lateinit var starBuf: FloatBuffer
    private val starCount = 1400

    private var satFloatArray = FloatArray(0)
    private var satBuf: FloatBuffer? = null
    private var satDrawCount = 0

    private var startTimeMs = System.currentTimeMillis()

    init {
        val instant = EarthTextureGenerator.generateInstantGeographyTextures()
        pendingDayBitmap = instant.dayBitmap
        pendingNightBitmap = instant.nightBitmap
    }

    fun updateHighResTextures(day: Bitmap, night: Bitmap) {
        synchronized(matrixLock) {
            pendingDayBitmap = day
            pendingNightBitmap = night
        }
    }

    fun updateLiveState(
        liveSatellites: List<LiveSatelliteState>,
        selectedId: Int?,
        orbitTrack: OrbitTrack?,
        follow: Boolean,
    ) {
        satellites = liveSatellites
        selectedNoradId = selectedId
        selectedOrbitTrack = orbitTrack
        followSelected = follow
    }

    fun flyToSatellite(sat: LiveSatelliteState, zoomDistance: Float = 2.25f) {
        val latRad = Math.toRadians(sat.latDeg).toFloat()
        val lonRad = Math.toRadians(sat.lonDeg).toFloat()
        // Convert satellite GL direction to camera yaw/pitch
        // In GL: x = cos(lat)*cos(lon), y = sin(lat), z = -cos(lat)*sin(lon)
        // Camera eye = (d*cos(pitch)*cos(yaw), d*sin(pitch), -d*cos(pitch)*sin(yaw))
        targetYawRad = lonRad
        targetPitchRad = latRad.coerceIn(-1.25f, 1.25f)
        targetDistance = zoomDistance.coerceIn(1.55f, 6.8f)
    }

    fun resetGlobalView() {
        followSelected = false
        targetPitchRad = 0.35f
        targetDistance = 3.15f
    }

    fun rotateBy(deltaYaw: Float, deltaPitch: Float) {
        targetYawRad = null
        targetPitchRad = null
        yawRad -= deltaYaw
        pitchRad = (pitchRad + deltaPitch).coerceIn(-1.42f, 1.42f)
    }

    fun zoomBy(scaleFactor: Float) {
        targetDistance = null
        distance = (distance / scaleFactor).coerceIn(1.18f, 8.2f)
    }

    fun pickSatelliteAt(touchX: Float, touchY: Float, maxRadiusPx: Float): LiveSatelliteState? {
        val list = satellites
        if (list.isEmpty()) return null

        val vp = FloatArray(16)
        val eye = FloatArray(3)
        val w: Int
        val h: Int
        synchronized(matrixLock) {
            System.arraycopy(vpMatrix, 0, vp, 0, 16)
            System.arraycopy(eyePos, 0, eye, 0, 3)
            w = viewportW
            h = viewportH
        }
        if (w <= 1 || h <= 1) return null

        val worldVec = FloatArray(4)
        val clipVec = FloatArray(4)
        var bestSat: LiveSatelliteState? = null
        var bestScore = Float.MAX_VALUE

        for (sat in list) {
            val sx = sat.ecefNormX
            val sy = sat.ecefNormY
            val sz = sat.ecefNormZ

            // Occlusion check: ray from eye to sat shouldn't hit Earth sphere (r=1) before sat
            if (isOccludedByEarth(eye[0], eye[1], eye[2], sx, sy, sz)) continue

            worldVec[0] = sx
            worldVec[1] = sy
            worldVec[2] = sz
            worldVec[3] = 1f
            Matrix.multiplyMV(clipVec, 0, vp, 0, worldVec, 0)
            if (clipVec[3] <= 0.001f) continue

            val ndcX = clipVec[0] / clipVec[3]
            val ndcY = clipVec[1] / clipVec[3]
            val px = (ndcX * 0.5f + 0.5f) * w
            val py = (1f - (ndcY * 0.5f + 0.5f)) * h

            val dx = px - touchX
            val dy = py - touchY
            val dist = sqrt(dx * dx + dy * dy)
            if (dist <= maxRadiusPx) {
                // Prioritize institutional satellites slightly on tight overlaps
                val score = if (sat.record.isInstitutional) dist * 0.8f else dist
                if (score < bestScore) {
                    bestScore = score
                    bestSat = sat
                }
            }
        }
        return bestSat
    }

    private fun isOccludedByEarth(
        ex: Float, ey: Float, ez: Float,
        sx: Float, sy: Float, sz: Float,
    ): Boolean {
        val dx = sx - ex
        val dy = sy - ey
        val dz = sz - ez
        val lenSq = dx * dx + dy * dy + dz * dz
        if (lenSq < 1e-6f) return false
        val t = -(ex * dx + ey * dy + ez * dz) / lenSq
        if (t <= 0f || t >= 1f) return false
        val cx = ex + t * dx
        val cy = ey + t * dy
        val cz = ez + t * dz
        val closestDistSq = cx * cx + cy * cy + cz * cz
        return closestDistSq < 0.985f // slightly inside r=1.0
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.0157f, 0.0235f, 0.0431f, 1f) // #04060B
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        buildEarthMesh(64, 96)
        buildStarfield()

        earthProgram = linkProgram(EARTH_VERTEX_SHADER, EARTH_FRAGMENT_SHADER)
        atmoProgram = linkProgram(ATMO_VERTEX_SHADER, ATMO_FRAGMENT_SHADER)
        starProgram = linkProgram(STAR_VERTEX_SHADER, STAR_FRAGMENT_SHADER)
        satProgram = linkProgram(SAT_VERTEX_SHADER, SAT_FRAGMENT_SHADER)
        lineProgram = linkProgram(LINE_VERTEX_SHADER, LINE_FRAGMENT_SHADER)

        dayTexId = createTextureSlot()
        nightTexId = createTextureSlot()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        synchronized(matrixLock) {
            viewportW = width
            viewportH = height
            val ratio = width.toFloat() / height.coerceAtLeast(1).toFloat()
            Matrix.perspectiveM(projMatrix, 0, 42f, ratio, 0.1f, 100f)
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        uploadPendingTexturesIfNeeded()
        updateCameraAnimation()

        val nowMs = System.currentTimeMillis()
        val elapsedSec = ((nowMs - startTimeMs) % 100_000L) / 1000f
        val sunDir = Sgp4Propagator.computeSunDirectionGl(nowMs)

        val ex = (distance * cos(pitchRad) * cos(yawRad))
        val ey = (distance * sin(pitchRad))
        val ez = (-distance * cos(pitchRad) * sin(yawRad))

        synchronized(matrixLock) {
            eyePos[0] = ex
            eyePos[1] = ey
            eyePos[2] = ez
            Matrix.setLookAtM(viewMatrix, 0, ex, ey, ez, 0f, 0f, 0f, 0f, 1f, 0f)
            Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)
        }

        // 1. Starfield (no depth write)
        drawStarfield()

        // 2. Earth sphere with real-time solar terminator
        drawEarth(sunDir, ex, ey, ez)

        // 3. Fresnel outer atmospheric rim halo
        drawAtmosphere(ex, ey, ez)

        // 4. Selected satellite orbit track & nadir coverage circle
        drawSelectedOrbitTrack(elapsedSec)

        // 5. All active satellites
        drawSatellites(elapsedSec)

        // 6. Notify selected satellite screen position for HUD reticle overlay
        notifySelectedScreenProjection()
    }

    private fun updateCameraAnimation() {
        val selId = selectedNoradId
        if (followSelected && selId != null) {
            val sel = satellites.firstOrNull { it.record.noradId == selId }
            if (sel != null) {
                targetYawRad = Math.toRadians(sel.lonDeg).toFloat()
                targetPitchRad = Math.toRadians(sel.latDeg).toFloat().coerceIn(-1.25f, 1.25f)
            }
        }

        targetYawRad?.let { ty ->
            val diff = shortestAngleDiff(yawRad, ty)
            if (abs(diff) < 0.002f) {
                yawRad = ty
                if (!followSelected) targetYawRad = null
            } else {
                yawRad += diff * 0.09f
            }
        }
        targetPitchRad?.let { tp ->
            val diff = tp - pitchRad
            if (abs(diff) < 0.002f) {
                pitchRad = tp
                if (!followSelected) targetPitchRad = null
            } else {
                pitchRad += diff * 0.09f
            }
        }
        targetDistance?.let { td ->
            val diff = td - distance
            if (abs(diff) < 0.004f) {
                distance = td
                targetDistance = null
            } else {
                distance += diff * 0.09f
            }
        }
    }

    private fun shortestAngleDiff(from: Float, to: Float): Float {
        var d = (to - from) % (2f * PI.toFloat())
        if (d > PI.toFloat()) d -= 2f * PI.toFloat()
        if (d < -PI.toFloat()) d += 2f * PI.toFloat()
        return d
    }

    private fun uploadPendingTexturesIfNeeded() {
        var dayBmp: Bitmap? = null
        var nightBmp: Bitmap? = null
        synchronized(matrixLock) {
            dayBmp = pendingDayBitmap
            nightBmp = pendingNightBitmap
            pendingDayBitmap = null
            pendingNightBitmap = null
        }
        dayBmp?.let { bmp ->
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dayTexId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
        }
        nightBmp?.let { bmp ->
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, nightTexId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
        }
    }

    private fun createTextureSlot(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun drawStarfield() {
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(starProgram)
        val uVp = GLES20.glGetUniformLocation(starProgram, "uMVP")
        GLES20.glUniformMatrix4fv(uVp, 1, false, vpMatrix, 0)

        val aPos = GLES20.glGetAttribLocation(starProgram, "aPosition")
        val aCol = GLES20.glGetAttribLocation(starProgram, "aColor")
        val aSize = GLES20.glGetAttribLocation(starProgram, "aSize")

        starBuf.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 7 * 4, starBuf)

        starBuf.position(3)
        GLES20.glEnableVertexAttribArray(aCol)
        GLES20.glVertexAttribPointer(aCol, 3, GLES20.GL_FLOAT, false, 7 * 4, starBuf)

        starBuf.position(6)
        GLES20.glEnableVertexAttribArray(aSize)
        GLES20.glVertexAttribPointer(aSize, 1, GLES20.GL_FLOAT, false, 7 * 4, starBuf)

        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, starCount)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aCol)
        GLES20.glDisableVertexAttribArray(aSize)
        GLES20.glDepthMask(true)
    }

    private fun drawEarth(sunDir: FloatArray, ex: Float, ey: Float, ez: Float) {
        GLES20.glUseProgram(earthProgram)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)

        val uVp = GLES20.glGetUniformLocation(earthProgram, "uMVP")
        val uSun = GLES20.glGetUniformLocation(earthProgram, "uSunDir")
        val uEye = GLES20.glGetUniformLocation(earthProgram, "uEyePos")
        val uDay = GLES20.glGetUniformLocation(earthProgram, "uDayTex")
        val uNight = GLES20.glGetUniformLocation(earthProgram, "uNightTex")

        GLES20.glUniformMatrix4fv(uVp, 1, false, vpMatrix, 0)
        GLES20.glUniform3f(uSun, sunDir[0], sunDir[1], sunDir[2])
        GLES20.glUniform3f(uEye, ex, ey, ez)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dayTexId)
        GLES20.glUniform1i(uDay, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, nightTexId)
        GLES20.glUniform1i(uNight, 1)

        val aPos = GLES20.glGetAttribLocation(earthProgram, "aPosition")
        val aUv = GLES20.glGetAttribLocation(earthProgram, "aTexCoord")

        earthVertBuf.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 5 * 4, earthVertBuf)

        earthVertBuf.position(3)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 5 * 4, earthVertBuf)

        earthIdxBuf.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, earthIndexCount, GLES20.GL_UNSIGNED_SHORT, earthIdxBuf)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
    }

    private fun drawAtmosphere(ex: Float, ey: Float, ez: Float) {
        GLES20.glDepthMask(false)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_FRONT) // Outer back-face atmosphere shell

        GLES20.glUseProgram(atmoProgram)
        val atmoMvp = FloatArray(16)
        val scaleM = FloatArray(16)
        Matrix.setIdentityM(scaleM, 0)
        Matrix.scaleM(scaleM, 0, 1.045f, 1.045f, 1.045f)
        Matrix.multiplyMM(atmoMvp, 0, vpMatrix, 0, scaleM, 0)

        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(atmoProgram, "uMVP"), 1, false, atmoMvp, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(atmoProgram, "uEyePos"), ex, ey, ez)

        val aPos = GLES20.glGetAttribLocation(atmoProgram, "aPosition")
        earthVertBuf.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 5 * 4, earthVertBuf)

        earthIdxBuf.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, earthIndexCount, GLES20.GL_UNSIGNED_SHORT, earthIdxBuf)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(true)
    }

    private fun drawSelectedOrbitTrack(elapsedSec: Float) {
        val track = selectedOrbitTrack ?: return
        val sel = satellites.firstOrNull { it.record.noradId == track.noradId } ?: return
        val argb = sel.record.agency.argbInt
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f

        GLES20.glUseProgram(lineProgram)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(lineProgram, "uMVP"), 1, false, vpMatrix, 0)
        val uColor = GLES20.glGetUniformLocation(lineProgram, "uColor")

        // Past orbit trail
        if (track.pastPoints.size >= 6) {
            GLES20.glLineWidth(2.6f)
            drawPolylineWithAlpha(track.pastPoints, uColor, r, g, b, 0.45f)
        }
        // Future 1-orbit projection (brighter animated pulse)
        if (track.futurePoints.size >= 6) {
            val pulse = 0.78f + 0.22f * sin(elapsedSec * 3.5f)
            GLES20.glLineWidth(3.4f)
            drawPolylineWithAlpha(track.futurePoints, uColor, r, g, b, pulse)
        }
        // Nadir coverage footprint on Earth's surface
        if (track.footprintPoints.size >= 6) {
            GLES20.glLineWidth(2.4f)
            drawPolylineWithAlpha(track.footprintPoints, uColor, r, g, b, 0.72f)
        }

        // Nadir line from satellite down to Earth's surface
        val nadirLine = floatArrayOf(
            sel.ecefNormX, sel.ecefNormY, sel.ecefNormZ,
            *Sgp4Propagator.latLonToGlNormal(sel.latDeg, sel.lonDeg).let {
                floatArrayOf(it[0] * 1.003f, it[1] * 1.003f, it[2] * 1.003f)
            }
        )
        GLES20.glLineWidth(2.0f)
        drawPolylineWithAlpha(nadirLine, uColor, r, g, b, 0.65f)
    }

    private fun drawPolylineWithAlpha(
        pts: FloatArray,
        uColorLoc: Int,
        r: Float, g: Float, b: Float, a: Float,
    ) {
        val buf = ByteBuffer.allocateDirect(pts.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(pts)
        buf.position(0)

        GLES20.glUniform4f(uColorLoc, r, g, b, a)
        val aPos = GLES20.glGetAttribLocation(lineProgram, "aPosition")
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 3 * 4, buf)
        GLES20.glDrawArrays(GLES20.GL_LINE_STRIP, 0, pts.size / 3)
        GLES20.glDisableVertexAttribArray(aPos)
    }

    private fun drawSatellites(elapsedSec: Float) {
        val list = satellites
        if (list.isEmpty()) return

        val floatsPerSat = 7 // x, y, z, r, g, b, size
        val needed = list.size * floatsPerSat
        if (satFloatArray.size < needed) {
            satFloatArray = FloatArray(needed)
            satBuf = ByteBuffer.allocateDirect(needed * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        }

        val selId = selectedNoradId
        val zoomBoost = (3.1f / distance).coerceIn(0.8f, 2.0f)
        val pulse = 1f + 0.25f * sin(elapsedSec * 5f)

        var idx = 0
        for (sat in list) {
            val argb = sat.record.agency.argbInt
            val isSel = sat.record.noradId == selId
            satFloatArray[idx++] = sat.ecefNormX
            satFloatArray[idx++] = sat.ecefNormY
            satFloatArray[idx++] = sat.ecefNormZ
            satFloatArray[idx++] = ((argb shr 16) and 0xFF) / 255f
            satFloatArray[idx++] = ((argb shr 8) and 0xFF) / 255f
            satFloatArray[idx++] = (argb and 0xFF) / 255f
            satFloatArray[idx++] = when {
                isSel -> 26f * pulse * zoomBoost
                sat.record.isInstitutional -> 13.5f * zoomBoost
                else -> 8.5f * zoomBoost
            }
        }
        satDrawCount = list.size

        val buf = satBuf ?: return
        buf.clear()
        buf.put(satFloatArray, 0, needed)
        buf.position(0)

        GLES20.glUseProgram(satProgram)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(satProgram, "uMVP"), 1, false, vpMatrix, 0)

        val aPos = GLES20.glGetAttribLocation(satProgram, "aPosition")
        val aCol = GLES20.glGetAttribLocation(satProgram, "aColor")
        val aSize = GLES20.glGetAttribLocation(satProgram, "aSize")

        buf.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, floatsPerSat * 4, buf)

        buf.position(3)
        GLES20.glEnableVertexAttribArray(aCol)
        GLES20.glVertexAttribPointer(aCol, 3, GLES20.GL_FLOAT, false, floatsPerSat * 4, buf)

        buf.position(6)
        GLES20.glEnableVertexAttribArray(aSize)
        GLES20.glVertexAttribPointer(aSize, 1, GLES20.GL_FLOAT, false, floatsPerSat * 4, buf)

        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, satDrawCount)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aCol)
        GLES20.glDisableVertexAttribArray(aSize)
    }

    private fun notifySelectedScreenProjection() {
        val selId = selectedNoradId
        val sel = if (selId != null) satellites.firstOrNull { it.record.noradId == selId } else null
        if (sel == null) {
            onSelectedScreenPos(0f, 0f, false)
            return
        }

        val occluded = isOccludedByEarth(
            eyePos[0], eyePos[1], eyePos[2],
            sel.ecefNormX, sel.ecefNormY, sel.ecefNormZ,
        )
        if (occluded) {
            onSelectedScreenPos(0f, 0f, false)
            return
        }

        val clip = FloatArray(4)
        val world = floatArrayOf(sel.ecefNormX, sel.ecefNormY, sel.ecefNormZ, 1f)
        Matrix.multiplyMV(clip, 0, vpMatrix, 0, world, 0)
        if (clip[3] <= 0.001f) {
            onSelectedScreenPos(0f, 0f, false)
            return
        }
        val px = (clip[0] / clip[3] * 0.5f + 0.5f) * viewportW
        val py = (1f - (clip[1] / clip[3] * 0.5f + 0.5f)) * viewportH
        val inBounds = px in -40f..(viewportW + 40f) && py in -40f..(viewportH + 40f)
        onSelectedScreenPos(px, py, inBounds)
    }

    private fun buildEarthMesh(latSegments: Int, lonSegments: Int) {
        val vertCount = (latSegments + 1) * (lonSegments + 1)
        val vertices = FloatArray(vertCount * 5)
        var vIdx = 0

        for (latIdx in 0..latSegments) {
            val v = latIdx.toFloat() / latSegments
            val lat = (0.5f - v) * PI.toFloat()
            val cosLat = cos(lat)
            val sinLat = sin(lat)

            for (lonIdx in 0..lonSegments) {
                val u = lonIdx.toFloat() / lonSegments
                val lon = (u - 0.5f) * 2f * PI.toFloat()
                val x = cosLat * cos(lon)
                val y = sinLat
                val z = -cosLat * sin(lon)

                vertices[vIdx++] = x
                vertices[vIdx++] = y
                vertices[vIdx++] = z
                vertices[vIdx++] = u
                vertices[vIdx++] = v
            }
        }

        val indices = ShortArray(latSegments * lonSegments * 6)
        var iIdx = 0
        val stride = lonSegments + 1
        for (latIdx in 0 until latSegments) {
            for (lonIdx in 0 until lonSegments) {
                val i00 = (latIdx * stride + lonIdx).toShort()
                val i01 = ((latIdx + 1) * stride + lonIdx).toShort()
                val i10 = (latIdx * stride + lonIdx + 1).toShort()
                val i11 = ((latIdx + 1) * stride + lonIdx + 1).toShort()

                indices[iIdx++] = i00
                indices[iIdx++] = i01
                indices[iIdx++] = i10

                indices[iIdx++] = i10
                indices[iIdx++] = i01
                indices[iIdx++] = i11
            }
        }

        earthIndexCount = indices.size
        earthVertBuf = ByteBuffer.allocateDirect(vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(vertices); position(0) }
        earthIdxBuf = ByteBuffer.allocateDirect(indices.size * 2)
            .order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(indices); position(0) }
    }

    private fun buildStarfield() {
        val rng = Random(2026)
        val data = FloatArray(starCount * 7)
        var i = 0
        repeat(starCount) {
            val theta = rng.nextFloat() * 2f * PI.toFloat()
            val phi = kotlin.math.acos(2f * rng.nextFloat() - 1f)
            val r = 38f
            data[i++] = r * sin(phi) * cos(theta)
            data[i++] = r * cos(phi)
            data[i++] = r * sin(phi) * sin(theta)

            val tint = rng.nextFloat()
            when {
                tint < 0.2f -> { data[i++] = 0.72f; data[i++] = 0.88f; data[i++] = 1.0f }
                tint < 0.35f -> { data[i++] = 1.0f; data[i++] = 0.90f; data[i++] = 0.74f }
                else -> { data[i++] = 0.94f; data[i++] = 0.97f; data[i++] = 1.0f }
            }
            data[i++] = 1.6f + rng.nextFloat() * 3.0f
        }
        starBuf = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }
    }

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    companion object {
        private const val EARTH_VERTEX_SHADER = """
            uniform mat4 uMVP;
            attribute vec3 aPosition;
            attribute vec2 aTexCoord;
            varying vec3 vNormal;
            varying vec3 vWorldPos;
            varying vec2 vTexCoord;
            void main() {
                vNormal = normalize(aPosition);
                vWorldPos = aPosition;
                vTexCoord = aTexCoord;
                gl_Position = uMVP * vec4(aPosition, 1.0);
            }
        """

        private const val EARTH_FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uDayTex;
            uniform sampler2D uNightTex;
            uniform vec3 uSunDir;
            uniform vec3 uEyePos;
            varying vec3 vNormal;
            varying vec3 vWorldPos;
            varying vec2 vTexCoord;

            void main() {
                vec3 N = normalize(vNormal);
                vec3 L = normalize(uSunDir);
                vec3 V = normalize(uEyePos - vWorldPos);

                float ndotl = dot(N, L);
                float dayFactor = smoothstep(-0.14, 0.16, ndotl);

                vec3 dayCol = texture2D(uDayTex, vTexCoord).rgb;
                vec3 nightCol = texture2D(uNightTex, vTexCoord).rgb;

                // Subtle ocean specular highlight on sunlit side
                vec3 H = normalize(L + V);
                float spec = pow(max(dot(N, H), 0.0), 28.0) * 0.22 * smoothstep(0.0, 0.3, ndotl);
                vec3 litDay = dayCol * (0.28 + 0.85 * max(ndotl, 0.0)) + vec3(0.45, 0.72, 0.95) * spec;

                // Twilight atmospheric orange/cyan scatter along terminator
                float twilight = exp(-ndotl * ndotl * 65.0) * 0.38;
                vec3 twilightCol = vec3(0.98, 0.44, 0.16) * twilight;

                // Night base + glowing city lights
                vec3 litNight = nightCol * 1.45 + vec3(0.015, 0.03, 0.07);

                vec3 surface = mix(litNight, litDay, dayFactor) + twilightCol;

                // Fresnel orbital rim glow
                float fresnel = pow(1.0 - max(dot(N, V), 0.0), 3.2);
                vec3 rimCol = mix(vec3(0.05, 0.22, 0.48), vec3(0.18, 0.78, 1.0), dayFactor);
                surface += rimCol * fresnel * 0.65;

                gl_FragColor = vec4(surface, 1.0);
            }
        """

        private const val ATMO_VERTEX_SHADER = """
            uniform mat4 uMVP;
            attribute vec3 aPosition;
            varying vec3 vNormal;
            varying vec3 vWorldPos;
            void main() {
                vNormal = normalize(aPosition);
                vWorldPos = aPosition * 1.045;
                gl_Position = uMVP * vec4(aPosition, 1.0);
            }
        """

        private const val ATMO_FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec3 uEyePos;
            varying vec3 vNormal;
            varying vec3 vWorldPos;
            void main() {
                vec3 N = normalize(vNormal);
                vec3 V = normalize(uEyePos - vWorldPos);
                float intensity = pow(clamp(0.62 - dot(N, -V), 0.0, 1.0), 3.0);
                gl_FragColor = vec4(0.15, 0.72, 1.0, intensity * 0.55);
            }
        """

        private const val STAR_VERTEX_SHADER = """
            uniform mat4 uMVP;
            attribute vec3 aPosition;
            attribute vec3 aColor;
            attribute float aSize;
            varying vec3 vColor;
            void main() {
                vColor = aColor;
                gl_Position = uMVP * vec4(aPosition, 1.0);
                gl_PointSize = aSize;
            }
        """

        private const val STAR_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec3 vColor;
            void main() {
                vec2 c = gl_PointCoord - vec2(0.5);
                float d = length(c);
                if (d > 0.5) discard;
                float alpha = smoothstep(0.5, 0.08, d);
                gl_FragColor = vec4(vColor, alpha * 0.88);
            }
        """

        private const val SAT_VERTEX_SHADER = """
            uniform mat4 uMVP;
            attribute vec3 aPosition;
            attribute vec3 aColor;
            attribute float aSize;
            varying vec3 vColor;
            void main() {
                vColor = aColor;
                gl_Position = uMVP * vec4(aPosition, 1.0);
                gl_PointSize = aSize;
            }
        """

        private const val SAT_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec3 vColor;
            void main() {
                vec2 c = gl_PointCoord - vec2(0.5);
                float d = length(c);
                if (d > 0.5) discard;
                float core = smoothstep(0.24, 0.05, d);
                float halo = smoothstep(0.5, 0.14, d) * 0.75;
                vec3 col = mix(vColor, vec3(1.0), core * 0.85);
                gl_FragColor = vec4(col, clamp(core + halo, 0.0, 1.0));
            }
        """

        private const val LINE_VERTEX_SHADER = """
            uniform mat4 uMVP;
            attribute vec3 aPosition;
            void main() {
                gl_Position = uMVP * vec4(aPosition, 1.0);
            }
        """

        private const val LINE_FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            void main() {
                gl_FragColor = uColor;
            }
        """
    }
}
