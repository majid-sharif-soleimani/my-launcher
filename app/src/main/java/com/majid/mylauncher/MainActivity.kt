package com.majid.mylauncher

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** Horizontal pager with page snapping. Inner vertical scrollers keep working. */
class PagerScrollView(context: Context) : HorizontalScrollView(context) {
    var pageWidth: Int = 0
    private var downX = 0f
    private var downY = 0f
    private var startPage = 1
    private var startScrollX = 0
    private var dragging = false
    private var animator: android.animation.ValueAnimator? = null
    private var animatorTargetX: Int? = null
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    fun currentPage(): Int =
        if (pageWidth == 0) 1 else (scrollX.toFloat() / pageWidth).roundToInt().coerceIn(0, 2)

    fun goToPage(page: Int, smooth: Boolean = true) {
        if (pageWidth == 0) return
        val targetX = page.coerceIn(0, 2) * pageWidth
        animator?.cancel()
        animator = null
        animatorTargetX = null
        if (!smooth || scrollX == targetX) {
            scrollTo(targetX, 0)
            return
        }
        animatorTargetX = targetX
        animator = android.animation.ValueAnimator.ofInt(scrollX, targetX).apply {
            duration = 220
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (animatorTargetX == targetX) animatorTargetX = null
                }
            })
            start()
        }
    }

    /** If a touch interrupts the page animation, land exactly on its target
     *  page instead of freezing between pages with a sliver of the next
     *  page showing at the edge. */
    private fun settleAnimator() {
        val target = animatorTargetX
        animator?.cancel()
        animator = null
        animatorTargetX = null
        if (target != null) scrollTo(target, 0)
    }

    override fun fling(velocityX: Int) {
        // Snapping is handled manually; the default fling overshoots pages.
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                settleAnimator()
                downX = ev.x
                downY = ev.y
                startPage = currentPage()
                startScrollX = scrollX
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (kotlin.math.abs(dx) > touchSlop &&
                    kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f
                ) {
                    dragging = true
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                settleAnimator()
                downX = ev.x
                downY = ev.y
                startPage = currentPage()
                startScrollX = scrollX
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                if (!dragging && kotlin.math.abs(dx) > touchSlop) dragging = true
                if (dragging && pageWidth > 0) {
                    val x = (startScrollX - dx).toInt().coerceIn(0, pageWidth * 2)
                    scrollTo(x, 0)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = ev.x - downX
                // A short swipe is enough; finger left -> page on the right.
                val threshold = pageWidth * 0.15f
                val target = when {
                    dx < -threshold -> startPage + 1
                    dx > threshold -> startPage - 1
                    else -> startPage
                }
                dragging = false
                goToPage(target)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

data class AppInfo(val label: String, val packageName: String, val className: String)

private sealed class AppRowItem {
    data class AppRow(val app: AppInfo) : AppRowItem()
    object Divider : AppRowItem()
}

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var pager: PagerScrollView
    private lateinit var clockView: TextView
    private lateinit var dateView: TextView
    private lateinit var favoritesContainer: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchContainer: LinearLayout
    private lateinit var searchButton: TextView
    private var searchOpenedAt: Long = 0L
    private lateinit var adapter: AppsAdapter
    private lateinit var widgetContainer: LinearLayout
    private lateinit var widgetEditButton: TextView
    private var widgetEditMode = false
    private lateinit var widgetEmptyView: TextView
    private lateinit var widgetHost: AppWidgetHost
    private lateinit var widgetManager: AppWidgetManager

    private var allApps: List<AppInfo> = emptyList()
    private var favorites: MutableList<String> = mutableListOf()
    private var pendingWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private val iconCache = mutableMapOf<String, Drawable?>()

    // Refresh the app list when apps are installed, updated or removed,
    // so an uninstalled app does not linger in the list.
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadApps()
        }
    }
    private val handler = Handler(Looper.getMainLooper())

    private val clockRunnable = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        widgetManager = AppWidgetManager.getInstance(this)
        widgetHost = AppWidgetHost(this, WIDGET_HOST_ID)
        // Start listening before creating any widget views; otherwise the
        // host view can stay empty because it never receives RemoteViews.
        try {
            widgetHost.startListening()
        } catch (_: Exception) {
        }
        buildUi()
        restoreWidgets()
        loadApps()
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(packageReceiver, packageFilter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(packageReceiver, packageFilter)
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        try {
            widgetHost.startListening()
        } catch (_: Exception) {
        }
        handler.post(clockRunnable)
    }

    override fun onResume() {
        super.onResume()
        // Re-snap exactly onto the current page, so returning with the
        // Home key never leaves a sliver of the neighbouring page showing.
        if (::pager.isInitialized) {
            pager.post { pager.goToPage(pager.currentPage(), smooth = false) }
        }
        // Pick up installs/uninstalls that happened while we were away.
        loadApps()
    }

    override fun onStop() {
        handler.removeCallbacks(clockRunnable)
        try {
            widgetHost.stopListening()
        } catch (_: Exception) {
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        hideSearch()
        pager.post { pager.goToPage(PAGE_HOME, smooth = false) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (pager.currentPage() != PAGE_HOME) {
            hideSearch()
            pager.goToPage(PAGE_HOME)
        }
        // On the home page, Back does nothing (we are the launcher).
    }

    // ------------------------------------------------------------------ UI

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun text(
        value: String,
        sizeSp: Float,
        color: Int = Color.WHITE,
        bold: Boolean = false,
        gravity: Int = Gravity.CENTER
    ): TextView = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        this.gravity = gravity
        if (bold) setTypeface(typeface, Typeface.BOLD)
        layoutDirection = View.LAYOUT_DIRECTION_LTR
    }

    private fun buildUi() {
        val pageWidth = resources.displayMetrics.widthPixels
        pager = PagerScrollView(this).apply {
            this.pageWidth = pageWidth
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(Color.BLACK)
        }
        // Left-to-right: Widgets | Home | All Apps.
        // From Home, going right -> All Apps; going left -> Widgets.
        strip.addView(buildWidgetsPage(), pageParams(pageWidth))
        strip.addView(buildHomePage(), pageParams(pageWidth))
        strip.addView(buildAllAppsPage(), pageParams(pageWidth))
        pager.addView(
            strip,
            ViewGroup.LayoutParams(pageWidth * 3, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        setContentView(pager)
        // Size pages from the pager's real measured width, not the display
        // metrics: if the two differ, a sliver of the next page stays
        // visible at the edge and the home page sits off-centre.
        pager.addOnLayoutChangeListener { _, left, top, right, bottom,
                                          oldLeft, oldTop, oldRight, oldBottom ->
            val width = right - left
            val oldWidth = oldRight - oldLeft
            val height = bottom - top
            val oldHeight = oldBottom - oldTop
            // Height changes too (keyboard opening/closing resizes the
            // window): re-snap so no sliver of the next page is left showing.
            if (width > 0 && (width != oldWidth || height != oldHeight)) {
                val page = if (oldWidth == 0) PAGE_HOME else pager.currentPage()
                if (width != oldWidth) {
                    pager.pageWidth = width
                    for (i in 0 until strip.childCount) {
                        val child = strip.getChildAt(i)
                        val params = child.layoutParams
                        params.width = width
                        child.layoutParams = params
                    }
                    val stripParams = strip.layoutParams
                    stripParams.width = width * 3
                    strip.layoutParams = stripParams
                }
                pager.post { pager.goToPage(page, smooth = false) }
            }
        }
        pager.post { pager.goToPage(PAGE_HOME, smooth = false) }
    }

    private fun pageParams(width: Int) =
        LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun buildHomePage(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(24), dp(72), dp(24), dp(32))
        }
        clockView = text("", 44f, bold = true)
        dateView = text("", 18f, color = Color.rgb(204, 204, 204))
        column.addView(clockView)
        column.addView(dateView)
        column.addView(View(this), LinearLayout.LayoutParams(1, dp(56)))

        favoritesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        column.addView(
            favoritesContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        column.addView(View(this), LinearLayout.LayoutParams(1, dp(40)))

        val edit = text("Edit", 16f, color = Color.rgb(136, 136, 136)).apply {
            setPadding(dp(24), dp(12), dp(24), dp(12))
            setOnClickListener { showHomeEditMenu() }
        }
        column.addView(edit)
        column.setOnLongClickListener {
            showHomeEditMenu()
            true
        }

        return ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
            // No list look on Home: hide the scrollbar entirely. The page
            // only scrolls if the favorites ever exceed the screen height.
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                column,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun buildAllAppsPage(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(20), dp(56), dp(20), dp(12))
        }
        val appsTitle = text("Apps  ▾", 24f, bold = true, gravity = Gravity.START)
        header.addView(
            appsTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        column.addView(header)

        searchInput = EditText(this).apply {
            hint = "Search apps"
            setHintTextColor(Color.rgb(136, 136, 136))
            setTextColor(Color.WHITE)
            textSize = 20f
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine(true)
            setBackgroundColor(Color.rgb(26, 26, 26))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    adapter.rebuild(s?.toString().orEmpty())
                }
            })
        }
        // Search box lives at the bottom, hidden until the magnifier is
        // tapped; with adjustResize it then sits just above the keyboard.
        searchContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(Color.rgb(26, 26, 26))
            visibility = View.GONE
        }
        searchContainer.addView(
            searchInput,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val closeSearch = text("✕", 20f, color = Color.rgb(170, 170, 170)).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            setOnClickListener { hideSearch() }
        }
        searchContainer.addView(closeSearch)

        adapter = AppsAdapter()
        val list = ListView(this).apply {
            this.adapter = this@MainActivity.adapter
            divider = null
            dividerHeight = 0
            setBackgroundColor(Color.BLACK)
            cacheColorHint = Color.TRANSPARENT
            isVerticalScrollBarEnabled = true
            // Keep the last apps clear of the navigation tray and search button.
            clipToPadding = false
            setPadding(0, 0, 0, dp(96))
            setOnItemClickListener { _, _, position, _ ->
                this@MainActivity.adapter.appAt(position)?.let { launch(it) }
            }
            setOnItemLongClickListener { _, _, position, _ ->
                val app = this@MainActivity.adapter.appAt(position)
                if (app != null) {
                    openAppInfo(app)
                    true
                } else {
                    false
                }
            }
        }
        column.addView(
            list,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        root.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            searchContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply { setMargins(dp(16), 0, dp(16), dp(8)) }
        )
        searchButton = text("⌕", 36f).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(38, 38, 38))
            }
            isClickable = true
            setOnClickListener { openSearch() }
        }
        root.addView(
            searchButton,
            FrameLayout.LayoutParams(
                dp(64), dp(64), Gravity.BOTTOM or Gravity.END
            ).apply { setMargins(0, 0, dp(20), dp(96)) }
        )
        // Edge-to-edge windows are not resized for the keyboard, so lift
        // the search box by the keyboard's height to sit just above it.
        // Closing the keyboard closes the search box with it.
        var imeWasVisible = false
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val imeVisible = insets.isVisible(WindowInsets.Type.ime())
                val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                if (::searchContainer.isInitialized) {
                    val params =
                        searchContainer.layoutParams as FrameLayout.LayoutParams
                    val bottom = imeBottom + dp(8)
                    if (params.bottomMargin != bottom) {
                        params.bottomMargin = bottom
                        searchContainer.layoutParams = params
                    }
                }
                if (imeWasVisible && !imeVisible &&
                    System.currentTimeMillis() - searchOpenedAt > 600 &&
                    ::searchContainer.isInitialized &&
                    searchContainer.visibility == View.VISIBLE
                ) {
                    hideSearch()
                }
                imeWasVisible = imeVisible
            }
            view.onApplyWindowInsets(insets)
        }

        return root
    }

    private fun buildWidgetsPage(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(20), dp(56), dp(20), dp(12))
        }
        val title = text("Widgets", 24f, bold = true, gravity = Gravity.START)
        widgetEditButton = text("Edit", 20f, bold = true, gravity = Gravity.END).apply {
            setPadding(dp(16), dp(16), dp(8), dp(16))
            isClickable = true
            isFocusable = true
            setOnClickListener { setWidgetEditMode(!widgetEditMode) }
        }
        val add = text("+ Add", 20f, bold = true, gravity = Gravity.END).apply {
            setPadding(dp(24), dp(16), dp(8), dp(16))
            isClickable = true
            isFocusable = true
            setOnClickListener { pickWidget() }
        }
        header.addView(
            title,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(widgetEditButton)
        header.addView(add)
        column.addView(header)

        widgetEmptyView = text(
            "No widgets yet.\nTap + Add to choose a widget.\nTap Edit to move, resize or remove widgets.",
            17f,
            color = Color.rgb(170, 170, 170)
        ).apply { setPadding(dp(24), dp(48), dp(24), dp(24)) }
        column.addView(widgetEmptyView)

        widgetContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            // Let the last widget scroll fully clear of the navigation tray.
            setPadding(0, 0, 0, dp(96))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            clipToPadding = false
            addView(
                widgetContainer,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        column.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        return column
    }

    // --------------------------------------------------------------- Clock

    private fun updateClock() {
        val now = Date()
        clockView.text = SimpleDateFormat("h:mm a", Locale.US).format(now)
        dateView.text = SimpleDateFormat("EEE, MMM d", Locale.US).format(now)
    }

    // ---------------------------------------------------------------- Apps

    private fun loadApps() {
        Thread {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = try {
                packageManager.queryIntentActivities(intent, 0)
            } catch (_: Exception) {
                emptyList()
            }
            val byPackage = linkedMapOf<String, AppInfo>()
            for (info in resolved) {
                val activity = info.activityInfo ?: continue
                val pkg = activity.packageName ?: continue
                if (pkg == packageName || byPackage.containsKey(pkg)) continue
                val label = info.loadLabel(packageManager)?.toString()?.trim()
                    .takeUnless { it.isNullOrEmpty() } ?: pkg
                byPackage[pkg] = AppInfo(label, pkg, activity.name)
            }
            val apps = byPackage.values.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }
            )
            runOnUiThread {
                iconCache.keys.retainAll(apps.map { it.packageName }.toSet())
                allApps = apps
                favorites = loadFavorites(apps)
                rebuildHome()
                adapter.rebuild(searchInput.text?.toString().orEmpty())
            }
        }.start()
    }

    private fun loadFavorites(apps: List<AppInfo>): MutableList<String> {
        val installed = apps.map { it.packageName }.toSet()
        val saved = prefs.getString(KEY_FAVORITES, null)
        if (saved != null) {
            return saved.split("\n").filter { it in installed }.toMutableList()
        }
        val defaults = mutableListOf<String>()
        for (group in DEFAULT_GROUPS) {
            val found = group.firstOrNull { it in installed }
            if (found != null) defaults.add(found)
        }
        if (defaults.isEmpty()) {
            defaults.addAll(apps.take(7).map { it.packageName })
        }
        saveFavorites(defaults)
        return defaults
    }

    private fun saveFavorites(list: List<String>) {
        prefs.edit().putString(KEY_FAVORITES, list.joinToString("\n")).apply()
    }

    private fun rebuildHome() {
        favoritesContainer.removeAllViews()
        val byPackage = allApps.associateBy { it.packageName }
        val favoriteApps = favorites.mapNotNull { byPackage[it] }
        if (favoriteApps.isEmpty()) {
            favoritesContainer.addView(
                text(
                    "No favorite apps yet.\nTap Edit to choose.",
                    20f,
                    color = Color.rgb(170, 170, 170)
                ).apply { setPadding(0, dp(24), 0, dp(24)) }
            )
            return
        }
        for (app in favoriteApps) {
            val item = text(app.label, 38f).apply {
                setPadding(dp(16), dp(16), dp(16), dp(16))
                setOnClickListener { launch(app) }
                setOnLongClickListener {
                    showFavoritesPicker()
                    true
                }
            }
            favoritesContainer.addView(
                item,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun openDefaultApp(key: String, title: String) {
        val pkg = prefs.getString(key, null)
        val app = allApps.firstOrNull { it.packageName == pkg }
        if (app != null) {
            launch(app)
        } else {
            chooseDefaultApp(key, title)
        }
    }

    private fun chooseDefaultApp(key: String, title: String) {
        if (allApps.isEmpty()) {
            Toast.makeText(this, "Apps are still loading", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = allApps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which ->
                val app = allApps[which]
                prefs.edit().putString(key, app.packageName).apply()
                launch(app)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openAppInfo(app: AppInfo) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", app.packageName, null)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open app info", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showHomeEditMenu() {
        AlertDialog.Builder(this)
            .setTitle("Home apps")
            .setItems(arrayOf("Choose apps", "Reorder apps")) { _, which ->
                if (which == 0) showFavoritesPicker() else showReorderDialog()
            }
            .show()
    }

    private fun showReorderDialog() {
        val byPackage = allApps.associateBy { it.packageName }
        val order = favorites.filter { it in byPackage }.toMutableList()
        if (order.isEmpty()) {
            Toast.makeText(this, "No home apps yet", Toast.LENGTH_SHORT).show()
            return
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        lateinit var render: () -> Unit
        render = {
            container.removeAllViews()
            order.forEachIndexed { index, pkg ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                }
                row.addView(
                    text(byPackage[pkg]?.label ?: pkg, 18f, gravity = Gravity.START),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                val up = text("↑", 22f).apply {
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    isEnabled = index > 0
                    alpha = if (index > 0) 1f else 0.3f
                    setOnClickListener {
                        if (index > 0) {
                            val tmp = order[index - 1]
                            order[index - 1] = order[index]
                            order[index] = tmp
                            render()
                        }
                    }
                }
                val down = text("↓", 22f).apply {
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    isEnabled = index < order.lastIndex
                    alpha = if (index < order.lastIndex) 1f else 0.3f
                    setOnClickListener {
                        if (index < order.lastIndex) {
                            val tmp = order[index + 1]
                            order[index + 1] = order[index]
                            order[index] = tmp
                            render()
                        }
                    }
                }
                row.addView(up)
                row.addView(down)
                container.addView(row)
            }
        }
        render()
        val scroll = ScrollView(this).apply { addView(container) }
        AlertDialog.Builder(this)
            .setTitle("Reorder home apps")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                favorites = order
                saveFavorites(favorites)
                rebuildHome()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showFavoritesPicker() {
        if (allApps.isEmpty()) {
            Toast.makeText(this, "Apps are still loading", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = allApps.map { it.label }.toTypedArray()
        val checked = BooleanArray(allApps.size) { i ->
            allApps[i].packageName in favorites
        }
        AlertDialog.Builder(this)
            .setTitle("Choose home apps")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Save") { _, _ ->
                val selected = allApps.filterIndexed { i, _ -> checked[i] }
                    .map { it.packageName }
                // Keep the previous order for apps that stayed selected,
                // then append newly selected apps in list order.
                val reordered = favorites.filter { it in selected } +
                    selected.filter { it !in favorites }
                favorites = reordered.toMutableList()
                saveFavorites(favorites)
                rebuildHome()
                adapter.rebuild(searchInput.text?.toString().orEmpty())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun launch(app: AppInfo) {
        try {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(app.packageName, app.className)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openSearch() {
        if (!::searchContainer.isInitialized) return
        searchOpenedAt = System.currentTimeMillis()
        searchContainer.visibility = View.VISIBLE
        searchButton.visibility = View.GONE
        searchInput.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSearch() {
        if (!::searchInput.isInitialized) return
        searchInput.setText("")
        // Drop focus as well as hiding the keyboard: a still-focused search
        // box brings the keyboard back when the Home key returns here.
        searchInput.clearFocus()
        if (::searchContainer.isInitialized) searchContainer.visibility = View.GONE
        if (::searchButton.isInitialized) searchButton.visibility = View.VISIBLE
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun iconFor(app: AppInfo): Drawable? {
        if (iconCache.containsKey(app.packageName)) return iconCache[app.packageName]
        val icon = try {
            packageManager.getActivityIcon(ComponentName(app.packageName, app.className))
        } catch (_: Exception) {
            try {
                packageManager.getApplicationIcon(app.packageName)
            } catch (_: Exception) {
                null
            }
        }
        iconCache[app.packageName] = icon
        return icon
    }

    private inner class AppsAdapter : BaseAdapter() {
        private var rows: List<AppRowItem> = emptyList()

        fun rebuild(query: String) {
            val q = query.trim()
            rows = if (q.isEmpty()) {
                allApps.map { AppRowItem.AppRow(it) }
            } else {
                allApps.filter {
                    it.label.contains(q, ignoreCase = true) ||
                        it.packageName.contains(q, ignoreCase = true)
                }.map { AppRowItem.AppRow(it) }
            }
            notifyDataSetChanged()
        }

        fun appAt(position: Int): AppInfo? =
            (rows.getOrNull(position) as? AppRowItem.AppRow)?.app

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun isEnabled(position: Int): Boolean = rows[position] is AppRowItem.AppRow

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            return when (val row = rows[position]) {
                is AppRowItem.Divider -> buildDivider()
                is AppRowItem.AppRow -> buildAppRow(row.app)
            }
        }

        private fun buildDivider(): View {
            val column = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setBackgroundColor(Color.BLACK)
                setPadding(dp(20), dp(16), dp(20), dp(4))
            }
            column.addView(
                View(this@MainActivity).apply {
                    setBackgroundColor(Color.rgb(68, 68, 68))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            )
            // The list below is alphabetical, so label it honestly.
            column.addView(
                text("All apps", 14f, color = Color.rgb(136, 136, 136), gravity = Gravity.END)
                    .apply { setPadding(0, dp(6), 0, 0) }
            )
            return column
        }

        private fun buildAppRow(app: AppInfo): View {
            // Every row is left-aligned: icon on the left, name after it,
            // including Persian/Arabic-script names.
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setBackgroundColor(Color.BLACK)
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
            val icon = ImageView(this@MainActivity).apply {
                setImageDrawable(iconFor(app))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))
            val label = text(app.label, 22f, gravity = Gravity.START or Gravity.CENTER_VERTICAL)
                .apply {
                    textDirection = View.TEXT_DIRECTION_LTR
                    setPadding(dp(16), 0, 0, 0)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
            row.addView(
                label,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            return row
        }
    }

    // -------------------------------------------------------------- Widgets

    private fun savedWidgetIds(): MutableList<Int> {
        val raw = prefs.getString(KEY_WIDGETS, "") ?: ""
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }.toMutableList()
    }

    private fun saveWidgetIds(ids: List<Int>) {
        prefs.edit().putString(KEY_WIDGETS, ids.joinToString(",")).apply()
    }

    private fun restoreWidgets() {
        val ids = savedWidgetIds()
        val valid = mutableListOf<Int>()
        for (id in ids) {
            val info = widgetManager.getAppWidgetInfo(id)
            if (info == null) {
                try {
                    widgetHost.deleteAppWidgetId(id)
                } catch (_: Exception) {
                }
            } else {
                valid.add(id)
                addWidgetView(id)
            }
        }
        if (valid.size != ids.size) saveWidgetIds(valid)
        updateWidgetEmpty()
    }

    private fun updateWidgetEmpty() {
        widgetEmptyView.visibility =
            if (widgetContainer.childCount == 0) View.VISIBLE else View.GONE
    }

    private fun setWidgetEditMode(editing: Boolean) {
        widgetEditMode = editing
        if (::widgetEditButton.isInitialized) {
            widgetEditButton.text = if (editing) "Done" else "Edit"
        }
        if (::widgetContainer.isInitialized) {
            for (i in 0 until widgetContainer.childCount) {
                val wrapper = widgetContainer.getChildAt(i) as? LinearLayout
                wrapper?.getChildAt(0)?.visibility =
                    if (editing) View.VISIBLE else View.GONE
            }
        }
    }

    private fun pickWidget() {
        // Own picker dialog: the system picker is unreliable on some phones.
        val providers = try {
            widgetManager.installedProviders
        } catch (_: Exception) {
            emptyList()
        }
        if (providers.isEmpty()) {
            Toast.makeText(this, "No widgets available", Toast.LENGTH_SHORT).show()
            return
        }
        val sorted = providers.sortedBy {
            it.loadLabel(packageManager)?.toString()?.lowercase() ?: ""
        }
        val labels = sorted.map { info ->
            val widgetLabel = info.loadLabel(packageManager)?.toString()
                ?: info.provider.packageName
            val appLabel = try {
                packageManager.getApplicationLabel(
                    packageManager.getApplicationInfo(info.provider.packageName, 0)
                ).toString()
            } catch (_: Exception) {
                info.provider.packageName
            }
            if (appLabel.equals(widgetLabel, ignoreCase = true)) {
                widgetLabel
            } else {
                "$widgetLabel · $appLabel"
            }
        }.toTypedArray()
        val pickerAdapter = object : ArrayAdapter<String>(
            this, android.R.layout.simple_list_item_1, labels
        ) {
            override fun getView(
                position: Int, convertView: View?, parent: ViewGroup
            ): View {
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    setPadding(dp(20), dp(10), dp(20), dp(10))
                }
                val icon = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    try {
                        setImageDrawable(
                            sorted[position].loadIcon(
                                this@MainActivity,
                                resources.displayMetrics.densityDpi
                            )
                        )
                    } catch (_: Exception) {
                    }
                }
                row.addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
                row.addView(
                    text(labels[position], 18f, gravity = Gravity.START).apply {
                        setPadding(dp(16), 0, 0, 0)
                    },
                    LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                )
                return row
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Choose a widget")
            .setAdapter(pickerAdapter) { _, which ->
                val info = sorted[which]
                val id = widgetHost.allocateAppWidgetId()
                pendingWidgetId = id
                if (widgetManager.bindAppWidgetIdIfAllowed(id, info.provider)) {
                    configureOrFinish(id)
                } else {
                    val bindIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    }
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(bindIntent, REQUEST_BIND_WIDGET)
                    } catch (_: Exception) {
                        discardPendingWidget()
                        Toast.makeText(
                            this, "Could not add widget", Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun discardPendingWidget() {
        if (pendingWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            try {
                widgetHost.deleteAppWidgetId(pendingWidgetId)
            } catch (_: Exception) {
            }
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val id = data?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: pendingWidgetId
        when (requestCode) {
            REQUEST_PICK_WIDGET -> {
                if (resultCode != RESULT_OK || id == AppWidgetManager.INVALID_APPWIDGET_ID) {
                    discardPendingWidget()
                    return
                }
                pendingWidgetId = id
                val info = widgetManager.getAppWidgetInfo(id)
                if (info == null) {
                    discardPendingWidget()
                    return
                }
                if (widgetManager.bindAppWidgetIdIfAllowed(id, info.provider)) {
                    configureOrFinish(id)
                } else {
                    val bindIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    }
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(bindIntent, REQUEST_BIND_WIDGET)
                    } catch (_: Exception) {
                        discardPendingWidget()
                    }
                }
            }
            REQUEST_BIND_WIDGET -> {
                if (resultCode == RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    pendingWidgetId = id
                    configureOrFinish(id)
                } else {
                    discardPendingWidget()
                }
            }
            REQUEST_CONFIGURE_WIDGET -> {
                if (resultCode == RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    finishAddWidget(id)
                } else {
                    discardPendingWidget()
                }
            }
        }
    }

    private fun configureOrFinish(id: Int) {
        val info = widgetManager.getAppWidgetInfo(id)
        if (info == null) {
            discardPendingWidget()
            return
        }
        val configure = info.configure
        if (configure != null) {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                component = configure
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            }
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_CONFIGURE_WIDGET)
                return
            } catch (_: Exception) {
                // Fall through and add without configuration.
            }
        }
        finishAddWidget(id)
    }

    private fun finishAddWidget(id: Int) {
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        val ids = savedWidgetIds()
        if (id !in ids) {
            ids.add(id)
            saveWidgetIds(ids)
        }
        addWidgetView(id)
        updateWidgetEmpty()
        Toast.makeText(this, "Widget added", Toast.LENGTH_SHORT).show()
    }

    private fun maxWidgetHeightDp(): Int {
        val screenDp = (resources.displayMetrics.heightPixels /
            resources.displayMetrics.density).roundToInt()
        // Reserve room for the page header, the control bar above the
        // widget, its margins, and the navigation tray, so a widget and
        // its controls always fit on screen together.
        return (screenDp - 280).coerceAtLeast(240)
    }

    private fun addWidgetView(id: Int) {
        // Avoid adding the same widget twice.
        for (i in 0 until widgetContainer.childCount) {
            if (widgetContainer.getChildAt(i).tag == id) return
        }
        try {
            widgetHost.startListening()
        } catch (_: Exception) {
        }
        val info = widgetManager.getAppWidgetInfo(id) ?: return
        val hostView: AppWidgetHostView = try {
            widgetHost.createView(this, id, info)
        } catch (_: Exception) {
            return
        }
        hostView.setAppWidget(id, info)
        val heightDp = (savedWidgetHeight(id) ?: max(info.minHeight, 110))
            .coerceIn(90, maxWidgetHeightDp())
        val widthDp = (resources.displayMetrics.widthPixels /
            resources.displayMetrics.density).roundToInt() - 32
        val options = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, widthDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, widthDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp)
        }
        try {
            widgetManager.updateAppWidgetOptions(id, options)
        } catch (_: Exception) {
        }
        @Suppress("DEPRECATION")
        hostView.updateAppWidgetSize(options, widthDp, heightDp, widthDp, heightDp)

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            tag = id
        }
        // Controls sit above the widget, never below it: however tall the
        // widget gets, its resize handle and remove button stay reachable
        // at the top instead of falling off the bottom of the screen.
        val handle = text("↕", 18f, color = Color.rgb(136, 136, 136)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        var dragStartY = 0f
        var dragStartHeight = 0
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = event.rawY
                    dragStartHeight = hostView.height
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val newHeight = (dragStartHeight + (event.rawY - dragStartY))
                        .toInt().coerceIn(dp(90), dp(maxWidgetHeightDp()))
                    val params = hostView.layoutParams
                    params.height = newHeight
                    hostView.layoutParams = params
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val height = (hostView.height / resources.displayMetrics.density)
                        .roundToInt()
                    saveWidgetHeight(id, height)
                    try {
                        @Suppress("DEPRECATION")
                        hostView.updateAppWidgetSize(
                            Bundle(), widthDp, height, widthDp, height
                        )
                    } catch (_: Exception) {
                    }
                    true
                }
                else -> false
            }
        }
        val handleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            // Controls only show in edit mode (Edit button at the top).
            visibility = if (widgetEditMode) View.VISIBLE else View.GONE
        }
        // Drag handle to reorder widgets vertically.
        val moveHandle = text("☰", 20f, color = Color.rgb(170, 170, 170)).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(6), dp(20), dp(6))
        }
        var moveStartY = 0f
        var moveDy = 0f
        fun moveTargetIndex(dy: Float): Int {
            val center = wrapper.top + wrapper.height / 2f + dy
            var target = 0
            for (i in 0 until widgetContainer.childCount) {
                val child = widgetContainer.getChildAt(i)
                if (child !== wrapper && child.top + child.height / 2f < center) {
                    target++
                }
            }
            return target
        }
        moveHandle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    moveStartY = event.rawY
                    moveDy = 0f
                    wrapper.alpha = 0.95f
                    wrapper.getChildAt(1).visibility = View.VISIBLE
                    wrapper.getChildAt(2).visibility = View.GONE
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    moveDy = event.rawY - moveStartY
                    wrapper.translationY = moveDy
                    val current = widgetContainer.indexOfChild(wrapper)
                    val target = moveTargetIndex(moveDy)
                    val shift = (wrapper.height + dp(16)).toFloat()
                    for (i in 0 until widgetContainer.childCount) {
                        val child = widgetContainer.getChildAt(i)
                        if (child === wrapper) continue
                        child.translationY = when {
                            current < target && i in (current + 1)..target -> -shift
                            current > target && i in target until current -> shift
                            else -> 0f
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val current = widgetContainer.indexOfChild(wrapper)
                    val target = moveTargetIndex(moveDy)
                    for (i in 0 until widgetContainer.childCount) {
                        widgetContainer.getChildAt(i).translationY = 0f
                    }
                    wrapper.alpha = 1f
                    if (target == current || current < 0) {
                        wrapper.getChildAt(1).visibility = View.GONE
                        wrapper.getChildAt(2).visibility = View.VISIBLE
                    }
                    if (target != current && current >= 0) {
                        // Rebuild the widget views in the new order instead
                        // of re-attaching the same host view, which crashes
                        // with some widgets (e.g. ones containing lists).
                        val ids = (0 until widgetContainer.childCount).mapNotNull {
                            widgetContainer.getChildAt(it).tag as? Int
                        }.toMutableList()
                        if (current in ids.indices) {
                            val movedId = ids.removeAt(current)
                            ids.add(target.coerceIn(0, ids.size), movedId)
                            saveWidgetIds(ids)
                            widgetContainer.removeAllViews()
                            ids.forEach { addWidgetView(it) }
                            updateWidgetEmpty()
                        }
                    }
                    true
                }
                else -> false
            }
        }
        handleRow.addView(moveHandle)
        handleRow.addView(
            handle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val removeButton = text("✕", 18f, color = Color.rgb(170, 170, 170)).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(6), dp(20), dp(6))
            isClickable = true
            setOnClickListener { confirmRemoveWidget(id, wrapper) }
        }
        handleRow.addView(removeButton)
        wrapper.addView(
            handleRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        // While dragging to reorder, the widget collapses to this single
        // informational row; on release it returns to the full widget.
        val widgetLabel = info.loadLabel(packageManager)?.toString()
            ?: info.provider.packageName
        val dragLabel = text(widgetLabel, 20f, gravity = Gravity.START).apply {
            setBackgroundColor(Color.rgb(38, 38, 38))
            setPadding(dp(20), dp(16), dp(20), dp(16))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        wrapper.addView(
            dragLabel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        wrapper.addView(
            hostView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)
            )
        )
        val removeListener = View.OnLongClickListener {
            confirmRemoveWidget(id, wrapper)
            true
        }
        wrapper.setOnLongClickListener(removeListener)
        hostView.setOnLongClickListener(removeListener)

        widgetContainer.addView(
            wrapper,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(8), dp(16), dp(8)) }
        )
        // Ask the provider to push fresh RemoteViews into the new host view.
        try {
            val update = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
                component = info.provider
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(id))
            }
            sendBroadcast(update)
        } catch (_: Exception) {
        }
    }

    private fun savedWidgetHeight(id: Int): Int? {
        val raw = prefs.getString(KEY_WIDGET_HEIGHTS, "") ?: ""
        for (part in raw.split(",")) {
            val pieces = part.split(":")
            if (pieces.size == 2 && pieces[0].toIntOrNull() == id) {
                return pieces[1].toIntOrNull()
            }
        }
        return null
    }

    private fun saveWidgetHeight(id: Int, heightDp: Int) {
        val raw = prefs.getString(KEY_WIDGET_HEIGHTS, "") ?: ""
        val entries = raw.split(",").filter {
            it.isNotBlank() && it.substringBefore(":").toIntOrNull() != id
        } + "$id:$heightDp"
        prefs.edit().putString(KEY_WIDGET_HEIGHTS, entries.joinToString(",")).apply()
    }

    private fun confirmRemoveWidget(id: Int, wrapper: View) {
        AlertDialog.Builder(this)
            .setTitle("Remove widget?")
            .setPositiveButton("Remove") { _, _ ->
                widgetContainer.removeView(wrapper)
                try {
                    widgetHost.deleteAppWidgetId(id)
                } catch (_: Exception) {
                }
                saveWidgetIds(savedWidgetIds().filter { it != id })
                updateWidgetEmpty()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        private const val PREFS = "launcher"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_WIDGETS = "widget_ids"
        private const val KEY_WIDGET_HEIGHTS = "widget_heights"
        private const val KEY_CLOCK_APP = "clock_app"
        private const val KEY_CALENDAR_APP = "calendar_app"
        private const val PAGE_HOME = 1
        private const val WIDGET_HOST_ID = 1024
        private const val REQUEST_PICK_WIDGET = 1001
        private const val REQUEST_BIND_WIDGET = 1002
        private const val REQUEST_CONFIGURE_WIDGET = 1003

        // Preferred home apps, in order. Each inner list is one slot with
        // fallbacks (e.g. different messaging / dialer packages).
        private val DEFAULT_GROUPS: List<List<String>> = listOf(
            listOf("com.android.chrome"),
            listOf("com.google.android.gm"),
            listOf("com.bankid.bus"),
            listOf("com.openai.chatgpt"),
            listOf("com.google.android.apps.maps"),
            listOf(
                "com.google.android.apps.messaging",
                "com.samsung.android.messaging",
                "com.android.mms"
            ),
            listOf(
                "com.google.android.dialer",
                "com.samsung.android.dialer",
                "com.android.dialer"
            )
        )
    }
}
