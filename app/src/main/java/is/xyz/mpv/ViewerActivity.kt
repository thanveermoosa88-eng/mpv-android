package `is`.xyz.mpv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

class ViewerVideo(context: Context, attrs: AttributeSet) : BaseMPVView(context, attrs) {
    override fun initOptions() {
        setVo("gpu")
        val opts = mapOf("profile" to "fast", "gpu-context" to "android", "opengl-es" to "yes",
            "hwdec" to "auto-safe", "ao" to "audiotrack,opensles", "keep-open" to "yes",
            "tls-verify" to "yes", "tls-ca-file" to "${context.filesDir.path}/cacert.pem")
        for ((k, v) in opts) MPVLib.setOptionString(k, v)
    }
    override fun postInitOptions() {}
    override fun observeProperties() {}
}

/** Real-time viewer: 9:16 pan, A-B loop and two mixed audio tracks. Nothing is exported. */
class ViewerActivity : AppCompatActivity() {
    private lateinit var video: ViewerVideo
    private lateinit var frame: FrameLayout
    private lateinit var seek: SeekBar
    private lateinit var time: TextView
    private lateinit var own: CheckBox
    private val urls = arrayOfNulls<EditText>(3) // video, audio 1, audio 2
    private val volumes = arrayOfNulls<SeekBar>(2)
    private val mutes = arrayOfNulls<CheckBox>(2)
    private var portrait = false
    private var pan = 0f
    private var lastX = 0f
    private var pending = false
    private var seeking = false
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("viewer", MODE_PRIVATE) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Utils.copyAssets(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        frame = FrameLayout(this)
        video = layoutInflater.inflate(R.layout.viewer_video, frame, false) as ViewerVideo
        frame.addView(video)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(box) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        time = TextView(this); box.addView(time)
        seek = SeekBar(this).apply { max = 1000 }; box.addView(seek)
        seek.setOnSeekBarChangeListener(listener({ seeking = true }) {
            seeking = false
            val d = MPVLib.getPropertyDouble("duration") ?: return@listener
            command("seek", (d * seek.progress / 1000).toString(), "absolute+exact")
        })
        row(box, button("Play / Pause") { command("cycle", "pause") },
            button("9:16") { portrait = !portrait; layoutVideo() })
        row(box, button("Set In") { mark("ab-loop-a") }, button("Set Out") { mark("ab-loop-b") },
            button("Clear") { setProp("ab-loop-a", "no"); setProp("ab-loop-b", "no") })

        for ((i, name) in listOf("Video", "Audio 1", "Audio 2").withIndex()) {
            val edit = EditText(this).apply { hint = "$name link"; setSingleLine(); setText(prefs.getString("url$i", "")) }
            urls[i] = edit
            box.addView(edit)
            val pick = button("Pick file") { pickFile(i) }
            if (i == 0) { row(box, pick); continue }
            val mute = CheckBox(this).apply { text = "Mute"; setOnClickListener { mix() } }
            mutes[i - 1] = mute
            row(box, pick, mute)
            val vol = SeekBar(this).apply { max = 150; progress = prefs.getInt("vol$i", 100) }
            vol.setOnSeekBarChangeListener(listener({}) { mix() })
            volumes[i - 1] = vol
            box.addView(vol)
        }
        own = CheckBox(this).apply { text = "Keep video's own sound"; setOnClickListener { mix() } }
        box.addView(own)
        box.addView(button("Load") { load() })

        pan = prefs.getFloat("pan", 0f)
        portrait = prefs.getBoolean("portrait", false)
        video.initialize(filesDir.path, cacheDir.path)
        frame.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) frame.post { layoutVideo() }
        }
        video.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_MOVE && portrait) {
                pan = (pan - 2 * (e.rawX - lastX) / v.width).coerceIn(-1f, 1f)
                setProp("video-align-x", pan.toString())
            }
            lastX = e.rawX
            true
        }
        tick()
    }

    private fun command(vararg args: String) = MPVLib.command(arrayOf(*args))
    private fun setProp(k: String, v: String) = MPVLib.setPropertyString(k, v)
    private fun mark(prop: String) { MPVLib.getPropertyDouble("time-pos")?.let { setProp(prop, it.toString()) } }
    private fun button(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }
    private fun row(parent: LinearLayout, vararg views: View) =
        parent.addView(LinearLayout(this).apply { for (v in views) addView(v) })
    private fun listener(start: () -> Unit, stop: () -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {}
        override fun onStartTrackingTouch(s: SeekBar) = start()
        override fun onStopTrackingTouch(s: SeekBar) = stop()
    }

    private fun layoutVideo() {
        val w = if (portrait) minOf(frame.width, frame.height * 9 / 16) else frame.width
        val h = if (portrait) w * 16 / 9 else frame.height
        video.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        setProp("panscan", if (portrait) "1.0" else "0.0")
        setProp("video-align-x", if (portrait) pan.toString() else "0")
    }

    private fun pickFile(slot: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        @Suppress("DEPRECATION") startActivityForResult(intent, slot)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK || requestCode !in 0..2) return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        urls[requestCode]?.setText(uri.toString())
    }

    private fun source(i: Int): String? {
        val s = urls[i]!!.text.toString().trim()
        if (!s.startsWith("content://")) return s.ifEmpty { null }
        return try {
            contentResolver.openFileDescriptor(Uri.parse(s), "r")?.let { "fdclose://${it.detachFd()}" }
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot open file", Toast.LENGTH_SHORT).show()
            null
        }
    }

    private fun load() {
        val src = source(0) ?: return
        command("stop")
        setProp("lavfi-complex", "")
        setProp("aid", "auto")
        setProp("ab-loop-a", "no")
        setProp("ab-loop-b", "no")
        command("loadfile", src)
        setProp("pause", "no")
        pending = true
    }

    /** Mix the selected audio tracks. Track IDs are looked up, not assumed. */
    private fun mix() {
        if (pending) return
        val inputs = mutableListOf<Pair<Int, Double>>()
        var original: Int? = null
        for (n in 0 until (MPVLib.getPropertyInt("track-list/count") ?: 0)) {
            if (MPVLib.getPropertyString("track-list/$n/type") != "audio") continue
            val id = MPVLib.getPropertyInt("track-list/$n/id") ?: continue
            val slot = listOf("viewer1", "viewer2").indexOf(MPVLib.getPropertyString("track-list/$n/title"))
            if (slot >= 0)
                inputs.add(id to if (mutes[slot]!!.isChecked) 0.0 else volumes[slot]!!.progress / 100.0)
            else if (original == null) original = id
        }
        if (own.isChecked) original?.let { inputs.add(it to 1.0) }
        setProp("lavfi-complex", "")
        if (inputs.isEmpty()) { setProp("aid", "no"); return }
        setProp("aid", "no")
        val chains = inputs.mapIndexed { n, (id, v) -> "[aid$id]volume=$v[m$n]" }.joinToString(";")
        val pads = inputs.indices.joinToString("") { "[m$it]" }
        val out = if (inputs.size == 1) "${pads}anull[ao]" else "${pads}amix=inputs=${inputs.size}:normalize=0[ao]"
        setProp("lavfi-complex", "$chains;$out")
    }

    private fun tick() {
        val pos = MPVLib.getPropertyDouble("time-pos")
        val dur = MPVLib.getPropertyDouble("duration") ?: 0.0
        if (pending && pos != null) {
            for (i in 1..2) source(i)?.let { command("audio-add", it, "auto", "viewer$i") }
            pending = false
            mix()
        }
        if (pos != null) {
            time.text = "${Utils.prettyTime(pos.toInt())} / ${Utils.prettyTime(dur.toInt())}"
            if (!seeking && dur > 0) seek.progress = (pos / dur * 1000).toInt()
            // stop added audio from running past the end of the video
            if (dur > 0 && pos >= dur) setProp("pause", "yes")
        }
        handler.postDelayed({ tick() }, 250)
    }

    override fun onPause() {
        val e = prefs.edit().putFloat("pan", pan).putBoolean("portrait", portrait)
        for (i in 0..2) e.putString("url$i", urls[i]!!.text.toString())
        for (i in 1..2) e.putInt("vol$i", volumes[i - 1]!!.progress)
        e.apply()
        setProp("pause", "yes")
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        video.destroy()
        super.onDestroy()
    }
}
