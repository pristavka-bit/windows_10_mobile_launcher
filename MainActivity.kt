package com.example.plitka

import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.*
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.view.*
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.*
import androidx.viewpager2.widget.ViewPager2
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.hypot

private const val MP = ViewGroup.LayoutParams.MATCH_PARENT
private const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

data class AppInfo(val label: String, val pkg: String)
data class Tile(val id: String, var size: Int)
private object SettingsRow
private object SysSettingsRow

class TileVH(
    val root: FrameLayout, val icon: ImageView, val big: TextView,
    val label: TextView, val back: TextView
) : RecyclerView.ViewHolder(root) {
    var showBack = false
    var live = false
    var labelOn = false
}

class RowVH(v: View, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(v)

class WallpaperHostView(context: Context) : FrameLayout(context) {
    var wallpaperBitmap: Bitmap? = null
    var wallMode: Int = 0
    var baseBgColor: Int = Color.BLACK
    var tileTintColor: Int = Color.BLUE
    var dimAlpha: Int = 60
    var tilesRecycler: RecyclerView? = null

    private val srcRect = Rect()
    private val dstRect = Rect()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint()
    private val dimPaint = Paint()
    private val tileClipRect = Rect()

    init {
        setWillNotDraw(false)
    }

    private fun computeCenterCropRect(bmp: Bitmap, viewW: Int, viewH: Int) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val scale = maxOf(viewW / bw, viewH / bh)
        val scaledW = bw * scale
        val scaledH = bh * scale
        val dx = ((viewW - scaledW) / 2f).toInt()
        val dy = ((viewH - scaledH) / 2f).toInt()
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(dx, dy, (dx + scaledW).toInt(), (dy + scaledH).toInt())
    }

    override fun dispatchDraw(canvas: Canvas) {
        val bmp = wallpaperBitmap
        canvas.drawColor(baseBgColor)

        if (bmp != null && wallMode == 1) {
            computeCenterCropRect(bmp, width, height)
            canvas.drawBitmap(bmp, srcRect, dstRect, paint)
            if (dimAlpha > 0) {
                dimPaint.color = ColorUtils.setAlphaComponent(baseBgColor, dimAlpha)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            }
        } else if (bmp != null && wallMode == 2) {
            computeCenterCropRect(bmp, width, height)
            tintPaint.color = tileTintColor
            val rv = tilesRecycler
            if (rv != null && rv.visibility == View.VISIBLE) {
                for (i in 0 until rv.childCount) {
                    val child = rv.getChildAt(i)
                    if (child.alpha <= 0.01f) continue
                    val cx = rv.left + child.left + child.translationX
                    val cy = rv.top + child.top + child.translationY
                    val cw = child.width * child.scaleX
                    val ch = child.height * child.scaleY
                    val left = (cx + (child.width - cw) / 2f).toInt()
                    val top = (cy + (child.height - ch) / 2f).toInt()
                    tileClipRect.set(left, top, (left + cw).toInt(), (top + ch).toInt())

                    canvas.save()
                    canvas.clipRect(tileClipRect)
                    canvas.drawBitmap(bmp, srcRect, dstRect, paint)
                    canvas.drawRect(tileClipRect, tintPaint)
                    canvas.restore()
                }
            }
        }
        super.dispatchDraw(canvas)
    }
}

class MainActivity : AppCompatActivity() {
    private val tiles = mutableListOf<Tile>()
    private var apps = listOf<AppInfo>()
    private var rows = listOf<Any>()
    private var editing = false
    private var awayRv: RecyclerView? = null

    private val palette = listOf(
        "#1E6FD9", "#D6342C", "#2F9E44", "#E8710A", "#8E44AD",
        "#00897B", "#C2185B", "#5D6B78", "#6D4C41", "#00ACC1"
    )
    private var accent = Color.parseColor("#1E6FD9")
    private var dark = true
    private var wallMode = 0
    private var trans = 25
    private var dim = 30
    private var cols = 4
    private var monoIcons = false

