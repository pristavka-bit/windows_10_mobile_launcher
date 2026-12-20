package com.example.plitka

import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.*
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.*
import android.view.*
import android.view.animation.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.*
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.*
import androidx.recyclerview.widget.*
import androidx.viewpager2.widget.ViewPager2
import java.io.*
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.hypot

private const val MP = ViewGroup.LayoutParams.MATCH_PARENT
private const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

data class AppInfo(val label: String, val pkg: String)
data class Tile(val id: String, var size: Int)
private object SettingsRow
private object SysSettingsRow

class TileVH(val root: FrameLayout, val icon: ImageView, val big: TextView, val label: TextView, val back: TextView) : RecyclerView.ViewHolder(root) {
    var showBack = false; var live = false; var labelOn = false
}
class RowVH(v: View, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(v)

class WallpaperHostView(context: Context) : FrameLayout(context) {
    var wallpaperBitmap: Bitmap? = null
    var wallMode = 0 // 0=нет, 1=весь экран, 2=в плитках
    var baseBgColor = Color.BLACK
    var tileTintColor = Color.BLUE
    var dimAlpha = 60
    var tilesRecycler: RecyclerView? = null
    private val src = Rect(); private val dst = Rect(); private val clip = Rect()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG); private val tintPaint = Paint(); private val dimPaint = Paint()

    init { setWillNotDraw(false) }

    override fun dispatchDraw(canvas: Canvas) {
        val bmp = wallpaperBitmap
        canvas.drawColor(baseBgColor)
        if (bmp != null && (wallMode == 1 || wallMode == 2)) {
            val scale = maxOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val sw = bmp.width * scale; val sh = bmp.height * scale
            src.set(0, 0, bmp.width, bmp.height)
            dst.set(((width - sw) / 2).toInt(), ((height - sh) / 2).toInt(), ((width + sw) / 2).toInt(), ((height + sh) / 2).toInt())
            if (wallMode == 1) {
                canvas.drawBitmap(bmp, src, dst, bmpPaint)
                if (dimAlpha > 0) {
                    dimPaint.color = ColorUtils.setAlphaComponent(baseBgColor, dimAlpha)
                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
                }
            } else {
                tintPaint.color = tileTintColor
                tilesRecycler?.takeIf { it.visibility == View.VISIBLE }?.let { rv ->
                    for (i in 0 until rv.childCount) {
                        val c = rv.getChildAt(i)
                        if (c.alpha <= 0.01f) continue
                        val cw = c.width * c.scaleX; val ch = c.height * c.scaleY
                        val l = (rv.left + c.left + c.translationX + (c.width - cw) / 2f).toInt()
                        val t = (rv.top + c.top + c.translationY + (c.height - ch) / 2f).toInt()
                        clip.set(l, t, (l + cw).toInt(), (t + ch).toInt())
                        canvas.save(); canvas.clipRect(clip); canvas.drawBitmap(bmp, src, dst, bmpPaint); canvas.drawRect(clip, tintPaint); canvas.restore()
                    }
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
    private val palette = listOf("#1E6FD9", "#D6342C", "#2F9E44", "#E8710A", "#8E44AD", "#00897B", "#C2185B", "#5D6B78", "#6D4C41", "#00ACC1")
    private var accent = Color.parseColor("#1E6FD9")
    private var dark = true; private var wallMode = 0; private var trans = 25; private var dim = 30; private var cols = 4; private var mono = false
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
    private lateinit var settingsView: ScrollView

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            saveWall(it)
            if (wallMode == 0 || wallMode == 3) prefs.edit().putInt("wallMode", 2).apply()
            applyTheme()
            if (settingsView.visibility == View.VISIBLE) buildSettings()
        }
    }
    private val pkgReceiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) = reload() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fmt(p: String) = SimpleDateFormat(p, Locale.getDefault()).format(Date())
    private fun animOn() = prefs.getBoolean("anim", true) && ValueAnimator.areAnimatorsEnabled()
    private fun accentOf(a: String) = if (a == "system" && Build.VERSION.SDK_INT >= 31) resources.getColor(android.R.color.system_accent1_600, theme) else Color.parseColor(if (a == "system") palette[0] else a)
    private fun wallFile() = File(filesDir, "custom_wall.jpg")

    private fun saveWall(uri: Uri) {
        try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var s = 1; while (o.outWidth / s > 2000 || o.outHeight / s > 2000) s *= 2
            contentResolver.openInputStream(uri)?.use { inp ->
                BitmapFactory.decodeStream(inp, null, BitmapFactory.Options().apply { inSampleSize = s })?.let { b ->
                    FileOutputStream(wallFile()).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }; b.recycle()
                }
            }
        } catch (_: Exception) { Toast.makeText(this, "Ошибка загрузки фото", Toast.LENGTH_SHORT).show() }
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s); loadApps(); loadTiles()
        val pad = dp(10)
        tilesRv = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, cols).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(p: Int) = minOf(tiles[p].size, cols) }
            }
            adapter = TileAdapter(); clipToPadding = false; setPadding(pad - gap / 2, dp(28), pad - gap / 2, dp(80))
            addOnScrollListener(object : RecyclerView.OnScrollListener() { override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) { if (wallMode == 2) wallHost.invalidate() } })
        }
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(15, 0) {
            override fun isLongPressDragEnabled() = editing
            override fun onMove(rv: RecyclerView, v: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val a = v.bindingAdapterPosition; val b = t.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                tiles.add(b, tiles.removeAt(a)); rv.adapter!!.notifyItemMoved(a, b); wallHost.invalidate(); return true
            }
            override fun onSwiped(v: RecyclerView.ViewHolder, d: Int) {}
            override fun clearView(rv: RecyclerView, v: RecyclerView.ViewHolder) { super.clearView(rv, v); saveTiles(); wallHost.invalidate() }
        }).attachToRecyclerView(tilesRv)

        listRv = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@MainActivity); adapter = ListAdapter(); clipToPadding = false; setPadding(0, dp(28), 0, dp(40)) }
        pager = ViewPager2(this).apply {
            adapter = Pages(listOf(tilesRv, listRv))
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() { override fun onPageScrolled(p: Int, o: Float, px: Int) { if (wallMode == 2) wallHost.invalidate() } })
        }
        settingsView = ScrollView(this).apply { visibility = View.GONE; isClickable = true }
        wallHost = WallpaperHostView(this).apply { tilesRecycler = tilesRv; addView(pager, FrameLayout.LayoutParams(MP, MP)); addView(settingsView, FrameLayout.LayoutParams(MP, MP)) }
        setContentView(wallHost); applyTheme()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                settingsView.visibility == View.VISIBLE -> toggleSettings(false)
                editing -> { editing = false; tilesRv.adapter!!.notifyDataSetChanged(); wallHost.invalidate() }
                pager.currentItem != 0 -> pager.currentItem = 0
                else -> Unit
            }
        }})
        ContextCompat.registerReceiver(this, pkgReceiver, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package") }, ContextCompat.RECEIVER_NOT_EXPORTED)
        tilesRv.doOnLayout { playIn(tilesRv) }
    } 
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); toggleSettings(false); editing = false; tilesRv.adapter!!.notifyDataSetChanged(); if (pager.currentItem != 0) pager.currentItem = 0 else tilesRv.smoothScrollToPosition(0) }
    override fun onResume() { super.onResume(); handler.post(ticker); awayRv?.let { playIn(it); awayRv = null } }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }
    override fun onDestroy() { super.onDestroy(); unregisterReceiver(pkgReceiver) }

    private fun applyTheme() {
        accent = accentOf(prefs.getString("acc", palette[0]) ?: palette[0])
        dark = prefs.getBoolean("dark", true); wallMode = prefs.getInt("wallMode", 0)
        trans = prefs.getInt("tr", 25); dim = prefs.getInt("dim", 30); cols = prefs.getInt("cols", 4); mono = prefs.getBoolean("mono", false)
        (tilesRv.layoutManager as GridLayoutManager).spanCount = cols
        val bmp = if ((wallMode == 1 || wallMode == 2) && wallFile().exists()) BitmapFactory.decodeFile(wallFile().absolutePath) else null
        wallHost.wallpaperBitmap = bmp; wallHost.baseBgColor = if (wallMode == 3) Color.TRANSPARENT else bg
        wallHost.wallMode = if (bmp != null) wallMode else 0; wallHost.tileTintColor = tileColor; wallHost.dimAlpha = 255 * dim / 100
        if (wallMode == 3) { window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER); window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) }
        else { window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER); window.setBackgroundDrawable(ColorDrawable(bg)) }
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = !dark && wallMode != 1; isAppearanceLightNavigationBars = !dark && wallMode != 1 }
        listRv.setBackgroundColor(if (wallMode == 1 || wallMode == 3) ColorUtils.setAlphaComponent(bg, 0xCC) else Color.TRANSPARENT)
        wallHost.invalidate(); tilesRv.adapter!!.notifyDataSetChanged(); listRv.adapter!!.notifyDataSetChanged()
    }

    private fun buildSettings() {
        fun tv(t: String, sp: Float, c: Int = fg, l: Boolean = false) = TextView(this).apply { text = t; textSize = sp; setTextColor(c); if (l) typeface = thin }
        fun head(t: String) = tv(t, 14f, Color.GRAY).apply { setPadding(0, dp(20), 0, dp(8)) }
        fun chip(t: String, on: Boolean, f: () -> Unit) = TextView(this).apply {
            text = t; textSize = 15f; setTextColor(if (on) Color.WHITE else fg)
            setBackgroundColor(if (on) accent else ColorUtils.setAlphaComponent(fg, 0x22))
            setPadding(dp(14), dp(10), dp(14), dp(10)); setOnClickListener { f() }
        }
        fun row(vararg v: View) = LinearLayout(this).apply { v.forEach { addView(it, LinearLayout.LayoutParams(WC, WC).apply { rightMargin = dp(8) }) } }
        fun sw(t: String, on: Boolean, f: (Boolean) -> Unit) = SwitchCompat(this).apply { text = t; textSize = 16f; setTextColor(fg); isChecked = on; setOnCheckedChangeListener { _, b -> f(b) } }

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(48)) }
        col.addView(tv("Персонализация", 34f, fg, true))
        col.addView(head("Цвет акцента"))
        val cur = prefs.getString("acc", palette[0])
        val grid = GridLayout(this).apply { columnCount = 6 }
        (palette + if (Build.VERSION.SDK_INT >= 31) listOf("system") else emptyList()).forEach { c ->
            grid.addView(View(this).apply {
                background = GradientDrawable().apply { setColor(accentOf(c)); setStroke(dp(3), if (c == cur) fg else Color.TRANSPARENT) }
                setOnClickListener { prefs.edit().putString("acc", c).apply(); applyTheme(); buildSettings() }
            }, GridLayout.LayoutParams().apply { width = dp(44); height = dp(44); setMargins(0, 0, dp(8), dp(8)) })
        }
        col.addView(grid)
        col.addView(head("Фон и обои"))
        col.addView(row(chip("Тёмный", dark) { prefs.edit().putBoolean("dark", true).apply(); applyTheme(); buildSettings() }, chip("Светлый", !dark) { prefs.edit().putBoolean("dark", false).apply(); applyTheme(); buildSettings() }))
        col.addView(row(chip("Выбрать фото", false) { pickImage.launch("image/*") }, chip("Системные", wallMode == 3) { prefs.edit().putInt("wallMode", 3).apply(); applyTheme(); buildSettings() }).apply { setPadding(0, dp(8), 0, 0) })
        col.addView(row(chip("Нет", wallMode == 0) { prefs.edit().putInt("wallMode", 0).apply(); applyTheme(); buildSettings() }, chip("В плитках", wallMode == 2) { if (!wallFile().exists()) pickImage.launch("image/*") else { prefs.edit().putInt("wallMode", 2).apply(); applyTheme(); buildSettings() } }, chip("Весь экран", wallMode == 1) { if (!wallFile().exists()) pickImage.launch("image/*") else { prefs.edit().putInt("wallMode", 1).apply(); applyTheme(); buildSettings() } }).apply { setPadding(0, dp(8), 0, 0) })

        val tTr = tv("Прозрачность плиток: $trans%", 14f).apply { setPadding(0, dp(14), 0, 0) }; col.addView(tTr)
        col.addView(SeekBar(this).apply { max = 90; progress = trans; setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { trans = p; tTr.text = "Прозрачность плиток: $p%" }; override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) { prefs.edit().putInt("tr", trans).apply(); applyTheme() } }) })
        if (wallMode == 1) {
            val tDm = tv("Затемнение обоев: $dim%", 14f).apply { setPadding(0, dp(10), 0, 0) }; col.addView(tDm)
            col.addView(SeekBar(this).apply { max = 85; progress = dim; setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { dim = p; tDm.text = "Затемнение обоев: $p%" }; override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) { prefs.edit().putInt("dim", dim).apply(); applyTheme() } }) })
        }
        col.addView(head("Сетка и значки"))
        col.addView(row(chip("4 колонки", cols == 4) { prefs.edit().putInt("cols", 4).apply(); applyTheme(); buildSettings() }, chip("6 колонок", cols == 6) { prefs.edit().putInt("cols", 6).apply(); applyTheme(); buildSettings() }))
        col.addView(sw("Белые монохромные значки", mono) { prefs.edit().putBoolean("mono", it).apply(); applyTheme() }.apply { setPadding(0, dp(10), 0, 0) })
        col.addView(sw("Анимации плиток", prefs.getBoolean("anim", true)) { prefs.edit().putBoolean("anim", it).apply() })
        col.addView(chip("Сбросить плитки", false) { prefs.edit().remove("tiles").apply(); tiles.clear(); loadTiles(); tilesRv.adapter!!.notifyDataSetChanged(); Toast.makeText(this, "Сброшено", Toast.LENGTH_SHORT).show() }.apply { setPadding(dp(14), dp(10), dp(14), dp(10)) })
        settingsView.setBackgroundColor(bg); settingsView.removeAllViews(); settingsView.addView(col)
    }

    private fun toggleSettings(show: Boolean) {
        if (show) { buildSettings(); settingsView.visibility = View.VISIBLE }
        else settingsView.visibility = View.GONE
    }

    private fun playIn(rv: RecyclerView) {
        val kids = (0 until rv.childCount).map { rv.getChildAt(it) }
        if (!animOn()) { kids.forEach { it.alpha = 1f; it.rotationY = 0f }; wallHost.invalidate(); return }
        kids.forEachIndexed { idx, v ->
            v.cameraDistance = 12000f * resources.displayMetrics.density; v.pivotX = -v.left.toFloat(); v.pivotY = v.height / 2f; v.rotationY = -75f; v.alpha = 0f
            v.animate().rotationY(0f).alpha(1f).setStartDelay(minOf(idx * 18L, 260L)).setDuration(280).setInterpolator(DecelerateInterpolator()).setUpdateListener { if (wallMode == 2) wallHost.invalidate() }.withEndAction { v.pivotX = v.width / 2f; v.pivotY = v.height / 2f; if (wallMode == 2) wallHost.invalidate() }.start()
        }
    }

    private fun loadApps() {
        apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { AppInfo(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }.filter { it.pkg != packageName }.distinctBy { it.pkg }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        val out = mutableListOf<Any>(SettingsRow, SysSettingsRow); var cur = ""
        for (a in apps) { val c = a.label.firstOrNull()?.takeIf { it.isLetter() }?.uppercase() ?: "#"; if (c != cur) { cur = c; out += c }; out += a }
        rows = out
    }

    private fun loadTiles() {
        val s = prefs.getString("tiles", null); val inst = apps.map { it.pkg }.toSet()
        if (s == null) { tiles += Tile("@clock", 2); tiles += Tile("@date", 2); apps.take(8).forEach { tiles += Tile(it.pkg, 1) } }
        else s.split(";").filter { it.isNotEmpty() }.forEach { val (id, sz) = it.split("|"); if (id.startsWith("@") || id in inst) tiles += Tile(id, sz.toInt()) }
    }

    private fun saveTiles() = prefs.edit().putString("tiles", tiles.joinToString(";") { "${it.id}|${it.size}" }).apply()
    private fun reload() { loadApps(); val inst = apps.map { it.pkg }.toSet(); tiles.removeAll { !it.id.startsWith("@") && it.id !in inst }; tilesRv.adapter!!.notifyDataSetChanged(); listRv.adapter!!.notifyDataSetChanged(); saveTiles() }

    private fun launch(id: String, from: View? = null, rv: RecyclerView? = null) {
        val i = try { when (id) { "@clock" -> Intent(AlarmClock.ACTION_SHOW_ALARMS); "@date" -> Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()); else -> packageManager.getLaunchIntentForPackage(id) } } catch (_: Exception) { null } ?: return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val o = from?.let { ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle() } 
        if (from != null && rv != null && animOn()) {
            awayRv = rv; (0 until rv.childCount).map { rv.getChildAt(it) }.sortedByDescending { hypot((it.left - from.left).toFloat(), (it.top - from.top).toFloat()) }
                .forEachIndexed { idx, v -> v.cameraDistance = 12000f * resources.displayMetrics.density; v.pivotX = -v.left.toFloat(); v.pivotY = v.height / 2f; v.animate().rotationY(-75f).alpha(0f).setStartDelay(minOf(idx * 10L, 150L)).setDuration(200).setInterpolator(AccelerateInterpolator()).setUpdateListener { if (wallMode == 2) wallHost.invalidate() }.start() }
            handler.postDelayed({ try { startActivity(i, o) } catch (_: Exception) { awayRv?.let { playIn(it) }; awayRv = null } }, 170)
        } else try { startActivity(i, o) } catch (_: Exception) {}
    }

    private val ticker = object : Runnable {
        var n = 0
        override fun run() {
            n++
            for (i in 0 until tilesRv.childCount) {
                val vh = tilesRv.getChildViewHolder(tilesRv.getChildAt(i)) as TileVH
                val p = vh.bindingAdapterPosition
                if (p >= 0) when (tiles[p].id) {
                    "@clock" -> { vh.big.text = fmt("HH:mm"); vh.label.text = fmt("EEEE"); vh.back.text = fmt("d MMMM") }
                    "@date" -> { vh.big.text = fmt("d"); vh.label.text = fmt("LLLL"); vh.back.text = fmt("LLLL yyyy") }
                    else -> { val l = apps.firstOrNull { it.pkg == tiles[p].id }?.label ?: tiles[p].id; vh.label.text = l; vh.back.text = l }
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    inner class TileAdapter : RecyclerView.Adapter<TileVH>() {
        override fun getItemCount() = tiles.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = TileVH(FrameLayout(p.context), ImageView(p.context), TextView(p.context).apply { textSize = 40f; setTextColor(Color.WHITE); typeface = thin; setPadding(dp(10), 0, dp(10), dp(22)) }, TextView(p.context).apply { textSize = 12f; setTextColor(Color.WHITE); setPadding(dp(8), 0, dp(8), dp(6)) }, TextView(p.context).apply { textSize = 22f; setTextColor(Color.WHITE); typeface = thin; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(10), 0) }).apply {
            root.addView(icon, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER)); root.addView(big, FrameLayout.LayoutParams(MP, MP, Gravity.BOTTOM or Gravity.START)); root.addView(label, FrameLayout.LayoutParams(MP, MP, Gravity.BOTTOM or Gravity.START)); root.addView(back, FrameLayout.LayoutParams(MP, MP))
        }
        override fun onBindViewHolder(vh: TileVH, p: Int) {
            val t = tiles[p]; val rowsN = if (t.size == 1) 1 else 2
            vh.root.layoutParams = GridLayoutManager.LayoutParams(MP, rowsN * (unit + gap) - gap).apply { setMargins(gap / 2, gap / 2, gap / 2, gap / 2) }
            vh.root.setBackgroundColor(if (wallMode == 2 && wallHost.wallpaperBitmap != null) Color.TRANSPARENT else tileColor)
            vh.root.alpha = 1f; vh.root.rotationX = 0f; vh.root.rotationY = 0f; vh.root.scaleX = if (editing) 0.94f else 1f; vh.root.scaleY = vh.root.scaleX
            vh.live = t.id.startsWith("@"); vh.labelOn = vh.live || t.size > 1
            vh.back.visibility = View.GONE; vh.big.visibility = if (vh.live) View.VISIBLE else View.GONE; vh.icon.visibility = if (!vh.live) View.VISIBLE else View.GONE; vh.label.visibility = if (vh.labelOn) View.VISIBLE else View.GONE
            if (!vh.live) {
                val side = if (t.size == 1) dp(36) else dp(52); vh.icon.layoutParams = FrameLayout.LayoutParams(side, side, Gravity.CENTER)
                try { vh.icon.setImageDrawable(packageManager.getApplicationIcon(t.id)); if (mono) vh.icon.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_ATOP) else vh.icon.clearColorFilter() } catch (_: Exception) {}
                vh.label.text = apps.firstOrNull { it.pkg == t.id }?.label ?: t.id
            } else if (t.id == "@clock") { vh.big.text = fmt("HH:mm"); vh.label.text = fmt("EEEE") } else { vh.big.text = fmt("d"); vh.label.text = fmt("LLLL") }
            vh.root.setOnClickListener {
                if (editing) PopupMenu(this@MainActivity, it).apply {
                    menu.add(0, 1, 0, "Маленькая"); menu.add(0, 2, 1, "Средняя"); menu.add(0, 4, 2, "Широкая"); menu.add(0, 11, 3, "Открепить")
                    setOnMenuItemClickListener { m -> val idx = vh.bindingAdapterPosition; if (idx >= 0) { if (m.itemId == 11) { tiles.removeAt(idx); notifyItemRemoved(idx) } else { tiles[idx].size = m.itemId; notifyItemChanged(idx) }; saveTiles(); wallHost.invalidate() }; true }
                }.show() else launch(t.id, it, tilesRv)
            }
            vh.root.setOnLongClickListener { if (!editing) { editing = true; notifyDataSetChanged(); wallHost.invalidate() }; true }
        }
    }

    inner class ListAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(p: Int) = if (rows[p] is String) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, t: Int): RecyclerView.ViewHolder {
            val c = parent.context
            if (t == 0) return object : RecyclerView.ViewHolder(TextView(c).apply { textSize = 24f; gravity = Gravity.CENTER; typeface = thin; background = GradientDrawable(); layoutParams = RecyclerView.LayoutParams(dp(44), dp(44)).apply { setMargins(dp(14), dp(12), 0, dp(2)) } }) {}
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), 0, dp(14), 0); layoutParams = RecyclerView.LayoutParams(MP, dp(56)) }
            val iv = ImageView(c).apply { setPadding(dp(5), dp(5), dp(5), dp(5)) }; val tv = TextView(c).apply { textSize = 20f; typeface = thin }
            row.addView(iv, LinearLayout.LayoutParams(dp(40), dp(40))); row.addView(tv, LinearLayout.LayoutParams(WC, WC).apply { leftMargin = dp(14) })
            return RowVH(row, iv, tv)
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val r = rows[p]; h.itemView.alpha = 1f; h.itemView.rotationY = 0f
            if (r is String) { (h.itemView as TextView).apply { text = r; setTextColor(accent); (background as GradientDrawable).setStroke(dp(2), accent) }; return }
            h as RowVH; h.icon.setBackgroundColor(accent); h.label.setTextColor(fg)
            when (r) {
                is SettingsRow -> { h.label.text = "Настройки Плитки"; h.icon.setImageResource(android.R.drawable.ic_menu_preferences); h.icon.setColorFilter(Color.WHITE); h.itemView.setOnClickListener { toggleSettings(true) } }
                is SysSettingsRow -> { h.label.text = "Настройки Android"; h.icon.setImageResource(android.R.drawable.ic_menu_manage); h.icon.setColorFilter(Color.WHITE); h.itemView.setOnClickListener { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
                is AppInfo -> {
                    h.label.text = r.label; try { h.icon.setImageDrawable(packageManager.getApplicationIcon(r.pkg)); if (mono) h.icon.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_ATOP) else h.icon.clearColorFilter() } catch (_: Exception) {}
                    h.itemView.setOnClickListener { launch(r.pkg, it, listRv) }
                    h.itemView.setOnLongClickListener {
                        PopupMenu(this@MainActivity, it).apply {
                            val pin = tiles.any { t -> t.id == r.pkg }
                            menu.add(0, 1, 0, if (pin) "Открепить" else "Закрепить на экране"); menu.add(0, 2, 1, "О приложении"); menu.add(0, 3, 2, "Удалить")
                            setOnMenuItemClickListener { m ->
                                when (m.itemId) {
                                    1 -> { val idx = tiles.indexOfFirst { t -> t.id == r.pkg }; if (idx >= 0) { tiles.removeAt(idx); tilesRv.adapter!!.notifyItemRemoved(idx) } else { tiles += Tile(r.pkg, 2); tilesRv.adapter!!.notifyItemInserted(tiles.size - 1); pager.currentItem = 0 }; saveTiles(); wallHost.invalidate() }
                                    2 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${r.pkg}")))
                                    3 -> startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${r.pkg}")))
                                }; true
                            }
                        }.show(); true
                    }
                }
            }
        }
    }

    class Pages(private val v: List<View>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = v.size; override fun getItemViewType(p: Int) = p
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(v[t].apply { layoutParams = RecyclerView.LayoutParams(MP, MP) }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {}
    }
} 
