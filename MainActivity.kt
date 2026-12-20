package com.example.plitka

import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.*
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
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
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.*
import androidx.viewpager2.widget.ViewPager2
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.hypot

private const val MP = ViewGroup.LayoutParams.MATCH_PARENT
private const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

data class AppInfo(val label: String, val pkg: String)
/** id: имя пакета или "@clock" / "@date"; size: 1 малая, 2 средняя, 4 широкая, 5 большая; bare: прозрачный фон */
data class Tile(val id: String, var size: Int, var bare: Boolean = false)
private object SettingsRow

class TileVH(
    val root: FrameLayout, val icon: ImageView, val big: TextView,
    val label: TextView, val back: TextView
) : RecyclerView.ViewHolder(root) {
    var showBack = false
    var live = false
    var labelOn = false
}

class RowVH(v: View, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(v)

/** Раскладка плиток: клетки заполняются по порядку, 4 маленькие плитки складываются в блок 2×2. */
class TileLayoutManager(
    private val cols: () -> Int,
    private val gap: () -> Int,
    private val sizeOf: (Int) -> Int
) : RecyclerView.LayoutManager(), ItemTouchHelper.ViewDropHandler {
    private var rects = listOf<Rect>()
    private var contentHeight = 0
    private var scrollY = 0

    override fun generateDefaultLayoutParams() = RecyclerView.LayoutParams(WC, WC)
    override fun canScrollVertically() = true
    override fun prepareForDrop(view: View, target: View, x: Int, y: Int) {}

    private fun maxScroll() = maxOf(0, contentHeight + paddingTop + paddingBottom - height)

    private fun compute(count: Int) {
        val c = cols()
        val g = gap()
        val unit = (width - paddingLeft - paddingRight - (c - 1) * g) / c
        val occ = ArrayList<BooleanArray>()
        fun free(r: Int, col: Int, w: Int, h: Int): Boolean {
            for (rr in r until r + h) {
                if (rr >= occ.size) continue
                for (x in col until col + w) if (occ[rr][x]) return false
            }
            return true
        }
        val out = ArrayList<Rect>(count)
        var maxRow = 0
        for (i in 0 until count) {
            val sz = sizeOf(i)
            val w = when (sz) { 1 -> 1; 2 -> 2; else -> 4 }
            val h = when (sz) { 1 -> 1; 5 -> 4; else -> 2 }
            var r = 0
            var cc = 0
            var found = false
            while (!found) {
                cc = 0
                while (cc + w <= c) {
                    if (free(r, cc, w, h)) { found = true; break }
                    cc++
                }
                if (!found) r++
            }
            while (occ.size < r + h) occ.add(BooleanArray(c))
            for (rr in r until r + h) for (x in cc until cc + w) occ[rr][x] = true
            val left = cc * (unit + g)
            val top = r * (unit + g)
            out.add(Rect(left, top, left + w * unit + (w - 1) * g, top + h * unit + (h - 1) * g))
            maxRow = maxOf(maxRow, r + h)
        }
        rects = out
        contentHeight = if (maxRow == 0) 0 else maxRow * (unit + gap()) - gap()
    }

    private fun layoutVisible(recycler: RecyclerView.Recycler) {
        detachAndScrollAttachedViews(recycler)
        for (i in rects.indices) {
            val r = rects[i]
            val top = paddingTop + r.top - scrollY
            val bottom = paddingTop + r.bottom - scrollY
            if (bottom < 0 || top > height) continue
            val v = recycler.getViewForPosition(i)
            addView(v)
            v.measure(
                View.MeasureSpec.makeMeasureSpec(r.width(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(r.height(), View.MeasureSpec.EXACTLY)
            )
            layoutDecoratedWithMargins(v, paddingLeft + r.left, top, paddingLeft + r.right, bottom)
        }
    }

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        compute(state.itemCount)
        scrollY = scrollY.coerceIn(0, maxScroll())
        layoutVisible(recycler)
    }

    override fun scrollVerticallyBy(dy: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State): Int {
        val n = (scrollY + dy).coerceIn(0, maxScroll())
        val d = n - scrollY
        if (d != 0) { scrollY = n; layoutVisible(recycler) }
        return d
    }

    override fun scrollToPosition(position: Int) {
        scrollY = (rects.getOrNull(position)?.top ?: 0).coerceIn(0, maxScroll())
        requestLayout()
    }
}

class MainActivity : AppCompatActivity() {
    private val tiles = mutableListOf<Tile>()
    private var apps = listOf<AppInfo>()
    private var rows = listOf<Any>()          // String = буква, AppInfo = приложение, SettingsRow = пункт настроек
    private var editing = false
    private var awayRv: RecyclerView? = null  // список, который «улетел» при запуске приложения

    // настройки персонализации
    private val palette = listOf("#1E6FD9", "#D6342C", "#2F9E44", "#E8710A", "#8E44AD", "#00897B", "#C2185B", "#5D6B78", "#6D4C41", "#00ACC1")
    private var accent = Color.parseColor("#1E6FD9")
    private var dark = true
    private var wall = false
    private var trans = 0
    private val bg get() = if (dark) Color.BLACK else Color.WHITE
    private val fg get() = if (dark) Color.WHITE else Color.BLACK
    private val tileColor get() = ColorUtils.setAlphaComponent(accent, 255 * (100 - trans) / 100)

    private val handler = Handler(Looper.getMainLooper())
    private var cols = 4                      // 4 крупные или 6 мелких колонок
    private val gap get() = if (cols == 6) dp(3) else dp(4)
    private val unit get() = (resources.displayMetrics.widthPixels - 2 * dp(10) - (cols - 1) * gap) / cols
    private val prefs by lazy { getSharedPreferences("plitka", MODE_PRIVATE) }
    private val thin = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private lateinit var tilesRv: RecyclerView
    private lateinit var listRv: RecyclerView
    private lateinit var pager: ViewPager2
    private lateinit var helper: ItemTouchHelper
    private lateinit var settingsView: ScrollView
    private lateinit var backdrop: View
    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = reload()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fmt(p: String) = SimpleDateFormat(p, Locale.getDefault()).format(Date())
    private fun animOn() = prefs.getBoolean("anim", true) && ValueAnimator.areAnimatorsEnabled()
    private fun accentOf(a: String): Int =
        if (a == "system" && Build.VERSION.SDK_INT >= 31) resources.getColor(android.R.color.system_accent1_600, theme)
        else Color.parseColor(if (a == "system") palette[0] else a)

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        loadPrefs(); loadApps(); loadTiles()
        val pad = dp(10)

        tilesRv = RecyclerView(this).apply {
            layoutManager = TileLayoutManager({ cols }, { gap }, { tiles[it].size })
            adapter = TileAdapter()
            clipToPadding = false
            setPadding(pad, dp(24), pad, dp(80))
            (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        }
        helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            override fun isLongPressDragEnabled() = editing
            override fun onMove(rv: RecyclerView, v: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val a = v.bindingAdapterPosition
                val b = t.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                tiles.add(b, tiles.removeAt(a))
                rv.adapter!!.notifyItemMoved(a, b)
                return true
            }
            override fun onSwiped(v: RecyclerView.ViewHolder, d: Int) {}
            override fun clearView(rv: RecyclerView, v: RecyclerView.ViewHolder) {
                super.clearView(rv, v); saveTiles()
            }
        })
        helper.attachToRecyclerView(tilesRv)

        listRv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = ListAdapter()
            clipToPadding = false
            setPadding(0, dp(24), 0, dp(40))
        }
        pager = ViewPager2(this).apply { adapter = Pages(listOf(tilesRv, listRv)) }
        settingsView = ScrollView(this).apply { visibility = View.GONE; isClickable = true }
        backdrop = View(this)
        val root = FrameLayout(this)
        root.addView(backdrop, FrameLayout.LayoutParams(MP, MP))
        root.addView(pager, FrameLayout.LayoutParams(MP, MP))
        root.addView(settingsView, FrameLayout.LayoutParams(MP, MP))
        setContentView(root)
        applyTheme()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (settingsView.visibility == View.VISIBLE) hideSettings()
                else if (editing) setEditing(false)
                else if (pager.currentItem != 0) pager.currentItem = 0
            }
        })
        val f = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        tilesRv.doOnLayout { playIn(tilesRv) }   // плитки «въезжают» при запуске
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)   // кнопка «Домой»
        if (settingsView.visibility == View.VISIBLE) hideSettings()
        if (editing) setEditing(false)
        if (pager.currentItem != 0) pager.currentItem = 0 else tilesRv.smoothScrollBy(0, -100000)
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
        awayRv?.let { playIn(it); awayRv = null }   // возврат плиток после закрытия приложения
    }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }
    override fun onDestroy() { super.onDestroy(); unregisterReceiver(pkgReceiver) }

    // ---------- тема ----------
    private fun loadPrefs() {
        accent = accentOf(prefs.getString("acc", palette[0]) ?: palette[0])
        dark = prefs.getBoolean("dark", true)
        wall = prefs.getBoolean("wall", false)
        trans = prefs.getInt("tr", 0)
        cols = if (prefs.getInt("cols", 4) == 6) 6 else 4
    }

    private fun applyTheme() {
        loadPrefs()
        backdrop.setBackgroundColor(bg)
        backdrop.visibility = if (wall) View.GONE else View.VISIBLE
        val bar = if (wall) Color.TRANSPARENT else bg
        window.statusBarColor = bar
        window.navigationBarColor = bar
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        listRv.setBackgroundColor(if (wall) ColorUtils.setAlphaComponent(bg, 0xB8) else Color.TRANSPARENT)
        tilesRv.adapter!!.notifyDataSetChanged(); listRv.adapter!!.notifyDataSetChanged()
    }

    private fun applyGrid() {
        tilesRv.setPadding(dp(10), dp(24), dp(10), dp(80))
        tilesRv.adapter!!.notifyDataSetChanged()
    }

    // ---------- экран настроек ----------
    private fun buildSettings() {
        fun text(t: String, sp: Float, c: Int = fg, light: Boolean = false) = TextView(this).apply {
            text = t; textSize = sp; setTextColor(c); if (light) typeface = thin
        }
        fun head(t: String) = text(t, 14f, Color.parseColor("#8D8D8D")).apply { setPadding(0, dp(22), 0, dp(8)) }
        fun chip(t: String, on: Boolean, f: () -> Unit) = TextView(this).apply {
            text = t; textSize = 16f
            setTextColor(if (on) Color.WHITE else fg)
            setBackgroundColor(if (on) accent else ColorUtils.setAlphaComponent(fg, 0x22))
            setPadding(dp(18), dp(10), dp(18), dp(10))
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
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(40))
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
            prev.addView(View(this).apply { setBackgroundColor(tileColor) },
                LinearLayout.LayoutParams(dp(64), dp(64)).apply { rightMargin = dp(8) })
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
                    setColor(accentOf(c)); setStroke(dp(3), if (c == cur) fg else Color.TRANSPARENT)
                }
                setOnClickListener { prefs.edit().putString("acc", c).apply(); applyTheme(); buildSettings() }
            }
            grid.addView(v, GridLayout.LayoutParams().apply { width = dp(44); height = dp(44); setMargins(0, 0, dp(8), dp(8)) })
        }
        col.addView(grid)
        if (Build.VERSION.SDK_INT >= 31) col.addView(text("Последний цвет берётся из системных обоев", 12f, Color.parseColor("#8D8D8D")))

        col.addView(head("Тема"))
        col.addView(chips(
            chip("Тёмная", dark) { prefs.edit().putBoolean("dark", true).apply(); applyTheme(); buildSettings() },
            chip("Светлая", !dark) { prefs.edit().putBoolean("dark", false).apply(); applyTheme(); buildSettings() }
        ))

        col.addView(head("Начальный экран"))
        col.addView(text("Размер плиток", 14f).apply { setPadding(0, 0, 0, dp(8)) })
        col.addView(chips(
            chip("Крупные: 4 в ряд", cols == 4) { prefs.edit().putInt("cols", 4).apply(); loadPrefs(); applyGrid(); buildSettings() },
            chip("Мелкие: 6 в ряд", cols == 6) { prefs.edit().putInt("cols", 6).apply(); loadPrefs(); applyGrid(); buildSettings() }
        ))
        col.addView(Space(this), LinearLayout.LayoutParams(MP, dp(12)))
        col.addView(sw("Показывать обои под плитками", wall) { prefs.edit().putBoolean("wall", it).apply(); applyTheme() })
        val tv = text("Прозрачность плиток: $trans%", 14f)
        tv.setPadding(0, dp(16), 0, 0)
        col.addView(tv)
        col.addView(SeekBar(this).apply {
            max = 100; progress = trans
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    trans = p; tv.text = "Прозрачность плиток: $p%"
                    squares.forEach { it.setBackgroundColor(tileColor) }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    prefs.edit().putInt("tr", trans).apply(); tilesRv.adapter!!.notifyDataSetChanged()
                }
            })
        })

        col.addView(head("Анимации"))
        col.addView(sw("Анимации плиток и запуска приложений", prefs.getBoolean("anim", true)) { prefs.edit().putBoolean("anim", it).apply() })

        col.addView(head("Раскладка"))
        col.addView(chips(chip("Сбросить плитки", false) {
            prefs.edit().remove("tiles").apply(); tiles.clear(); loadTiles(); tilesRv.adapter!!.notifyDataSetChanged()
            Toast.makeText(this, "Плитки сброшены", Toast.LENGTH_SHORT).show()
        }))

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
        } else { settingsView.rotationY = 0f; settingsView.alpha = 1f }
    }

    private fun hideSettings() {
        if (animOn()) settingsView.animate().rotationY(-75f).alpha(0f).setDuration(200)
            .setInterpolator(AccelerateInterpolator()).withEndAction { settingsView.visibility = View.GONE }.start()
        else settingsView.visibility = View.GONE
    }

    // ---------- анимации «турникет» ----------
    /** Плитки/строки поворачиваются вокруг левого края экрана и исчезают; нажатая — последней. */
    private fun turnAway(rv: RecyclerView, tapped: View) {
        awayRv = rv
        val kids = (0 until rv.childCount).map { rv.getChildAt(it) }
        kids.sortedByDescending { hypot((it.left - tapped.left).toFloat(), (it.top - tapped.top).toFloat()) }
            .forEachIndexed { idx, v ->
                v.cameraDistance = 12000f * resources.displayMetrics.density
                v.pivotX = -v.left.toFloat(); v.pivotY = v.height / 2f
                v.animate().rotationY(-75f).alpha(0f).setStartDelay(minOf(idx * 10L, 150L))
                    .setDuration(200).setInterpolator(AccelerateInterpolator()).start()
            }
    }

    /** Обратное движение: плитки «въезжают» по очереди. */
    private fun playIn(rv: RecyclerView) {
        val kids = (0 until rv.childCount).map { rv.getChildAt(it) }
        if (!animOn()) { kids.forEach { it.alpha = 1f; it.rotationY = 0f }; return }
        kids.forEachIndexed { idx, v ->
            v.cameraDistance = 12000f * resources.displayMetrics.density
            v.pivotX = -v.left.toFloat(); v.pivotY = v.height / 2f
            v.rotationY = -75f; v.alpha = 0f
            v.animate().rotationY(0f).alpha(1f).setStartDelay(minOf(idx * 18L, 260L))
                .setDuration(280).setInterpolator(DecelerateInterpolator())
                .withEndAction { v.pivotX = v.width / 2f; v.pivotY = v.height / 2f }.start()
        }
    }

    // ---------- данные ----------
    private fun loadApps() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = packageManager.queryIntentActivities(i, 0)
            .map { AppInfo(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        val out = mutableListOf<Any>()
        out += SettingsRow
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
            val parts = it.split("|")
            val id = parts[0]
            if (id.startsWith("@") || id in installed) tiles += Tile(id, parts[1].toInt(), parts.getOrNull(2) == "1")
        }
    }

    private fun saveTiles() =
        prefs.edit().putString("tiles", tiles.joinToString(";") { "${it.id}|${it.size}|${if (it.bare) 1 else 0}" }).apply()

    private fun reload() {
        loadApps()
        val inst = apps.map { it.pkg }.toSet()
        tiles.removeAll { !it.id.startsWith("@") && it.id !in inst }
        tilesRv.adapter!!.notifyDataSetChanged(); listRv.adapter!!.notifyDataSetChanged(); saveTiles()
    }

    private fun labelOf(pkg: String) = apps.firstOrNull { it.pkg == pkg }?.label ?: pkg

    private fun setEditing(v: Boolean) { editing = v; tilesRv.adapter!!.notifyDataSetChanged() }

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
        // приложение «вырастает» из нажатой плитки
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
    }

    // ---------- живые плитки ----------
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
            "@date" -> { vh.big.text = fmt("d"); vh.label.text = fmt("EEEE, LLLL"); vh.back.text = fmt("LLLL yyyy") }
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
            r.animate().rotationX(0f).setDuration(180).start()
        }.start()
    }

    // ---------- меню ----------
    private fun tileMenu(v: View, vh: TileVH) {
        val cur = tiles.getOrNull(vh.bindingAdapterPosition)
        PopupMenu(this, v).apply {
            menu.add(0, 1, 0, "Маленькая"); menu.add(0, 2, 1, "Средняя")
            menu.add(0, 4, 2, "Широкая"); menu.add(0, 5, 3, "Большая")
            menu.add(0, 20, 4, if (cur?.bare == true) "Вернуть фон плитки" else "Прозрачный фон")
            menu.add(0, 11, 5, "Открепить")
            setOnMenuItemClickListener {
                val p = vh.bindingAdapterPosition
                if (p >= 0) {
                    when (it.itemId) {
                        11 -> { tiles.removeAt(p); tilesRv.adapter!!.notifyItemRemoved(p) }
                        20 -> { tiles[p].bare = !tiles[p].bare; tilesRv.adapter!!.notifyItemChanged(p) }
                        else -> { tiles[p].size = it.itemId; tilesRv.adapter!!.notifyItemChanged(p) }
                    }
                    saveTiles()
                }
                true
            }
        }.show()
    }

    private fun appMenu(v: View, a: AppInfo) {
        PopupMenu(this, v).apply {
            val pinned = tiles.any { it.id == a.pkg }
            menu.add(0, 1, 0, if (pinned) "Открепить от начального экрана" else "Закрепить на начальном экране")
            menu.add(0, 2, 1, "О приложении"); menu.add(0, 3, 2, "Удалить")
            setOnMenuItemClickListener {
                val uri = Uri.parse("package:${a.pkg}")
                when (it.itemId) {
                    1 -> togglePin(a.pkg)
                    2 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                    3 -> startActivity(Intent(Intent.ACTION_DELETE, uri))
                }
                true
            }
        }.show()
    }

    // ---------- адаптеры ----------
    inner class TileAdapter : RecyclerView.Adapter<TileVH>() {
        override fun getItemCount() = tiles.size

        override fun onCreateViewHolder(p: ViewGroup, t: Int): TileVH {
            val c = p.context
            val root = FrameLayout(c)
            val icon = ImageView(c)
            val big = TextView(c).apply {
                textSize = 40f; setTextColor(Color.WHITE); typeface = thin; setPadding(dp(10), 0, dp(10), dp(22))
            }
            val label = TextView(c).apply { textSize = 12f; setTextColor(Color.WHITE); setPadding(dp(8), 0, dp(8), dp(6)) }
            val back = TextView(c).apply {
                textSize = 22f; setTextColor(Color.WHITE); typeface = thin
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(10), 0)
            }
            listOf(big, label, back).forEach { it.setShadowLayer(4f, 0f, 1f, Color.argb(140, 0, 0, 0)) }
            root.addView(icon, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
            root.addView(big, FrameLayout.LayoutParams(MP, MP, Gravity.BOTTOM or Gravity.START))
            root.addView(label, FrameLayout.LayoutParams(MP, MP, Gravity.BOTTOM or Gravity.START))
            root.addView(back, FrameLayout.LayoutParams(MP, MP))
            return TileVH(root, icon, big, label, back)
        }

        override fun onBindViewHolder(vh: TileVH, p: Int) {
            val t = tiles[p]
            vh.root.setBackgroundColor(if (t.bare) Color.TRANSPARENT else tileColor)
            vh.root.alpha = 1f; vh.root.rotationX = 0f; vh.root.rotationY = 0f
            vh.root.scaleX = if (editing) 0.94f else 1f
            vh.root.scaleY = vh.root.scaleX
            vh.showBack = false
            vh.live = t.id.startsWith("@")
            vh.labelOn = vh.live || t.size > 1
            vh.label.gravity = Gravity.BOTTOM or Gravity.START
            vh.big.textSize = when { t.size == 1 -> if (cols == 6) 15f else 22f; cols == 6 -> 30f; else -> 40f }
            vh.label.textSize = if (cols == 6) 11f else 12f
            if (!vh.live) {
                val side = if (t.size == 1) (unit * 0.5f).toInt() else minOf(unit, if (t.size == 5) dp(80) else dp(64))
                vh.icon.layoutParams = FrameLayout.LayoutParams(side, side, Gravity.CENTER)
                try { vh.icon.setImageDrawable(packageManager.getApplicationIcon(t.id)) } catch (e: Exception) {}
            }
            setTexts(vh, t); applyFace(vh)
            // «вдавливание» плитки при касании
            vh.root.setOnTouchListener { v, e ->
                if (!editing && animOn()) when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.pivotX = v.width / 2f; v.pivotY = v.height / 2f
                        v.cameraDistance = 9000f * resources.displayMetrics.density
                        v.animate().rotationY((e.x / v.width - .5f) * 18f).rotationX(-(e.y / v.height - .5f) * 18f)
                            .scaleX(.95f).scaleY(.95f).setDuration(90).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.animate().rotationX(0f).rotationY(0f).scaleX(1f).scaleY(1f).setDuration(150).start()
                }
                false
            }
            vh.root.setOnClickListener { if (editing) tileMenu(it, vh) else launch(t.id, it, tilesRv) }
            vh.root.setOnLongClickListener { if (editing) false else { setEditing(true); true } }
        }
    }

    inner class ListAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(p: Int) = when (rows[p]) { is String -> 0; is AppInfo -> 1; else -> 2 }

        override fun onCreateViewHolder(parent: ViewGroup, t: Int): RecyclerView.ViewHolder {
            val c = parent.context
            if (t == 0) {
                val tv = TextView(c).apply {
                    textSize = 24f; gravity = Gravity.CENTER; typeface = thin
                    background = GradientDrawable()
                    layoutParams = RecyclerView.LayoutParams(dp(44), dp(44)).apply { setMargins(dp(14), dp(12), 0, dp(2)) }
                }
                return object : RecyclerView.ViewHolder(tv) {}
            }
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(14), 0); layoutParams = RecyclerView.LayoutParams(MP, dp(56))
            }
            val iv = ImageView(c).apply { setPadding(dp(5), dp(5), dp(5), dp(5)) }
            val tv = TextView(c).apply { textSize = 20f; typeface = thin }
            row.addView(iv, LinearLayout.LayoutParams(dp(40), dp(40)))
            row.addView(tv, LinearLayout.LayoutParams(WC, WC).apply { leftMargin = dp(14) })
            return RowVH(row, iv, tv)
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val r = rows[p]
            h.itemView.alpha = 1f; h.itemView.rotationY = 0f
            if (r is String) {
                val tv = h.itemView as TextView
                tv.text = r; tv.setTextColor(accent)
                (tv.background as GradientDrawable).setStroke(dp(2), accent)
                return
            }
            h as RowVH
            h.icon.setBackgroundColor(accent)
            h.label.setTextColor(fg)
            if (r is SettingsRow) {
                h.label.text = "Настройки Плитки"
                h.icon.setImageResource(android.R.drawable.ic_menu_preferences)
                h.icon.setColorFilter(Color.WHITE)
                h.itemView.setOnClickListener { showSettings() }
                h.itemView.setOnLongClickListener(null)
                return
            }
            val a = r as AppInfo
            h.label.text = a.label
            h.icon.clearColorFilter()
            try { h.icon.setImageDrawable(packageManager.getApplicationIcon(a.pkg)) } catch (e: Exception) {}
            h.itemView.setOnClickListener { launch(a.pkg, it, listRv) }
            h.itemView.setOnLongClickListener { appMenu(it, a); true }
        }
    }

    class Pages(private val views: List<View>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = views.size
        override fun getItemViewType(p: Int) = p
        override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
            views[t].layoutParams = RecyclerView.LayoutParams(MP, MP)
            return object : RecyclerView.ViewHolder(views[t]) {}
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {}
    }
}