    private val bg get() = if (dark) Color.BLACK else Color.WHITE
    private val fg get() = if (dark) Color.WHITE else Color.BLACK
    private val tileColor get() = ColorUtils.setAlphaComponent(accent, 255 * (100 - trans) / 100)

    private val handler = Handler(Looper.getMainLooper())
    private val gap by lazy { dp(6) }
    private val unit get() = (resources.displayMetrics.widthPixels - 2 * dp(10) - (cols - 1) * gap) / cols
    private val prefs by lazy { getSharedPreferences("plitka", MODE_PRIVATE) }
    private val thin = Typeface.create("sans-serif-light", Typeface.NORMAL)

    private lateinit var wallHost: WallpaperHostView
    private lateinit var tilesRv: RecyclerView
    private lateinit var listRv: RecyclerView
    private lateinit var pager: ViewPager2
    private lateinit var helper: ItemTouchHelper
    private lateinit var settingsView: ScrollView

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            saveWallpaperFromUri(uri)
            if (wallMode == 0 || wallMode == 3) {
                prefs.edit().putInt("wallMode", 2).apply()
            }
            applyTheme()
            if (settingsView.visibility == View.VISIBLE) buildSettings()
        }
    }

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = reload()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fmt(p: String) = SimpleDateFormat(p, Locale.getDefault()).format(Date())
    private fun animOn() = prefs.getBoolean("anim", true) && ValueAnimator.areAnimatorsEnabled()
    private fun accentOf(a: String): Int =
        if (a == "system" && Build.VERSION.SDK_INT >= 31) resources.getColor(android.R.color.system_accent1_600, theme)
        else Color.parseColor(if (a == "system") palette[0] else a)

    private fun wallFile() = File(filesDir, "custom_wall.jpg")

    private fun saveWallpaperFromUri(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, opts)
                val maxSide = 2200
                var sample = 1
                while (opts.outWidth / sample > maxSide || opts.outHeight / sample > maxSide) {
                    sample *= 2
                }
                contentResolver.openInputStream(uri)?.use { input2 ->
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = BitmapFactory.decodeStream(input2, null, decodeOpts)
                    if (bmp != null) {
                        FileOutputStream(wallFile()).use { out ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                        }
                        bmp.recycle()
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось загрузить фото", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadWallpaperBitmap(): Bitmap? {
        val f = wallFile()
        if (!f.exists()) return null
        return try {
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (e: Exception) {
            null
        }
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        loadApps()
        loadTiles()
        val pad = dp(10)

        tilesRv = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, cols).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(p: Int) = minOf(tiles[p].size, cols)
                }
            }
            adapter = TileAdapter()
            clipToPadding = false
            setPadding(pad - gap / 2, dp(28), pad - gap / 2, dp(80))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (wallMode == 2) wallHost.invalidate()
                }
            })
        }

        helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            override fun isLongPressDragEnabled() = editing
            override fun onMove(rv: RecyclerView, v: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val a = v.bindingAdapterPosition val b = t.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                tiles.add(b, tiles.removeAt(a))
                rv.adapter!!.notifyItemMoved(a, b)
                wallHost.invalidate()
                return true
            }
            override fun onSwiped(v: RecyclerView.ViewHolder, d: Int) {}
            override fun clearView(rv: RecyclerView, v: RecyclerView.ViewHolder) {
                super.clearView(rv, v)
                saveTiles()
                wallHost.invalidate()
            }
        })
        helper.attachToRecyclerView(tilesRv)

        listRv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = ListAdapter()
            clipToPadding = false
            setPadding(0, dp(28), 0, dp(40))
        }

        pager = ViewPager2(this).apply {
            adapter = Pages(listOf(tilesRv, listRv))
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrolled(pos: Int, offset: Float, offsetPx: Int) {
                    if (wallMode == 2) wallHost.invalidate()
                }
            })
        }

        settingsView = ScrollView(this).apply { visibility = View.GONE; isClickable = true }

        wallHost = WallpaperHostView(this).apply {
            tilesRecycler = tilesRv
            addView(pager, FrameLayout.LayoutParams(MP, MP))
            addView(settingsView, FrameLayout.LayoutParams(MP, MP))
        }
        setContentView(wallHost)
        applyTheme()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (settingsView.visibility == View.VISIBLE) hideSettings()
                else if (editing) setEditing(false)
                else if (pager.currentItem != 0) pager.currentItem = 0
            }
        })
        val f = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        tilesRv.doOnLayout { playIn(tilesRv) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (settingsView.visibility == View.VISIBLE) hideSettings()
        if (editing) setEditing(false)
        if (pager.currentItem != 0) pager.currentItem = 0 else tilesRv.smoothScrollToPosition(0)
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
        awayRv?.let { playIn(it); awayRv = null }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(pkgReceiver)
    }

    private fun loadPrefs() {
        accent = accentOf(prefs.getString("acc", palette[0]) ?: palette[0])
        dark = prefs.getBoolean("dark", true)
        wallMode = prefs.getInt("wallMode", if (prefs.getBoolean("wall", false)) 3 else 0)
        trans = prefs.getInt("tr", 25)
        dim = prefs.getInt("dim", 30)
        cols = prefs.getInt("cols", 4)
        monoIcons = prefs.getBoolean("mono", false)
    }

    private fun applyTheme() {
        loadPrefs()

        val lm = tilesRv.layoutManager as GridLayoutManager
        if (lm.spanCount != cols) {
            lm.spanCount = cols
        }

        val bmp = if (wallMode == 1 || wallMode == 2) loadWallpaperBitmap() else null
        wallHost.wallpaperBitmap = bmp
        wallHost.baseBgColor = if (wallMode == 3) Color.TRANSPARENT else bg
        wallHost.wallMode = if (bmp != null) wallMode else 0
        wallHost.tileTintColor = tileColor
        wallHost.dimAlpha = 255 * dim / 100

        if (wallMode == 3) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(ColorDrawable(bg))
        }

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark && wallMode != 1
            isAppearanceLightNavigationBars = !dark && wallMode != 1
        }

        listRv.setBackgroundColor(
            if (wallMode == 1 || wallMode == 3) ColorUtils.setAlphaComponent(bg, 0xCC) else Color.TRANSPARENT
        )
        wallHost.invalidate()
        tilesRv.adapter!!.notifyDataSetChanged()
        listRv.adapter!!.notifyDataSetChanged()
    }

    private fun buildSettings() {
        fun text(t: String, sp: Float, c: Int = fg, light: Boolean = false) = TextView(this).apply {
            text = t; textSize = sp; setTextColor(c); if (light) typeface = thin
        }
        fun head(t: String) = text(t, 14f, Color.parseColor("#8D8D8D")).apply { setPadding(0, dp(22), 0, dp(8)) }
        fun chip(t: String, on: Boolean, f: () -> Unit) = TextView(this).apply {
            text = t; textSize = 15f
            setTextColor(if (on) Color.WHITE else fg)
            setBackgroundColor(if (on) accent else ColorUtils.setAlphaComponent(fg, 0x22))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { f() }
        }
        fun sw(t: String, on: Boolean, f: (Boolean) -> Unit) = SwitchCompat(this).apply {
            text = t; textSize = 16f; setTextColor(fg); isChecked = on
            setOnCheckedChangeListener { _, v -> f(v) }
        }
        fun chips(vararg items: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            items.forEach { addView(it, LinearLayout.LayoutParams(WC, WC).apply { rightMargin = dp(8) }) }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(48))
        }
        col.addView(text("Персонализация", 34f, fg, true))

        val prev = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#F6A04D"), Color.parseColor("#C2185B"), Color.parseColor("#2B5876"))
            )
        }
        repeat(3) {
            prev.addView(
                View(this).apply { setBackgroundColor(tileColor) },
                LinearLayout.LayoutParams(dp(64), dp(64)).apply { rightMargin = dp(8) }
            )
        }
        val squares = (0 until 3).map { prev.getChildAt(it) }
        col.addView(prev, LinearLayout.LayoutParams(MP, WC).apply { topMargin = dp(16) })

        col.addView(head("Цвет акцента"))
        val cur = prefs.getString("acc", palette[0]) ?: palette[0]
        val grid = GridLayout(this).apply { columnCount = 6 }
        val all = palette + (if (Build.VERSION.SDK_INT >= 31) listOf("system") else emptyList())
        for (c in all) {
            val v = View(this).apply {
                background = GradientDrawable().apply {
                    setColor(accentOf(c))
                    setStroke(dp(3), if (c == cur) fg else Color.TRANSPARENT)
                }
                setOnClickListener { prefs.edit().putString("acc", c).apply(); applyTheme(); buildSettings() }
            }
            grid.addView(v, GridLayout.LayoutParams().apply { width = dp(44); height = dp(44); setMargins(0, 0, dp(8), dp(8)) })
        }
        col.addView(grid)

        col.addView(head("Фон"))
        col.addView(chips(
            chip("Тёмный", dark) { prefs.edit().putBoolean("dark", true).apply(); applyTheme(); buildSettings() },
            chip("Светлый", !dark) { prefs.edit().putBoolean("dark", false).apply(); applyTheme(); buildSettings() }
        ))

        col.addView(head("Обои начального экрана"))
        val hasWall = wallFile().exists()
        col.addView(chips(
            chip("Выбрать фото", false) { pickImageLauncher.launch("image/*") },
            chip("Системные", wallMode == 3) {
                prefs.edit().putInt("wallMode", 3).apply(); applyTheme(); buildSettings()
            }
        ))

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        listOf(0 to "Нет", 2 to "В плитках", 1 to "Весь экран").forEach { (m, label) ->
            modeRow.addView(
                chip(label, wallMode == m) {
                    if ((m == 1 || m == 2) && !hasWall) {
                        pickImageLauncher.launch("image/*")
                    } else {
                        prefs.edit().putInt("wallMode", m).apply(); applyTheme(); buildSettings()
                    }
                },
                LinearLayout.LayoutParams(WC, WC).apply { rightMargin = dp(8) }
            )
        }
        col.addView(modeRow)

        val tvTrans = text("Прозрачность плиток: $trans%", 14f).apply { setPadding(0, dp(16), 0, 0) }
        col.addView(tvTrans)
        col.addView(SeekBar(this).apply {
            max = 90; progress = trans
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    trans = p
                    tvTrans.text = "Прозрачность плиток: $p%"
                    squares.forEach { it.setBackgroundColor(tileColor) }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    prefs.edit().putInt("tr", trans).apply() applyTheme()
                }
            })
        })

        if (wallMode == 1) {
            val tvDim = text("Затемнение обоев: $dim%", 14f).apply { setPadding(0, dp(12), 0, 0) }
            col.addView(tvDim)
            col.addView(SeekBar(this).apply {
                max = 85; progress = dim
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                        dim = p
                        tvDim.text = "Затемнение обоев: $p%"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {
                        prefs.edit().putInt("dim", dim).apply()
                        applyTheme()
                    }
                })
            })
        }

        col.addView(head("Сетка и значки"))
        col.addView(chips(
            chip("4 колонки (Обычная)", cols == 4) {
                prefs.edit().putInt("cols", 4).apply(); applyTheme(); buildSettings()
            },
            chip("6 колонок (Больше плиток)", cols == 6) {
                prefs.edit().putInt("cols", 6).apply(); applyTheme(); buildSettings()
            }
        ))

        col.addView(sw("Белые монохромные значки", monoIcons) {
            prefs.edit().putBoolean("mono", it).apply(); applyTheme()
        }.apply { setPadding(0, dp(12), 0, 0) })

        col.addView(head("Система и раскладка"))
        col.addView(sw("Анимации плиток и запуска", prefs.getBoolean("anim", true)) {
            prefs.edit().putBoolean("anim", it).apply()
        })
        col.addView(chips(chip("Сбросить плитки", false) {
            prefs.edit().remove("tiles").apply()
            tiles.clear()
            loadTiles()
            tilesRv.adapter!!.notifyDataSetChanged()
            Toast.makeText(this, "Плитки сброшены", Toast.LENGTH_SHORT).show()
        }).apply { setPadding(0, dp(12), 0, 0) })

        settingsView.setBackgroundColor(bg)
        settingsView.removeAllViews()
        settingsView.addView(col)
    }

    private fun showSettings() {
        buildSettings()
        settingsView.visibility = View.VISIBLE
        settingsView.cameraDistance = 12000f * resources.displayMetrics.density
        settingsView.pivotX = 0f
        if (animOn()) {
            settingsView.rotationY = -75f; settingsView.alpha = 0f
            settingsView.animate().rotationY(0f).alpha(1f).setDuration(260).setInterpolator(DecelerateInterpolator()).start()
        } else {
            settingsView.rotationY = 0f; settingsView.alpha = 1f
        }
    }

    private fun hideSettings() {
        if (animOn()) settingsView.animate().rotationY(-75f).alpha(0f).setDuration(200)
            .setInterpolator(AccelerateInterpolator()).withEndAction { settingsView.visibility = View.GONE }.start()
        else settingsView.visibility = View.GONE
    }

    private fun turnAway(rv: RecyclerView, tapped: View) {
        awayRv = rv
        val kids = (0 until rv.childCount).map { rv.getChildAt(it) }
        kids.sortedByDescending { hypot((it.left - tapped.left).toFloat(), (it.top - tapped.top).toFloat()) }
            .forEachIndexed { idx, v ->
                v.cameraDistance = 12000f * resources.displayMetrics.density
                v.pivotX = -v.left.toFloat(); v.pivotY = v.height / 2f
                v.animate().rotationY(-75f).alpha(0f).setStartDelay(minOf(idx * 10L, 150L))
                    .setDuration(200).setInterpolator(AccelerateInterpolator())
                    .setUpdateListener { if (wallMode == 2) wallHost.invalidate() }
                    .start()
            }
    }

    private fun playIn(rv: RecyclerView) {
        val kids = (0 until rv.childCount).map { rv.getChildAt(it) }
        if (!animOn()) {
            kids.forEach { it.alpha = 1f; it.rotationY = 0f }
            wallHost.invalidate()
            return
        }
        kids.forEachIndexed { idx, v ->
            v.cameraDistance = 12000f * resources.displayMetrics.density
            v.pivotX = -v.left.toFloat(); v.pivotY = v.height / 2f
            v.rotationY = -75f; v.alpha = 0f
            v.animate().rotationY(0f).alpha(1f).setStartDelay(minOf(idx * 18L, 260L))
                .setDuration(280).setInterpolator(DecelerateInterpolator())
                .setUpdateListener { if (wallMode == 2) wallHost.invalidate() }
                .withEndAction {
                    v.pivotX = v.width / 2f; v.pivotY = v.height / 2f
                    if (wallMode == 2) wallHost.invalidate()
                }.start()
        }
    }

    private fun loadApps() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = packageManager.queryIntentActivities(i, 0)
            .map { AppInfo(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        val out = mutableListOf<Any>()
        out += SettingsRow
        out += SysSettingsRow
        var cur = ""
        for (a in apps) {
            val c = a.label.firstOrNull()?.takeIf { it.isLetter() }?.uppercase() ?: "#"
            if (c != cur) { cur = c; out += c }
            out += a
        }
        rows = out
    }

    private fun loadTiles() {
        val s = prefs.getString("tiles", null)
        val installed = apps.map { it.pkg }.toSet()
        if (s == null) {
            tiles += Tile("@clock", 2); tiles += Tile("@date", 2)
            apps.take(8).forEach { tiles += Tile(it.pkg, 1) }
        } else s.split(";").filter { it.isNotEmpty() }.forEach {
            val (id, sz) = it.split("|")
            if (id.startsWith("@") || id in installed) tiles += Tile(id, sz.toInt())
        }
    }

    private fun saveTiles() =
        prefs.edit().putString("tiles", tiles.joinToString(";") { "${it.id}|${it.size}" }).apply()

    private fun reload() {
        loadApps()
        val inst = apps.map { it.pkg }.toSet()
        tiles.removeAll { !it.id.startsWith("@") && it.id !in inst }
        tilesRv.adapter!!.notifyDataSetChanged()
        listRv.adapter!!.notifyDataSetChanged()
        saveTiles()
    }

    private fun labelOf(pkg: String) = apps.firstOrNull { it.pkg == pkg }?.label ?: pkg

    private fun setEditing(v: Boolean) {
        editing = v
        tilesRv.adapter!!.notifyDataSetChanged()
        wallHost.invalidate()
    }

    private fun launch(id: String, from: View? = null, rv: RecyclerView? = null) {
        val i = try {
            when (id) {
                "@clock" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
                "@date" -> Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build())
                else -> packageManager.getLaunchIntentForPackage(id)
            }
        } catch (e: Exception) { null }
        if (i == null) { Toast.makeText(this, "Не удалось открыть", Toast.LENGTH_SHORT).show(); return }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = from?.let { ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle() }
        if (from != null && rv != null && animOn()) {
            turnAway(rv, from)
            handler.postDelayed({ start(i, opts) }, 170)
        } else start(i, opts)
    }

    private fun start(i: Intent, o: Bundle?) {
        try { startActivity(i, o) } catch (e: Exception) {
            Toast.makeText(this, "Не удалось открыть", Toast.LENGTH_SHORT).show()
            awayRv?.let { playIn(it) }; awayRv = null
        }
    }

    private fun togglePin(pkg: String) {
        val i = tiles.indexOfFirst { it.id == pkg }
        if (i >= 0) {
            tiles.removeAt(i); tilesRv.adapter!!.notifyItemRemoved(i)
        } else {
            tiles += Tile(pkg, 2); tilesRv.adapter!!.notifyItemInserted(tiles.size - 1)
            pager.currentItem = 0; tilesRv.scrollToPosition(tiles.size - 1)
        }
        saveTiles()
        wallHost.invalidate()
    }

    private val ticker = object : Runnable {
        var n = 0
        override fun run() {
            n++
            holders().forEach { vh ->
                val p = vh.bindingAdapterPosition
                if (p >= 0) setTexts(vh, tiles[p])
            }
            if (n % 4 == 0 && !editing) {
                holders().filter { val p = it.bindingAdapterPosition; p >= 0 && tiles[p].size > 1 }
                    .randomOrNull()?.let { flip(it) }
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun holders() = (0 until tilesRv.childCount).map { tilesRv.getChildViewHolder(tilesRv.getChildAt(it)) as TileVH }

    private fun setTexts(vh: TileVH, t: Tile) {
        when (t.id) {
            "@clock" -> { vh.big.text = fmt("HH:mm"); vh.label.text = fmt("EEEE"); vh.back.text = fmt("d MMMM") }
            "@date" -> { vh.big.text = fmt("d"); vh.label.text = fmt("LLLL"); vh.back.text = fmt("LLLL yyyy") }
            else -> { vh.label.text = labelOf(t.id); vh.back.text = labelOf(t.id) }
        }
    }

    private fun applyFace(vh: TileVH) {
        val front = !vh.showBack
        vh.back.visibility = if (front) View.GONE else View.VISIBLE
        vh.big.visibility = if (front && vh.live) View.VISIBLE else View.GONE
        vh.icon.visibility = if (front && !vh.live) View.VISIBLE else View.GONE
        vh.label.visibility = if (front && vh.labelOn) View.VISIBLE else View.GONE
    }

    private fun flip(vh: TileVH) {
        val r = vh.root
        r.pivotX = r.width / 2f; r.pivotY = r.height / 2f
        r.cameraDistance = 9000f * resources.displayMetrics.density
        r.animate().rotationX(90f).setDuration(180).withEndAction {
            vh.showBack = !vh.showBack
            applyFace(vh)
            r.rotationX = -90f 
