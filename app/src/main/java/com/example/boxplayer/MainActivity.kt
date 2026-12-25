package com.example.boxplayer

import android.Manifest
import android.animation.ValueAnimator
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

class Entry(val file: File?, val label: String, val kind: Int, val url: String? = null)

class MainActivity : AppCompatActivity() {

    companion object {
        val EXT = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav", "mid")
        const val OFF = 0
        const val ONE = 1
        const val FOLDER = 2
        const val ALL = 3
        const val KIND_UP = 0
        const val KIND_DIR = 1
        const val KIND_FILE = 2
        const val KIND_VOV = 3      // dòng "Nghe đài VOV" trên cùng
        const val KIND_STATION = 4  // một kênh đài
        const val KIND_INFO = 5     // dòng thông báo, không bấm được
        const val VOV_FILE = "vov.txt"
        val SCHEMES = listOf("http://", "https://", "rtsp://", "rtsps://")
        const val UA = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
        val PLAYLIST_CT = setOf("audio/x-mpegurl", "audio/mpegurl", "application/vnd.apple.mpegurl", "application/x-mpegurl",
            "audio/x-scpls", "application/pls+xml", "video/x-ms-asf", "audio/x-ms-wax", "application/xspf+xml")
        const val DRIVE_ID = "16O3Fb2W0NrK6GaJZiB09o2OkDCo1Egc6"
        val ONLINE_URLS = listOf(
            "https://drive.google.com/uc?export=download&id=$DRIVE_ID",
            "https://drive.usercontent.google.com/download?id=$DRIVE_ID&export=download"
        )
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var wave: WaveView
    private lateinit var titleV: TextView
    private lateinit var artistV: TextView
    private lateinit var timeV: TextView
    private lateinit var repeatLabel: TextView
    private lateinit var pathV: TextView
    private lateinit var seek: SeekBar
    private lateinit var btnPlay: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var rv: RecyclerView

    private val adapter = Adapter()
    private val ui = Handler(Looper.getMainLooper())
    private var mp: MediaPlayer? = null
    private var ready = false
    private var current: File? = null
    private var currentDir: File? = null
    private var queue: List<File> = emptyList()
    private var queueDir: File? = null
    private var browseDir: File? = null
    private var browseTracks: List<File> = emptyList()
    private var repeatMode = OFF
    private var metaToken = 0

    // ---- Đài VOV (phát trực tuyến) ----
    private var inVov = false                    // đang mở danh sách kênh
    private var stations: List<Entry> = emptyList()
    private var currentStation: Entry? = null    // != null nghĩa là đang ở chế độ nghe đài
    private val live get() = currentStation != null
    private var retryCount = 0
    private var retryToken = 0
    private var exo: ExoPlayer? = null           // bộ phát riêng cho đài trực tuyến (HLS)
    private var loadToken = 0
    private val allCache = ConcurrentHashMap<String, List<File>>()
    private val scanning = ConcurrentHashMap<String, Boolean>()
    private val musicCache = ConcurrentHashMap<String, Boolean>()   // thư mục -> có nhạc? (nhớ suốt lần chạy app)

    private val bg = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF1A1A2E.toInt(), 0xFF121212.toInt()))
    private var hueAnim: ValueAnimator? = null
    private var lastHue = -10f
    private var blackout = false
    private var blackoutAt = 0L
    private var overlay: View? = null
    private var swallowKey = -1
    private var focusBeforeBlackout: View? = null
    private var waveTint = 0xFF82B1FF.toInt()
    private lateinit var btnBg: ImageButton
    private var bgMode = true        // chế độ phát nền: bật = vẫn phát khi thoát app / tắt màn hình
    private var svcOn = false        // dịch vụ nền (thông báo) đang chạy
    private var resumed = false      // activity đang ở trước màn hình
    private var playingNow = false   // nhạc / đài đang thực sự phát

    // Nút Trước / Phát-Dừng / Sau trên thông báo
    private val bgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                PlaybackService.ACT_TOGGLE -> togglePlay()
                PlaybackService.ACT_NEXT -> step(1)
                PlaybackService.ACT_PREV -> prev()
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val p = mp
            if (p != null && ready && !live) {
                try {
                    seek.progress = p.currentPosition
                    updateTime()
                } catch (e: Exception) {
                }
            }
            ui.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Tls.install(applicationContext)
        // TV / box không có màn cảm ứng: luôn ngang. Điện thoại: xoay theo cảm biến
        val um = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (um?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        ) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        prefs = getSharedPreferences("boxplayer", MODE_PRIVATE)
        repeatMode = prefs.getInt("repeat", OFF)
        bgMode = prefs.getBoolean("bg", true)
        bindUi()

        // Nền chuyển màu liên tục (một vòng màu khoảng 14 giây)
        hueAnim = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 14000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                val h = a.animatedValue as Float
                if (h >= lastHue && h - lastHue < 2f) return@addUpdateListener
                lastHue = h
                val c1 = Color.HSVToColor(floatArrayOf(h, 0.65f, 0.32f))
                val c2 = Color.HSVToColor(floatArrayOf((h + 70f) % 360f, 0.65f, 0.20f))
                bg.setColors(intArrayOf(c1, c2))
                waveTint = Color.HSVToColor(floatArrayOf((h + 180f) % 360f, 0.45f, 1f))
                wave.tint = waveTint
            }
            start()
            pause()   // chưa phát gì thì nền đứng yên; updatePlayIcon() sẽ chạy lại khi có tiếng
        }

        val f = IntentFilter()
        f.addAction(PlaybackService.ACT_TOGGLE)
        f.addAction(PlaybackService.ACT_NEXT)
        f.addAction(PlaybackService.ACT_PREV)
        registerReceiver(bgReceiver, f)
        ui.post(ticker)

        val perm = Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            startBrowsing()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(perm), 1)
        }
    }

    // Dựng (hoặc dựng lại) giao diện: layout/ = màn dọc, layout-land/ = màn ngang (giống TV)
    private fun bindUi() {
        setContentView(R.layout.activity_main)
        wave = findViewById(R.id.wave)
        titleV = findViewById(R.id.title)
        artistV = findViewById(R.id.artist)
        timeV = findViewById(R.id.time)
        repeatLabel = findViewById(R.id.repeatLabel)
        pathV = findViewById(R.id.path)
        seek = findViewById(R.id.seek)
        btnPlay = findViewById(R.id.btnPlay)
        btnRepeat = findViewById(R.id.btnRepeat)
        btnBg = findViewById(R.id.btnBg)
        rv = findViewById(R.id.rv)
        findViewById<View>(R.id.root).background = bg
        wave.tint = waveTint

        // Lớp phủ đen toàn màn hình (nằm trên cùng); dựng lại mỗi lần xoay màn hình
        val ov = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = if (blackout) View.VISIBLE else View.GONE
        }
        addContentView(ov, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay = ov
        if (blackout) findViewById<View>(R.id.root).visibility = View.INVISIBLE

        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        rv.setHasFixedSize(true)
        (rv.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        btnPlay.setOnClickListener { togglePlay() }
        findViewById<ImageButton>(R.id.btnScreen).setOnClickListener { setBlackout(true) }
        btnBg.setOnClickListener { setBgMode(!bgMode, true) }
        findViewById<ImageButton>(R.id.btnNext).setOnClickListener { step(1) }
        findViewById<ImageButton>(R.id.btnPrev).setOnClickListener { prev() }
        btnRepeat.setOnClickListener {
            repeatMode = (repeatMode + 1) % 4
            prefs.edit().putInt("repeat", repeatMode).apply()
            updateRepeatUi()
            // Chỉ quét toàn bộ ổ lưu trữ khi người dùng chọn chế độ này
            if (repeatMode == ALL) (current ?: currentDir)?.let { ensureScan(it) }
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser && ready && !live) {
                    try { mp?.seekTo(p) } catch (e: Exception) {}
                    updateTime()
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        updateRepeatUi()
        updateBgUi()
    }

    // Xoay màn hình: không tạo lại Activity (để nhạc không bị ngắt), chỉ dựng lại giao diện và giữ nguyên trạng thái
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val title = titleV.text
        val artist = artistV.text
        val time = timeV.text
        val path = pathV.text
        val sMax = seek.max
        val sPos = seek.progress
        val sEnabled = seek.isEnabled
        val first = (rv.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: 0
        bindUi()
        titleV.text = title
        artistV.text = artist
        timeV.text = time
        pathV.text = path
        seek.max = sMax
        seek.progress = sPos
        seek.isEnabled = sEnabled
        seek.keyProgressIncrement = 5000
        updatePlayIcon()
        if (first > 0) (rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(first, 0)
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) startBrowsing()
        else toast("Cần cấp quyền đọc bộ nhớ để duyệt nhạc")
    }

    override fun onPause() {
        resumed = false
        syncHue()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        syncHue()
    }

    // Nền chỉ đổi màu khi đang phát nhạc/đài, màn hình đang hiện và app ở trước màn hình
    private fun syncHue() {
        val a = hueAnim ?: return
        if (playingNow && resumed && !blackout) {
            if (a.isPaused) a.resume()
        } else {
            if (a.isStarted && !a.isPaused) a.pause()
        }
    }

    override fun onDestroy() {
        hueAnim?.cancel()
        try { unregisterReceiver(bgReceiver) } catch (e: Exception) {}
        stopSvc()
        ui.removeCallbacksAndMessages(null)
        mp?.release()
        mp = null
        cancelSniffer()
        releaseExo()
        super.onDestroy()
    }

    // ---------- Tắt màn hình (đen hoàn toàn, nhạc vẫn phát) ----------

    private fun setBlackout(on: Boolean) {
        if (blackout == on) return
        blackout = on
        val ov = overlay ?: return
        if (on) {
            focusBeforeBlackout = currentFocus
            blackoutAt = SystemClock.uptimeMillis()
            ov.visibility = View.VISIBLE
            ov.bringToFront()
            ov.requestLayout()
            ov.invalidate()
            findViewById<View>(R.id.root).visibility = View.INVISIBLE
            syncHue()
        } else {
            ov.visibility = View.GONE
            findViewById<View>(R.id.root).visibility = View.VISIBLE
            syncHue()
            ui.post { (focusBeforeBlackout ?: btnPlay).requestFocus() }
        }
    }

    // Đang tắt màn hình: phím bất kỳ chỉ để bật lại, không thực hiện chức năng của phím đó
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (blackout) {
            if (e.action == KeyEvent.ACTION_DOWN && SystemClock.uptimeMillis() - blackoutAt > 800) {
                swallowKey = e.keyCode
                setBlackout(false)
            }
            return true
        }
        if (e.keyCode == swallowKey) {
            if (e.action == KeyEvent.ACTION_UP) swallowKey = -1
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (blackout) {
            if (ev.action == MotionEvent.ACTION_DOWN && SystemClock.uptimeMillis() - blackoutAt > 800) setBlackout(false)
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- Chế độ phát nền ----------
    // BẬT : thoát ra màn hình chính / tắt màn hình thì nhạc, đài vẫn phát (có thông báo điều khiển).
    // TẮT : rời khỏi app hoặc tắt màn hình thì nhạc, đài tự tạm dừng.

    private fun setBgMode(on: Boolean, byUser: Boolean) {
        bgMode = on
        prefs.edit().putBoolean("bg", on).apply()
        updateBgUi()
        if (on) syncService() else stopSvc()
        if (byUser) toast(if (on) "Phát nền: BẬT - vẫn phát khi thoát app / tắt màn hình" else "Phát nền: TẮT - tự dừng khi thoát app / tắt màn hình")
    }

    private fun updateBgUi() {
        btnBg.setColorFilter(if (bgMode) 0xFF69F0AE.toInt() else 0xFF9E9E9E.toInt())
    }

    override fun onStop() {
        super.onStop()
        if (!bgMode && playingNow) pausePlayback()
    }

    // Bấm Back: nếu đang phát nền thì chỉ đưa app xuống nền, không thoát (thoát sẽ làm dừng nhạc)
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (bgMode && playingNow) moveTaskToBack(true) else super.onBackPressed()
    }

    private fun pausePlayback() {
        if (live) stopLive() else { try { mp?.pause() } catch (e: Exception) {}; updatePlayIcon() }
    }

    // Bật dịch vụ nền khi bắt đầu phát (chế độ phát nền bật); sau đó chỉ cập nhật thông báo
    private fun syncService() {
        if (!bgMode) { stopSvc(); return }
        val title = (if (live) currentStation?.label else null) ?: titleV.text.toString()
        if (!svcOn) {
            if (!playingNow) return
            try {
                val i = Intent(this, PlaybackService::class.java)
                    .putExtra(PlaybackService.EXTRA_TITLE, title)
                    .putExtra(PlaybackService.EXTRA_PLAYING, true)
                ContextCompat.startForegroundService(this, i)
                svcOn = true
            } catch (e: Throwable) {
            }
        } else {
            try { PlaybackService.update(this, title, playingNow) } catch (e: Throwable) {}
        }
    }

    private fun stopSvc() {
        if (!svcOn) return
        svcOn = false
        try { stopService(Intent(this, PlaybackService::class.java)) } catch (e: Throwable) {}
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> togglePlay()
            KeyEvent.KEYCODE_MEDIA_NEXT -> step(1)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> prev()
            else -> return super.onKeyDown(code, e)
        }
        return true
    }

    // ---------- Duyệt thư mục (chỉ đọc thư mục đang mở, chạy nền) ----------

    private fun internalRoot(): File = Environment.getExternalStorageDirectory()

    private fun roots(): List<Pair<File, String>> {
        val res = ArrayList<Pair<File, String>>()
        val internal = internalRoot()
        res.add(internal to "Bộ nhớ trong")
        val internalCanon = try { internal.canonicalPath } catch (e: Exception) { internal.path }
        File("/storage").listFiles()?.forEach {
            val canon = try { it.canonicalPath } catch (e: Exception) { it.path }
            if (it.isDirectory && it.name != "emulated" && it.name != "self" &&
                canon != internalCanon && it.listFiles() != null
            ) res.add(it to "USB / thẻ nhớ (${it.name})")
        }
        return res
    }

    private fun startBrowsing() {
        val last = prefs.getString("last_dir", null)?.let { File(it) }
        val music = File(internalRoot(), "Music")
        val start = when {
            last != null && last.isDirectory && last.canRead() -> last
            music.isDirectory -> music
            else -> internalRoot()
        }
        loadDir(start)
    }

    private fun tracksIn(dir: File?): List<File> {
        val fs = dir?.listFiles() ?: return emptyList()
        return fs.filter { it.isFile && it.extension.lowercase() in EXT }.sortedBy { it.name.lowercase() }
    }

    // Thư mục có nhạc (ở chính nó hoặc trong thư mục con) thì mới hiện. Kết quả được nhớ suốt lần chạy app, khởi động lại app mới quét lại.
    private fun hasMusic(d: File, depth: Int, token: Int): Boolean {
        val key = d.path
        musicCache[key]?.let { return it }
        val fs = d.listFiles()
        var found = false
        if (fs != null) {
            found = fs.any { !it.name.startsWith(".") && it.isFile && it.extension.lowercase() in EXT }
            if (!found && depth < 12) {
                for (x in fs) {
                    if (token != loadToken) return false   // bị huỷ: không lưu kết quả dở dang
                    if (x.isDirectory && !x.name.startsWith(".") && x.name != "Android" && hasMusic(x, depth + 1, token)) {
                        found = true
                        break
                    }
                }
            }
        }
        musicCache[key] = found
        return found
    }

    private fun loadDir(dir: File?, focusFile: File? = null) {
        inVov = false
        currentDir = dir
        val token = ++loadToken
        pathV.text = if (dir == null) "Chọn ổ lưu trữ" else dir.absolutePath
        if (dir != null) prefs.edit().putString("last_dir", dir.absolutePath).apply()
        Thread {
            val items = ArrayList<Entry>()
            var tr: List<File> = emptyList()
            if (dir == null) {
                items.add(Entry(null, "Nghe đài VOV", KIND_VOV))
                roots().forEach { items.add(Entry(it.first, it.second, KIND_DIR)) }
            } else {
                items.add(Entry(null, ".. (lên thư mục cha)", KIND_UP))
                val all = dir.listFiles()?.filter { !it.name.startsWith(".") && it.canRead() } ?: emptyList()
                all.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
                    .forEach {
                        if (token != loadToken) return@Thread   // người dùng đã chuyển sang thư mục khác
                        if (hasMusic(it, 1, token)) items.add(Entry(it, it.name, KIND_DIR))
                    }
                tr = tracksIn(dir)
                tr.forEach { items.add(Entry(it, it.name, KIND_FILE)) }
            }
            runOnUiThread {
                if (token == loadToken) {
                    browseDir = dir
                    browseTracks = tr
                    adapter.items = items
                    adapter.notifyDataSetChanged()
                    var idx = if (focusFile != null) items.indexOfFirst { it.file == focusFile } else -1
                    if (idx < 0) idx = if (items.size > 1 && dir != null) 1 else 0
                    (rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx, 0)
                    rv.postDelayed({ rv.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() }, 80)
                }
            }
        }.start()
    }

    private fun goUp() {
        if (inVov) { loadDir(null); return }
        val d = currentDir ?: return
        val p = d.parentFile
        if (roots().any { it.first == d } || p == null || !p.canRead()) loadDir(null, d) else loadDir(p, d)
    }

    private fun onEntry(e: Entry) {
        when (e.kind) {
            KIND_UP -> goUp()
            KIND_DIR -> loadDir(e.file)
            KIND_VOV -> loadVov()
            KIND_STATION -> playStation(e)
            KIND_INFO -> {}
            else -> e.file?.let { queueDir = null; play(it) }
        }
    }

    // ---------- Phát nhạc ----------

    private fun play(f: File) {
        val old = current
        leaveLive()
        current = f
        if (repeatMode == ALL) ensureScan(f)
        ready = false
        seek.progress = 0
        try {
            mp?.release()
            val p = MediaPlayer()
            p.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            p.setDataSource(f.absolutePath)
            p.setOnPreparedListener { m ->
                ready = true
                seek.max = m.duration
                seek.keyProgressIncrement = 5000
                m.start()
                updatePlayIcon()
                updateTime()
            }
            p.setOnCompletionListener { onComplete() }
            p.setOnErrorListener { _, _, _ ->
                ready = false
                toast("Không phát được: " + f.name)
                updatePlayIcon()
                true
            }
            p.prepareAsync()
            mp = p
        } catch (e: Exception) {
            toast("Lỗi mở file: " + f.name)
        }
        showMeta(f)
        updatePlayIcon()
        adapter.refresh(old, f)
    }

    private fun onComplete() {
        if (live) { scheduleRetry(); return }
        when (repeatMode) {
            ONE -> { mp?.seekTo(0); mp?.start() }
            FOLDER, ALL -> step(1)
            else -> updatePlayIcon()
        }
    }

    private fun trackList(cur: File): List<File> =
        if (repeatMode == ALL) (rootOf(cur)?.let { allCache[it.path] } ?: folderQueue(cur.parentFile))
        else folderQueue(cur.parentFile)

    private fun folderQueue(dir: File?): List<File> {
        if (dir != null && dir == queueDir) return queue
        queue = if (dir != null && dir == browseDir) browseTracks else tracksIn(dir)
        queueDir = dir
        return queue
    }

    private fun step(dir: Int) {
        if (live) {
            val list = stations.filter { it.kind == KIND_STATION }
            if (list.isEmpty()) return
            val i = list.indexOfFirst { it.url == currentStation?.url }.let { if (it < 0) 0 else it }
            playStation(list[(i + dir + list.size) % list.size])
            return
        }
        val cur = current ?: return
        val list = trackList(cur)
        if (list.isEmpty()) return
        val i = list.indexOf(cur).let { if (it < 0) 0 else it }
        play(list[(i + dir + list.size) % list.size])
    }

    private fun prev() {
        if (live) { step(-1); return }
        val p = mp
        val far = try { p != null && ready && p.currentPosition > 3000 } catch (e: Exception) { false }
        if (far) p?.seekTo(0) else step(-1)
    }

    private fun togglePlay() {
        val st = currentStation
        if (st != null) {
            // Đài trực tuyến: "tạm dừng" = ngắt luồng, bấm lại = kết nối lại (nghe đúng thời điểm hiện tại)
            if (exo != null || resolving) stopLive() else playStation(st)
            return
        }
        val p = mp
        if (p == null || !ready) {
            if (current == null) toast("Chọn một bài trong danh sách")
            return
        }
        try { if (p.isPlaying) p.pause() else p.start() } catch (e: Exception) {}
        updatePlayIcon()
    }

    private fun updatePlayIcon() {
        val playing = try {
            if (live) exo?.let { it.playWhenReady && it.playbackState != Player.STATE_ENDED && it.playbackState != Player.STATE_IDLE } == true
            else mp?.isPlaying == true
        } catch (e: Exception) { false }
        btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        wave.active = playing
        playingNow = playing
        syncHue()
        syncService()
    }

    private fun updateTime() {
        val p = mp ?: return
        if (!ready || live) return
        try { timeV.text = fmt(p.currentPosition) + " / " + fmt(p.duration) } catch (e: Exception) {}
    }

    private fun fmt(ms: Int) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    private fun updateRepeatUi() {
        val (txt, color) = when (repeatMode) {
            ONE -> "Lặp lại 1 bài" to 0xFF82B1FF.toInt()
            FOLDER -> "Lặp lại cả thư mục" to 0xFFFFD54F.toInt()
            ALL -> "Lặp lại tất cả các thư mục" to 0xFF69F0AE.toInt()
            else -> "Không lặp (hết bài thì dừng)" to 0xFFBDBDBD.toInt()
        }
        btnRepeat.setImageResource(if (repeatMode == ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        btnRepeat.setColorFilter(color)
        repeatLabel.text = txt
        repeatLabel.setTextColor(color)
    }

    // ---------- Đài VOV (phát trực tuyến) ----------

    // /storage/emulated/0/Android/data/<tên gói app>/files/vov.txt  (không cần cấp quyền)
    private fun vovFile(): File? = getExternalFilesDir(null)?.let { File(it, VOV_FILE) }

    // Lần đầu chưa có file thì chép file mẫu trong app ra để người dùng sửa
    private fun ensureVovFile(): File? {
        val f = vovFile() ?: return null
        try {
            f.parentFile?.mkdirs()
            if (!f.exists()) assets.open(VOV_FILE).use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        } catch (e: Exception) {
        }
        return f
    }

    // Mỗi dòng: "Tên|link" (hoặc ngăn cách bằng dấu , ; tab) hoặc chỉ "link". Cũng đọc được file m3u (#EXTINF).
    // Link hỗ trợ: http, https, rtsp, rtsps
    private fun parseStations(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var extName: String? = null
        for (raw in text.lines()) {
            val line = raw.replace("\uFEFF", "").trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                if (line.startsWith("#EXTINF", ignoreCase = true)) extName = line.substringAfter(',', "").trim().ifEmpty { null }
                continue
            }
            val idx = SCHEMES.map { line.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: continue
            val url = line.substring(idx).trim()
            var name = line.substring(0, idx).trim().trimEnd('|', ',', ';', '=', '\t', ' ').trim()
            if (name.isEmpty() && extName != null) name = extName
            extName = null
            if (name.isEmpty()) {
                // Chỉ có link: lấy tên từ cuối đường dẫn, vd .../radio/vov4-tay-nguyen -> "VOV4 TAY NGUYEN"
                val slug = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
                name = if (url.contains("/radio/") && slug.isNotEmpty()) slug.replace('-', ' ').uppercase() else "Kênh " + (out.size + 1)
            }
            out.add(Entry(null, name, KIND_STATION, url))
        }
        return out
    }

    // Tải danh sách kênh từ Google Drive. Lỗi / không phải danh sách hợp lệ -> trả null (dùng file trong máy)
    private fun fetchOnline(): String? {
        for (u in ONLINE_URLS) {
            try {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 7000
                c.readTimeout = 7000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                try {
                    if (c.responseCode != 200) continue
                    val t = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val head = t.trimStart('\uFEFF', ' ', '\n', '\r', '\t').take(15).lowercase()
                    if (head.startsWith("<!doctype") || head.startsWith("<html")) continue   // trang web, không phải file txt
                    if (parseStations(t).isNotEmpty()) return t
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
            }
        }
        return null
    }

    private fun loadVov() {
        inVov = true
        currentDir = null
        val token = ++loadToken
        pathV.text = "Đài VOV"
        Thread {
            var text: String? = null
            val vf = ensureVovFile()
            // Ưu tiên file online (Google Drive); tải được thì ghi đè file trong máy
            val online = fetchOnline()
            if (online != null) {
                text = online
                try { vf?.writeText(online, Charsets.UTF_8) } catch (e: Exception) {}
            }
            if (text == null) {
                try { if (vf != null && vf.isFile) text = vf.readText(Charsets.UTF_8) } catch (e: Exception) {}
            }
            if (text == null) {
                try { text = assets.open(VOV_FILE).bufferedReader(Charsets.UTF_8).use { it.readText() } } catch (e: Exception) {}
            }
            val list = if (text == null) emptyList() else parseStations(text)
            val items = ArrayList<Entry>()
            items.add(Entry(null, ".. (lên thư mục cha)", KIND_UP))
            items.addAll(list)
            if (list.isEmpty()) items.add(Entry(null, "Chưa có kênh. Sửa file: ${vf?.absolutePath ?: VOV_FILE}", KIND_INFO))
            runOnUiThread {
                if (token == loadToken && inVov) {
                    stations = list
                    browseDir = null
                    browseTracks = emptyList()
                    adapter.items = items
                    adapter.notifyDataSetChanged()
                    // Ưu tiên đưa tiêu điểm vào kênh đang phát, nếu không thì kênh đầu tiên
                    var idx = items.indexOfFirst { it.kind == KIND_STATION && it.url == currentStation?.url }
                    if (idx < 0) idx = if (items.size > 1) 1 else 0
                    (rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx, 0)
                    rv.postDelayed({ rv.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() }, 80)
                }
            }
        }.start()
    }

    private fun playStation(st: Entry, auto: Boolean = false) {
        val url = st.url ?: return
        ui.removeCallbacks(retryRunnable)
        cancelSniffer()
        val token = ++retryToken
        if (!auto) { retryCount = 0; lastErr = "" }   // người dùng chủ động chọn/bấm Play: tính lại từ đầu
        currentStation = st
        current = null
        ++metaToken
        ready = false
        try { mp?.release() } catch (e: Exception) {}
        mp = null
        releaseExo()
        // Giao diện giữ nguyên: dùng chính các ô tên bài / nghệ sĩ / thanh tua / thời gian
        titleV.text = st.label
        artistV.text = "Đài trực tuyến"
        seek.isEnabled = false
        seek.max = 1
        seek.progress = 0
        if (isDirectStream(url)) {
            timeV.text = "Đang kết nối..."
            startStream(st, url, null, token)
        } else if (isVovPage(url)) {
            sniffPlay(st, url, token, auto)
        } else {
            // Link lạ (zeno.fm, icecast/shoutcast, .pls, .m3u, .asx, .xspf, trang web có trình phát...): dò loại link rồi mới phát
            timeV.text = "Đang phân tích link..."
            resolving = true
            Thread {
                val r = try { resolveMedia(url) } catch (e: Throwable) { Resolved(url, null) }
                runOnUiThread {
                    if (token != retryToken) return@runOnUiThread
                    resolving = false
                    if (r.sniff) sniffPlay(st, url, token, auto)
                    else {
                        timeV.text = "Đang kết nối..."
                        startStream(st, r.url, null, token, null, r.mime)
                    }
                }
            }.start()
        }
        updatePlayIcon()
        adapter.notifyDataSetChanged()
    }

    // Trang web VOV: mở WebView ẩn dò link m3u8 (có nhớ link đã dò)
    private fun sniffPlay(st: Entry, url: String, token: Int, auto: Boolean) {
        val key = "res_" + url
        val cached = if (auto) null else prefs.getString(key, null)
        if (auto) prefs.edit().remove(key).apply()   // kết nối lại: bỏ link cũ, lấy link mới
        if (cached != null) {
            timeV.text = "Đang kết nối..."
            startStream(st, cached, prefs.getString("ua", null), token, url)
        } else {
            timeV.text = "Đang tìm link đài..."
            resolving = true
            resolveStream(url) { real, ua ->
                resolving = false
                if (token != retryToken) return@resolveStream
                if (real == null) {
                    scheduleRetry()
                } else {
                    prefs.edit().putString(key, real).putString("ua", ua).apply()
                    timeV.text = "Đang kết nối..."
                    startStream(st, real, ua, token, url)
                }
            }
        }
    }

    // Link có đuôi / giao thức nhận biết được thì phát thẳng
    private fun isDirectStream(u: String): Boolean {
        val l = u.lowercase()
        if (l.startsWith("rtsp://") || l.startsWith("rtsps://")) return true
        return listOf(".m3u8", ".mp3", ".aac", ".m4a", ".ogg", ".opus", ".flac", ".wav", ".mpd", ".ism").any { l.contains(it) }
    }

    private fun isVovPage(u: String): Boolean {
        val l = u.lowercase()
        return l.contains("vovmedia.vn") && l.contains("/radio/")
    }

    // ---- Dò loại link: luồng âm thanh / danh sách phát (pls, m3u, asx, xspf) / trang web ----
    private class Resolved(val url: String, val mime: String?, val sniff: Boolean = false)
    private class Probe(val kind: Int, val url: String, val mime: String? = null, val items: List<String> = emptyList())
    // kind: 0 = luồng phát được, 1 = danh sách phát, 2 = trang web

    private fun absUrl(base: String, ref: String): String =
        try { URL(URL(base), ref.trim()).toString() } catch (e: Exception) { ref.trim() }

    // Mở kết nối, tự theo chuyển hướng (kể cả http <-> https)
    private fun openFollow(u0: String): HttpURLConnection? {
        var u = u0
        for (i in 0..5) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "*/*")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc == null) return null
                u = absUrl(u, loc)
                continue
            }
            if (code !in 200..299) { c.disconnect(); return null }
            return c
        }
        return null
    }

    private fun probe(u: String): Probe {
        val c = try { openFollow(u) } catch (e: Exception) { null } ?: return Probe(0, u)
        val fin = c.url.toString()
        try {
            val ct = (c.contentType ?: "").substringBefore(';').trim().lowercase()
            if (ct == "application/dash+xml") return Probe(0, fin, MimeTypes.APPLICATION_MPD)
            if (ct == "application/vnd.ms-sstr+xml") return Probe(0, fin, MimeTypes.APPLICATION_SS)
            if (ct !in PLAYLIST_CT && (ct.startsWith("audio/") || ct.startsWith("video/") || ct == "application/ogg")) return Probe(0, fin)
            if (c.getHeaderField("icy-name") != null || c.getHeaderField("icy-metaint") != null) return Probe(0, fin)
            val ins = c.inputStream
            val buf = java.io.ByteArrayOutputStream()
            val tmp = ByteArray(8192)
            var total = 0
            var checked = false
            while (total < 400_000) {
                val r = ins.read(tmp)
                if (r < 0) break
                buf.write(tmp, 0, r)
                total += r
                if (!checked && total >= 512) {
                    checked = true
                    // Có byte điều khiển = dữ liệu nhị phân = luồng âm thanh
                    val b = buf.toByteArray()
                    for (i in 0 until 512) {
                        val x = b[i].toInt() and 0xFF
                        if (x < 9 || x in 14..31) return Probe(0, fin)
                    }
                }
            }
            if (!checked) {
                val b = buf.toByteArray()
                for (x0 in b) { val x = x0.toInt() and 0xFF; if (x < 9 || x in 14..31) return Probe(0, fin) }
            }
            return classify(String(buf.toByteArray(), Charsets.UTF_8), fin)
        } catch (e: Exception) {
            return Probe(0, fin)
        } finally {
            try { c.disconnect() } catch (e: Exception) {}
        }
    }

    private fun classify(text: String, fin: String): Probe {
        val t = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        val low = t.lowercase()
        if (low.startsWith("#extm3u") || low.startsWith("#ext-x-")) {
            if (low.contains("#ext-x-")) return Probe(0, fin, MimeTypes.APPLICATION_M3U8)   // HLS
            return Probe(1, fin, null, t.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { absUrl(fin, it) })
        }
        if (low.startsWith("[playlist]")) {
            val items = Regex("(?im)^\\s*file\\d+\\s*=\\s*(\\S.*)$").findAll(t).map { absUrl(fin, it.groupValues[1].trim()) }.toList()
            return Probe(1, fin, null, items)
        }
        if (low.contains("<mpd")) return Probe(0, fin, MimeTypes.APPLICATION_MPD)
        if (low.contains("<asx")) {
            val items = Regex("(?i)href\\s*=\\s*[\"']([^\"']+)[\"']").findAll(t).map { absUrl(fin, it.groupValues[1]) }.toList()
            return Probe(1, fin, null, items)
        }
        if (low.contains("<location>")) {
            val items = Regex("(?i)<location>\\s*([^<]+?)\\s*</location>").findAll(t).map { absUrl(fin, it.groupValues[1]) }.toList()
            return Probe(1, fin, null, items)
        }
        val head = low.take(3000)
        if (head.contains("<html") || head.contains("<!doctype html") || head.contains("<body") || head.contains("<head")) {
            val x = t.replace("\\/", "/").replace("&amp;", "&")
            val found = LinkedHashSet<String>()
            Regex("(?i)<meta[^>]+og:audio[^>]+content=[\"']([^\"']+)").findAll(x).forEach { found.add(absUrl(fin, it.groupValues[1])) }
            Regex("(?i)<(?:audio|source)[^>]+src=[\"']([^\"']+)").findAll(x).forEach { found.add(absUrl(fin, it.groupValues[1])) }
            Regex("(?i)https?://[^\"'\\s<>\\\\)]+?\\.(?:m3u8|mp3|aac|mpd|pls|m3u)(?:\\?[^\"'\\s<>\\\\)]*)?").findAll(x).forEach { found.add(it.value) }
            return Probe(2, fin, null, found.take(5).toList())
        }
        // Văn bản thuần chỉ gồm các link
        val urls = t.lines().map { it.trim() }.filter { it.startsWith("http", true) || it.startsWith("rtsp", true) }
        if (urls.isNotEmpty()) return Probe(1, fin, null, urls)
        return Probe(0, fin)
    }

    private fun resolveMedia(u: String, depth: Int = 0): Resolved {
        if (depth > 3) return Resolved(u, null)
        if (isDirectStream(u)) {
            // vẫn dò để lấy đúng loại (HLS không có đuôi .m3u8 ở phần đường dẫn...) chỉ khi link là danh sách phát
            val path = u.lowercase().substringBefore('?')
            if (!(path.endsWith(".pls") || path.endsWith(".m3u") || path.endsWith(".asx") || path.endsWith(".xspf"))) return Resolved(u, null)
        }
        val p = probe(u)
        if (p.kind == 0) return Resolved(p.url, p.mime)
        for (c in p.items) {
            val r = resolveMedia(c, depth + 1)
            if (!r.sniff) return r
        }
        return if (p.kind == 2) Resolved(u, null, true) else Resolved(u, null)
    }

    private var lastErr = ""

    // Mỗi lần thử lại đổi cách kết nối (Referer / User-Agent / http thay https) để vượt các máy chủ kén khách
    private fun startStream(st: Entry, url0: String, ua0: String?, token: Int, referer: String? = null, mime: String? = null) {
        try {
            // Ưu tiên cách kết nối đã phát thành công lần trước của kênh này; lỗi mới thử cách kế tiếp
            val vKey = "var_" + (st.url ?: url0)
            val saved = prefs.getInt(vKey, 0)
            val variant = (saved + retryCount) % 4
            var url = url0
            var ua: String? = ua0
            var ref: String? = referer ?: "https://vovmedia.vn/"
            when (variant) {
                1 -> { ua = "VLC/3.0.18 LibVLC/3.0.18"; ref = null }
                2 -> { ua = UA; ref = null; if (mime == null && url.startsWith("https://", true)) url = "http://" + url.substring(8) }
                3 -> { ua = null; ref = null }
            }
            val http = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)   // link VOV chuyển hướng sang CDN khác
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000)
            if (!ua.isNullOrEmpty()) http.setUserAgent(ua)
            if (ref != null) http.setDefaultRequestProperties(mapOf("Referer" to ref))
            val player = ExoPlayer.Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(http))
                .setLoadControl(DefaultLoadControl())
                .build()
            player.setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).setUsage(C.USAGE_MEDIA).build(), true)
            player.setWakeMode(C.WAKE_MODE_NETWORK)     // giữ CPU + Wi-Fi khi tắt màn hình
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (token != retryToken) return
                    when (state) {
                        Player.STATE_READY -> {
                            ready = true; retryCount = 0; timeV.text = "Trực tiếp"
                            if (variant != saved) prefs.edit().putInt(vKey, variant).apply()   // nhớ cách này cho lần sau
                        }
                        Player.STATE_BUFFERING -> timeV.text = if (ready) "Đang tải..." else "Đang kết nối..."
                        Player.STATE_ENDED -> scheduleRetry()
                        else -> {}
                    }
                    updatePlayIcon()
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (token != retryToken) return
                    updatePlayIcon()
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (token != retryToken) return
                    val cause = error.cause
                    lastErr = error.errorCodeName.removePrefix("ERROR_CODE_") +
                        (if (cause is HttpDataSource.InvalidResponseCodeException) " " + cause.responseCode else "")
                    ready = false
                    scheduleRetry()
                }
            })
            val mi = MediaItem.Builder().setUri(url)
            if (mime != null) mi.setMimeType(mime)
            player.setMediaItem(mi.build())
            player.playWhenReady = true
            player.prepare()
            exo = player
        } catch (e: Throwable) {
            toast("Lỗi mở kênh: " + st.label)
            timeV.text = "Lỗi kết nối"
        }
        updatePlayIcon()
    }

    // ---- Tự tìm link m3u8: mở trang VOV trong WebView ẩn, bắt request .m3u8 do trình phát của trang gửi ----
    private var sniffer: WebView? = null
    private var resolving = false
    private var sniffToken = 0

    private fun cancelSniffer() {
        ++sniffToken
        resolving = false
        val w = sniffer ?: return
        sniffer = null
        try { w.stopLoading(); w.loadUrl("about:blank"); w.destroy() } catch (e: Exception) {}
    }

    private fun resolveStream(pageUrl: String, done: (String?, String?) -> Unit) {
        val my = ++sniffToken
        var finished = false
        fun finish(real: String?, ua: String?) {
            if (finished || my != sniffToken) return
            finished = true
            cancelSniffer()
            done(real, ua)
        }
        try {
            val w = WebView(this)
            sniffer = w
            val st = w.settings
            st.javaScriptEnabled = true
            st.domStorageEnabled = true
            st.mediaPlaybackRequiresUserGesture = false
            st.cacheMode = WebSettings.LOAD_NO_CACHE
            val ua = st.userAgentString
            val clickJs = "(function(){var best=null,bl=1e9;var els=document.querySelectorAll('a,button,div,span,i,li');" +
                "for(var i=0;i<els.length;i++){var t=(els[i].innerText||'').trim().toLowerCase();" +
                "if(t.length<40&&(t.indexOf('nghe ngay')>=0||t.indexOf('nghe trực tuyến')>=0||t.indexOf('nghe radio')>=0||t.indexOf('nghe đài')>=0)){if(t.length<bl){best=els[i];bl=t.length;}}}" +
                "if(!best){best=document.querySelector('[class*=play],[id*=play],[aria-label*=play],[title*=Play]');}" +
                "if(best){best.click();}" +
                "var m=document.querySelectorAll('audio,video');for(var j=0;j<m.length;j++){try{m[j].muted=true;m[j].play();}catch(e){}}})();"
            w.webViewClient = object : WebViewClient() {
                // Android 4.4 gọi bản nhận String; bản kia dành cho API 21+
                @Suppress("OverridingDeprecatedMember", "DEPRECATION")
                override fun shouldInterceptRequest(view: WebView, url: String): WebResourceResponse? = intercept(url)

                private fun intercept(u: String): WebResourceResponse? {
                    val l = u.lowercase()
                    val path = l.substringBefore('?')
                    if (l.contains(".m3u8") || path.endsWith(".mpd") || path.endsWith(".mp3")) ui.post { finish(u, ua) }
                    // Chặn tải luồng thật để trang không phát tiếng song song với app
                    if (l.contains(".m3u8") || l.contains(".ts?") || l.endsWith(".ts") || l.contains(".aac") || path.endsWith(".mpd") || path.endsWith(".mp3")) {
                        return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                    }
                    return null
                }
                override fun onPageFinished(view: WebView, url: String?) {
                    // Thử bấm "Nghe ngay" nhiều lần phòng khi nút hiện chậm
                    for (i in 0..8) ui.postDelayed({ if (!finished && my == sniffToken) try { view.evaluateJavascript(clickJs, null) } catch (e: Exception) {} }, 1000L * i + 500)
                }
            }
            w.loadUrl(pageUrl)
            ui.postDelayed({ finish(null, null) }, 30000)
        } catch (e: Throwable) {
            toast("Máy không mở được WebView để lấy link đài")
            finish(null, null)
        }
    }

    private fun releaseExo() {
        val e = exo ?: return
        exo = null
        try { e.release() } catch (x: Throwable) {}
    }

    // Mất mạng / luồng bị ngắt: tự kết nối lại tối đa 5 lần, cách nhau 4 giây
    private val retryRunnable = Runnable {
        currentStation?.let { playStation(it, true) }
    }

    private fun scheduleRetry() {
        if (currentStation == null) return
        if (retryCount >= 5) {
            timeV.text = "Không phát được ($lastErr) - bấm Play để thử lại"
            releaseExo()
            ready = false
            updatePlayIcon()
            return
        }
        retryCount++
        timeV.text = "Lỗi" + (if (lastErr.isEmpty()) "" else " $lastErr") + ", thử lại ($retryCount/5)..."
        ui.removeCallbacks(retryRunnable)
        ui.postDelayed(retryRunnable, 2500)
    }

    private fun stopLive() {
        cancelSniffer()
        ++retryToken
        ui.removeCallbacks(retryRunnable)
        retryCount = 0
        releaseExo()
        ready = false
        timeV.text = "Đã dừng"
        updatePlayIcon()
    }

    // Chuyển từ đài sang nhạc trong máy: trả lại thanh tua / thời gian như cũ
    private fun leaveLive() {
        if (currentStation == null) return
        cancelSniffer()
        ++retryToken
        ui.removeCallbacks(retryRunnable)
        releaseExo()
        currentStation = null
        retryCount = 0
        seek.isEnabled = true
        timeV.text = "0:00 / 0:00"
        adapter.notifyDataSetChanged()
    }

    // ---------- Quét toàn bộ ổ lưu trữ (chỉ khi chọn "Lặp lại tất cả các thư mục") ----------

    private fun rootOf(f: File): File? =
        roots().map { it.first }.firstOrNull { f.path == it.path || f.path.startsWith(it.path + "/") }

    private fun ensureScan(f: File) {
        val root = rootOf(f) ?: return
        if (allCache.containsKey(root.path)) return
        if (scanning.putIfAbsent(root.path, true) != null) return
        Thread {
            val out = ArrayList<File>()
            scan(root, 0, out)
            allCache[root.path] = out.sortedBy { it.path.lowercase() }
            scanning.remove(root.path)
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun scan(d: File, depth: Int, out: MutableList<File>) {
        if (depth > 12) return
        val fs = d.listFiles() ?: return
        for (x in fs) {
            if (x.name.startsWith(".")) continue
            if (x.isDirectory) {
                if (x.name != "Android") scan(x, depth + 1, out)
            } else if (x.extension.lowercase() in EXT) out.add(x)
        }
    }

    // ---------- Tên bài / nghệ sĩ từ tag ----------

    private fun showMeta(f: File) {
        titleV.text = f.nameWithoutExtension
        artistV.text = f.parentFile?.name ?: ""
        val token = ++metaToken
        Thread {
            var title: String? = null
            var artist: String? = null
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.absolutePath)
                title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            } catch (e: Exception) {
            } finally {
                try { r.release() } catch (e: Exception) {}
            }
            val t = title
            val a = artist
            runOnUiThread {
                if (token == metaToken) {
                    if (!t.isNullOrBlank()) titleV.text = t
                    if (!a.isNullOrBlank()) artistV.text = a
                    syncService()
                }
            }
        }.start()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- Adapter ----------

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val text: TextView = v.findViewById(R.id.text)
    }

    inner class Adapter : RecyclerView.Adapter<VH>() {
        var items: List<Entry> = emptyList()

        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_entry, p, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = items[pos]
            h.text.text = e.label
            h.icon.setImageResource(when (e.kind) {
                KIND_FILE -> R.drawable.ic_music
                KIND_VOV, KIND_STATION -> R.drawable.ic_radio
                else -> R.drawable.ic_folder
            })
            val playing = (e.kind == KIND_FILE && e.file == current) ||
                (e.kind == KIND_STATION && e.url == currentStation?.url)
            val c = 0xFFFFFFFF.toInt()   // toàn bộ danh sách chữ trắng; bài đang phát phân biệt bằng chữ đậm
            h.text.setTextColor(c)
            h.text.setTypeface(null, if (playing) Typeface.BOLD else Typeface.NORMAL)
            h.icon.setColorFilter(c)
            h.itemView.setOnClickListener { onEntry(e) }
        }

        fun refresh(a: File?, b: File?) {
            items.forEachIndexed { i, e ->
                if (e.file != null && (e.file == a || e.file == b)) notifyItemChanged(i)
            }
        }
    }
}
