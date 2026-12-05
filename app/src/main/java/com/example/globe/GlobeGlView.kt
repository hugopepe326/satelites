package com.example.globe

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.example.model.LiveSatelliteState
import com.example.model.OrbitTrack
import com.example.orbital.Sgp4Propagator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Central 3D Globe component powered by Globe.gl + Three.js + SGP4 (via WebGL WebView),
 * synchronized with Kotlin's Sgp4Propagator and with automatic crash-safe recovery to
 * native OpenGL ES EarthGlobeView if the Chromium WebView renderer process crashes or is unavailable.
 */
@Composable
fun GlobeGlView(
    liveSatellites: List<LiveSatelliteState>,
    selectedSatellite: LiveSatelliteState?,
    orbitTrack: OrbitTrack?,
    followSatellite: Boolean,
    flyToNonce: Int,
    resetViewNonce: Int,
    zoomInNonce: Int,
    zoomOutNonce: Int,
    onSatelliteTapped: (LiveSatelliteState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()

    var globeReady by remember { mutableStateOf(false) }
    var useFallbackNativeGl by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val currentSatellites by rememberUpdatedState(liveSatellites)
    val currentOnTapped by rememberUpdatedState(onSatelliteTapped)

    // Timeout safeguard: if Globe.gl CDN doesn't initialize within 7 seconds,
    // seamlessly fall back to native OpenGL ES EarthGlobeView.
    LaunchedEffect(Unit) {
        delay(7000L)
        if (!globeReady) {
            useFallbackNativeGl = true
        }
    }

    if (useFallbackNativeGl) {
        EarthGlobeView(
            liveSatellites = liveSatellites,
            selectedSatellite = selectedSatellite,
            orbitTrack = orbitTrack,
            followSatellite = followSatellite,
            flyToNonce = flyToNonce,
            resetViewNonce = resetViewNonce,
            zoomInNonce = zoomInNonce,
            zoomOutNonce = zoomOutNonce,
            onSatelliteTapped = onSatelliteTapped,
            modifier = modifier,
        )
        return
    }

    val catalogSignature = remember(liveSatellites) {
        liveSatellites.size to (liveSatellites.firstOrNull()?.record?.noradId ?: 0)
    }

    LaunchedEffect(globeReady, catalogSignature) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady || liveSatellites.isEmpty() || useFallbackNativeGl) return@LaunchedEffect

        val payload = withContext(Dispatchers.Default) {
            val arr = JSONArray()
            for (live in liveSatellites) {
                val rec = live.record
                val (tle1, tle2) = Sgp4Propagator.toTleLines(rec)
                val obj = JSONObject().apply {
                    put("noradId", rec.noradId)
                    put("name", rec.objectName)
                    put("agencyShort", rec.agency.shortLabel)
                    put("color", String.format("#%06X", 0xFFFFFF and rec.agency.argbInt))
                    put("isInstitutional", rec.isInstitutional)
                    put("periodMin", rec.periodMin)
                    put("lat", live.latDeg)
                    put("lng", live.lonDeg)
                    put("altKm", live.altKm)
                    put("tle1", tle1)
                    put("tle2", tle2)
                }
                arr.put(obj)
            }
            arr.toString()
        }

        val escaped = JSONObject.quote(payload)
        wv.evaluateJavascript("window.OrbitalGlobe && window.OrbitalGlobe.setSatellites($escaped);", null)
    }

    LaunchedEffect(globeReady, selectedSatellite?.record?.noradId, followSatellite, flyToNonce) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady || useFallbackNativeGl) return@LaunchedEffect
        val idArg = selectedSatellite?.record?.noradId?.toString() ?: "null"
        val shouldFly = flyToNonce > 0 && selectedSatellite != null
        wv.evaluateJavascript(
            "window.OrbitalGlobe && window.OrbitalGlobe.selectSatellite($idArg, $followSatellite, $shouldFly);",
            null,
        )
    }

    LaunchedEffect(globeReady, resetViewNonce) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady || resetViewNonce == 0 || useFallbackNativeGl) return@LaunchedEffect
        wv.evaluateJavascript("window.OrbitalGlobe && window.OrbitalGlobe.resetGlobalView();", null)
    }

    LaunchedEffect(globeReady, zoomInNonce) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady || zoomInNonce == 0 || useFallbackNativeGl) return@LaunchedEffect
        wv.evaluateJavascript("window.OrbitalGlobe && window.OrbitalGlobe.zoomBy(1.38);", null)
    }

    LaunchedEffect(globeReady, zoomOutNonce) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady || zoomOutNonce == 0 || useFallbackNativeGl) return@LaunchedEffect
        wv.evaluateJavascript("window.OrbitalGlobe && window.OrbitalGlobe.zoomBy(0.72);", null)
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        @SuppressLint("SetJavaScriptEnabled")
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val htmlContent = ctx.assets.open("globe_gl.html").bufferedReader().use { it.readText() }

                WebView(ctx).apply {
                    setBackgroundColor(Color.parseColor("#04060B"))
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        setSupportZoom(false)
                        builtInZoomControls = false
                        displayZoomControls = false
                        useWideViewPort = false
                        loadWithOverviewMode = false
                    }

                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onGlobeReady() {
                                scope.launch(Dispatchers.Main) {
                                    globeReady = true
                                }
                            }

                            @JavascriptInterface
                            fun onGlobeError(msg: String) {
                                scope.launch(Dispatchers.Main) {
                                    useFallbackNativeGl = true
                                }
                            }

                            @JavascriptInterface
                            fun onSatelliteSelected(noradId: Int) {
                                scope.launch(Dispatchers.Main) {
                                    currentSatellites.firstOrNull { it.record.noradId == noradId }
                                        ?.let { currentOnTapped(it) }
                                }
                            }
                        },
                        "AndroidBridge",
                    )

                    webViewClient = object : WebViewClient() {
                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) {
                                useFallbackNativeGl = true
                            }
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?,
                        ): Boolean {
                            // Handle Chromium renderer process crash gracefully instead of terminating app
                            view?.let {
                                (it.parent as? android.view.ViewGroup)?.removeView(it)
                                it.destroy()
                            }
                            webViewRef = null
                            useFallbackNativeGl = true
                            return true
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        // Allow renderer priority cleanup safely
                        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
                    }

                    loadDataWithBaseURL(
                        "https://orbital-tracker.local/",
                        htmlContent,
                        "text/html",
                        "UTF-8",
                        null,
                    )
                    webViewRef = this
                }
            },
        )
    }
}
