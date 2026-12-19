package com.example.plitka

import android.content.*
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.*
import androidx.viewpager2.widget.ViewPager2
import java.text.SimpleDateFormat
import java.util.*

private const val MP = ViewGroup.LayoutParams.MATCH_PARENT
private const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

data class AppInfo(val label: String, val pkg: String)
/** id: имя пакета или "@clock" / "@date"; size: 1 = малая, 2 = средняя, 4 = широкая */
data class Tile(val id: String, var size: Int)

class TileVH(
    val root: FrameLayout, val icon: ImageView, val big: TextView,
    val label: TextView, val back: TextView
) : RecyclerView.ViewHolder(root) {
    var showBack = false
    var live = false
    var labelOn = false
}

class RowVH(v: View, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(v)

class MainActivity : AppCompatActivity() {
    private val tiles = mutableListOf<Tile>()
    private var apps = listOf<AppInfo>()
    private var rows = listOf<Any>()          // String = буква-заголовок, AppInfo = приложение
    private var editing = false
    private val accent = Color.parseColor("#1E6FD9")
    private val handler = Handler(Looper.getMainLooper())
    private val gap by lazy { dp(6) }
    private val unit by lazy { (resources.displayMetrics.widthPixels - 2 * dp(10) - 3 * gap) / 4 }
    private val prefs by lazy { getSharedPreferences("plitka", MODE_PRIVATE) }
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private lateinit var tilesRv: RecyclerView
    private lateinit var listRv: RecyclerView
    private lateinit var pager: ViewPager2
    private lateinit var helper: ItemTouchHelper
    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = reload()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fmt(p: String) = SimpleDateFormat(p, Locale.getDefault()).format(Date())

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        loadApps(); loadTiles()
        val pad = dp(10)

        tilesRv = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 4).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(p: Int) = tiles[p].size
                }
            }
            adapter = TileAdapter()
            clipToPadding = false
            setPadding(pad - gap / 2, dp(24), pad - gap / 2, dp(80))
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
        setContentView(pager)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (editing) setEditing(false) else if (pager.currentItem != 0) pager.currentItem = 0
            }
        })
        val f = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)   // кнопка «Домой»
        if (editing) setEditing(false)
        if (pager.currentItem != 0) pager.currentItem = 0 else tilesRv.smoothScrollToPosition(0)
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }
    override fun onDestroy() { super.onDestroy(); unregisterReceiver(pkgReceiver) }

    // ---------- данные ----------
    private fun loadApps() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = packageManager.queryIntentActivities(i, 0)
            .map { AppInfo(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        val out = mutableListOf<Any>()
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
        tilesRv.adapter!!.notifyDataSetChanged(); listRv.adapter!!.notifyDataSetChanged(); saveTiles()
    }

    private fun labelOf(pkg: String) = apps.firstOrNull { it.pkg == pkg }?.label ?: pkg

    private fun setEditing(v: Boolean) { editing = v; tilesRv.adapter!!.notifyDataSetChanged() }

    private fun launch(id: String) {
        try {
            val i = when (id) {
                "@clock" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
                "@date" -> Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build())
                else -> packageManager.getLaunchIntentForPackage(id)
            }
            i?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось открыть", Toast.LENGTH_SHORT).show()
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
        PopupMenu(this, v).apply {
            menu.add(0, 1, 0, "Маленькая"); menu.add(0, 2, 1, "Средняя")
            menu.add(0, 4, 2, "Широкая"); menu.add(0, 11, 3, "Открепить")
            setOnMenuItemClickListener {
                val p = vh.bindingAdapterPosition
                if (p >= 0) {
                    if (it.itemId == 11) { tiles.removeAt(p); tilesRv.adapter!!.notifyItemRemoved(p) }
                    else { tiles[p].size = it.itemId; tilesRv.adapter!!.notifyItemChanged(p) }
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
            val root = FrameLayout(c).apply { setBackgroundColor(accent) }
            val icon = ImageView(c)
            val big = TextView(c).apply {
                textSize = 40f; setTextColor(Color.WHITE); typeface = light; setPadding(dp(10), 0, dp(10), dp(22))
            }
            val label = TextView(c).apply { textSize = 12f; setTextColor(Color.WHITE); setPadding(dp(8), 0, dp(8), dp(6)) }
            val back = TextView(c).apply {
                textSize = 22f; setTextColor(Color.WHITE); typeface = light
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(10), 0)
            }
            root.addView(icon, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
            root.addView(big, FrameLayout.LayoutParams(MP, MP, Gravity.BOTTOM or Gravity.START))
            root.addView(label, FrameLayout.LayoutParams(MP, MP, Gravity.BOTTOM or Gravity.START))
            root.addView(back, FrameLayout.LayoutParams(MP, MP))
            return TileVH(root, icon, big, label, back)
        }

        override fun onBindViewHolder(vh: TileVH, p: Int) {
            val t = tiles[p]
            val rowsN = if (t.size == 1) 1 else 2
            vh.root.layoutParams = GridLayoutManager.LayoutParams(MP, rowsN * (unit + gap) - gap)
                .apply { setMargins(gap / 2, gap / 2, gap / 2, gap / 2) }
            vh.root.rotationX = 0f
            vh.root.scaleX = if (editing) 0.94f else 1f
            vh.root.scaleY = vh.root.scaleX
            vh.showBack = false
            vh.live = t.id.startsWith("@")
            vh.labelOn = vh.live || t.size > 1
            vh.label.gravity = Gravity.BOTTOM or Gravity.START
            if (!vh.live) {
                val side = if (t.size == 1) dp(40) else dp(56)
                vh.icon.layoutParams = FrameLayout.LayoutParams(side, side, Gravity.CENTER)
                try { vh.icon.setImageDrawable(packageManager.getApplicationIcon(t.id)) } catch (e: Exception) {}
            }
            setTexts(vh, t); applyFace(vh)
            vh.root.setOnClickListener { if (editing) tileMenu(it, vh) else launch(t.id) }
            vh.root.setOnLongClickListener { if (editing) false else { setEditing(true); true } }
        }
    }

    inner class ListAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(p: Int) = if (rows[p] is String) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, t: Int): RecyclerView.ViewHolder {
            val c = parent.context
            if (t == 0) {
                val tv = TextView(c).apply {
                    textSize = 24f; gravity = Gravity.CENTER; setTextColor(accent); typeface = light
                    background = GradientDrawable().apply { setStroke(dp(2), accent) }
                    layoutParams = RecyclerView.LayoutParams(dp(44), dp(44)).apply { setMargins(dp(14), dp(12), 0, dp(2)) }
                }
                return object : RecyclerView.ViewHolder(tv) {}
            }
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(14), 0); layoutParams = RecyclerView.LayoutParams(MP, dp(56))
            }
            val iv = ImageView(c).apply { setPadding(dp(5), dp(5), dp(5), dp(5)); setBackgroundColor(accent) }
            val tv = TextView(c).apply { textSize = 20f; setTextColor(Color.WHITE); typeface = light }
            row.addView(iv, LinearLayout.LayoutParams(dp(40), dp(40)))
            row.addView(tv, LinearLayout.LayoutParams(WC, WC).apply { leftMargin = dp(14) })
            return RowVH(row, iv, tv)
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val r = rows[p]
            if (r is String) { (h.itemView as TextView).text = r; return }
            val a = r as AppInfo
            h as RowVH
            h.label.text = a.label
            try { h.icon.setImageDrawable(packageManager.getApplicationIcon(a.pkg)) } catch (e: Exception) {}
            h.itemView.setOnClickListener { launch(a.pkg) }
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
