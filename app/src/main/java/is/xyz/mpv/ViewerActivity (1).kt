package `is`.xyz.mpv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout

class ViewerActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var video: MPVView
    private var files: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled", "InflateParams")
    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Utils.copyAssets(this)
        val root = FrameLayout(this)
        root.fitsSystemWindows = true
        web = WebView(this)
        // Dark backgrounds, so an unpainted area never flashes white.
        root.setBackgroundColor(0xFF0E1118.toInt())
        web.setBackgroundColor(0xFF0E1118.toInt())
        video = layoutInflater.inflate(R.layout.viewer_video, null) as MPVView
        root.addView(web)
        // Draw the video above the page, and keep its surface alive (parked off-screen) from the start.
        video.setZOrderOnTop(true)
        root.addView(video, FrameLayout.LayoutParams(16, 16))
        video.translationX = -10000f
        setContentView(root)
        video.initialize(filesDir.path, cacheDir.path)
        MPVLib.setOptionString("idle", "yes")
        MPVLib.setOptionString("keep-open", "yes")
        // Lighter rendering, hardware decoding and a bigger network buffer for this phone.
        for ((name, value) in listOf(
            "hwdec" to "mediacodec,mediacodec-copy", "scale" to "bilinear", "dscale" to "bilinear", "cscale" to "bilinear",
            "dither-depth" to "no", "correct-downscaling" to "no", "linear-downscaling" to "no",
            "sigmoid-upscaling" to "no", "demuxer-max-back-bytes" to "32MiB",
            "deband" to "no", "interpolation" to "no", "framedrop" to "vo", "cache" to "yes",
            "demuxer-max-bytes" to "64MiB", "cache-pause-wait" to "1", "hls-bitrate" to "max"
        )) MPVLib.setOptionString(name, value)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.allowFileAccess = true
        web.settings.allowUniversalAccessFromFileURLs = true
        web.addJavascriptInterface(Bridge(), "Mpv")
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                files?.onReceiveValue(null)
                files = callback
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 1)
                return true
            }
        }
        web.loadUrl("file:///android_asset/studio.html")
    }

    inner class Bridge {
        @JavascriptInterface
        fun load(url: String, start: Double) {
            MPVLib.setPropertyString("start", if (start > 0) start.toString() else "none")
            MPVLib.command(arrayOf("loadfile", url))
        }

        @JavascriptInterface
        fun seek(time: Double, exact: Boolean) {
            MPVLib.command(arrayOf("seek", time.toString(), if (exact) "absolute+exact" else "absolute+keyframes"))
        }

        @JavascriptInterface
        fun options(pause: Boolean, volume: Double) {
            MPVLib.setPropertyBoolean("pause", pause)
            MPVLib.setPropertyString("volume", volume.toString())
        }

        @JavascriptInterface
        fun state(url: String): String {
            if (MPVLib.getPropertyString("path") != url) return ""
            val time = MPVLib.getPropertyDouble("time-pos") ?: return ""
            val length = MPVLib.getPropertyDouble("duration") ?: 0.0
            val end = MPVLib.getPropertyBoolean("eof-reached") ?: false
            val w = MPVLib.getPropertyString("width") ?: "0"
            val h = MPVLib.getPropertyString("height") ?: "0"
            val wait = MPVLib.getPropertyBoolean("paused-for-cache") ?: false
            val seeking = MPVLib.getPropertyBoolean("seeking") ?: false
            return "$time|$length|$end|$w|$h|$wait|$seeking"
        }

        @JavascriptInterface
        fun grab(): String {
            val time = MPVLib.getPropertyDouble("time-pos") ?: return ""
            val frame = MPVLib.grabThumbnail(160) ?: return ""
            val out = java.io.ByteArrayOutputStream()
            frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, out)
            return "$time|data:image/jpeg;base64," +
                android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }

        @JavascriptInterface
        fun place(x: Double, y: Double, w: Double, h: Double, cover: Double, align: Double) {
            MPVLib.setPropertyString("panscan", cover.toString())
            MPVLib.setPropertyString("video-align-x", align.toString())
            runOnUiThread {
                if (w < 1) {
                    video.translationX = -10000f
                } else {
                    // Resize only when the size changes; scrolling just moves the surface.
                    val box = video.layoutParams
                    if (box.width != w.toInt() || box.height != h.toInt()) {
                        box.width = w.toInt()
                        box.height = h.toInt()
                        video.layoutParams = box
                    }
                    video.translationX = x.toFloat()
                    video.translationY = y.toFloat()
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        web.evaluateJavascript("document.fullscreenElement ? (exitFs(), true) : false") {
            if (it != "true") finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1) return
        val clip = data?.clipData
        val one = data?.data
        files?.onReceiveValue(when {
            resultCode != RESULT_OK -> null
            clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
            one != null -> arrayOf(one)
            else -> null
        })
        files = null
    }

    override fun onDestroy() {
        web.destroy()
        video.destroy()
        super.onDestroy()
    }
}
