package com.example.nowplaying

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.projection.MediaProjectionManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Два экрана в одной activity:
 *  - плеер: большая пластинка с обложкой, название, ползунок, крупные кнопки;
 *  - настройки: карточки (доступ к уведомлениям, работа в фоне, связь с ПК, звук, оформление).
 * Поверх любого экрана выезжает панель «Оформление» (ThemeSheet): вид каждого элемента берётся из ThemeStore.
 */
class MainActivity : Activity() {

    private enum class Page { PLAYER, SETTINGS }

    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var userSeeking = false
    private var shownCover: Bitmap? = null
    private var tintColor = DEFAULT_TINT
    private var coverFor: Bitmap? = null
    private var coverFrost = -1

    // общие
    private lateinit var playerPage: ScrollView
    private lateinit var settingsPage: ScrollView
    private lateinit var themeSheet: ThemeSheet
    private val playerBg = PageBg()
    private val settingsBg = PageBg()
    private var playerBd: Backdrop? = null
    private var settingsBd: Backdrop? = null
    private var sheetHeight = 0

    /** Всё, что нужно перечитать при смене оформления. */
    private val appliers = ArrayList<() -> Unit>()
    private val controlLps = ArrayList<LinearLayout.LayoutParams>()

    // плеер
    private lateinit var chipDot: View
    private lateinit var chipText: TextView
    private lateinit var vinyl: VinylView
    private lateinit var spin: ObjectAnimator
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var tvApp: TextView
    private lateinit var tvTime: TextView
    private lateinit var tvTotal: TextView
    private lateinit var seek: SeekBar
    private lateinit var btnPrev: IconButton
    private lateinit var btnPlay: IconButton
    private lateinit var btnNext: IconButton
    private lateinit var btnLike: IconButton
    private lateinit var btnSetup: TextView

    // настройки
    private lateinit var tvAccess: TextView
    private lateinit var tvConn: TextView
    private lateinit var etHost: EditText
    private lateinit var tvAudio: TextView

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- построение интерфейса

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeStore.load(this)

        playerPage = buildPlayer()
        settingsPage = buildSettings()
        settingsPage.visibility = View.GONE
        playerBd = Backdrop(playerPage)
        settingsBd = Backdrop(settingsPage)
        playerPage.setOnScrollChangeListener { _, _, _, _, _ -> playerBd?.invalidateAll() }
        settingsPage.setOnScrollChangeListener { _, _, _, _, _ -> settingsBd?.invalidateAll() }
        playerPage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> rebuildBackdrops() }
        settingsPage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> rebuildBackdrops() }

        sheetHeight = (resources.displayMetrics.heightPixels * 0.56f).toInt()
        themeSheet = ThemeSheet(this, { settings -> showSettings(settings) }, { copyToPc() }, { closeTheme() })

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(BG)
            addView(playerPage, FrameLayout.LayoutParams(-1, -1))
            addView(settingsPage, FrameLayout.LayoutParams(-1, -1))
            addView(themeSheet.view, FrameLayout.LayoutParams(-1, sheetHeight, Gravity.BOTTOM))
        })
        applyTheme()
    }

    // ---------------------------------------------------------------- оформление

    private fun reg(f: () -> Unit) {
        appliers.add(f)
        f()
    }

    private fun bdOf(page: Page): () -> Backdrop? = if (page == Page.PLAYER) ({ playerBd }) else ({ settingsBd })

    /** Подложка элемента: заливка, обводка, матовость, Liquid Glass. Перечитывается при смене темы. */
    private fun surface(v: View, id: String, page: Page, circle: Boolean = false, ripple: Boolean = true) {
        val d = StyledDrawable(v, ThemeStore.style(id), resources.displayMetrics.density, bdOf(page), circle)
        v.background = if (ripple) {
            val mask = GradientDrawable().apply {
                setColor(Color.WHITE)
                if (circle) shape = GradientDrawable.OVAL else cornerRadius = dp(ThemeStore.style(id).radius).toFloat()
            }
            RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), d, mask)
        } else {
            d
        }
        reg {
            d.style = ThemeStore.style(id)
            v.invalidate()
        }
    }

    private fun pill(label: String, id: String = "pillBtn", tall: Boolean = false, page: Page = Page.PLAYER, onClick: () -> Unit) = TextView(this).apply {
        text = label
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isClickable = true
        setOnClickListener { onClick() }
        surface(this, id, page)
        reg {
            val s = ThemeStore.style(id)
            setTextColor(s.fg)
            textSize = 14f * s.scale
            setPadding(dpf(16f * s.scale), dpf((if (tall) 14f else 11f) * s.scale), dpf(16f * s.scale), dpf((if (tall) 14f else 11f) * s.scale))
        }
    }

    private fun text(baseSp: Float, id: String, bold: Boolean = false) = TextView(this).apply {
        if (bold) typeface = Typeface.DEFAULT_BOLD
        reg {
            val s = ThemeStore.style(id)
            setTextColor(s.fill)
            textSize = baseSp * s.scale
        }
    }

    private fun iconButton(kind: IconButton.Kind, id: String, page: Page = Page.PLAYER, onClick: () -> Unit) = IconButton(this).apply {
        this.kind = kind
        styleId = id
        setOnClickListener { onClick() }
        surface(this, id, page, circle = true, ripple = false)
        reg { applyTheme() }
    }

    private fun stColor(id: String, fallback: Int): Int = ThemeStore.style(id).rgb("color")?.let { it or (0xFF shl 24) } ?: fallback

    private fun applyTheme() {
        for (f in appliers) f()
        applyBackgrounds()
        rebuildBackdrops()
        playerBd?.invalidateAll()
        settingsBd?.invalidateAll()
    }

    private fun applyBackgrounds() {
        val pb = ThemeStore.style("pageBg")
        val pc = ThemeStore.style("pageCover")
        playerBg.bottom = pb.rgb("color") ?: BG
        playerBg.top = pb.rgb("color2") ?: tintColor
        playerBg.orbs = pb.glass
        playerBg.coverAlpha = pc.opacity / 100f
        playerBg.zoom = pc.int("size", 100) / 100f
        playerBg.sat = pc.int("sat", 130) / 100f
        playerBg.bright = pc.int("bright", 70) / 100f
        val frost = pc.frost
        if (coverFor !== shownCover || coverFrost != frost) {
            coverFor = shownCover
            coverFrost = frost
            playerBg.cover = shownCover?.takeIf { !it.isRecycled }?.let { softCover(it, frost) }
        }
        playerBg.invalidateSelf()

        val sb = ThemeStore.style("settingsBg")
        settingsBg.top = sb.rgb("color2") ?: S_TOP
        settingsBg.bottom = sb.rgb("color") ?: S_BOTTOM
        settingsBg.invalidateSelf()

        val settingsOpen = settingsPage.visibility == View.VISIBLE
        window.statusBarColor = if (settingsOpen) settingsBg.top else playerBg.bottom
        window.navigationBarColor = if (settingsOpen) settingsBg.bottom else playerBg.bottom
    }

    /** Снимок фона страницы для стекла пересобирается, только если изменился сам фон или размер. */
    private fun rebuildBackdrops() {
        playerBd?.rebuild(
            playerBg,
            "${playerBg.top}|${playerBg.bottom}|${playerBg.orbs}|${playerBg.coverAlpha}|${playerBg.zoom}|${playerBg.sat}|${playerBg.bright}|${System.identityHashCode(playerBg.cover)}"
        )
        settingsBd?.rebuild(settingsBg, "${settingsBg.top}|${settingsBg.bottom}")
    }

    private fun openTheme() {
        themeSheet.show(settingsPage.visibility == View.VISIBLE)
        playerPage.setPadding(0, 0, 0, sheetHeight)
        settingsPage.setPadding(0, 0, 0, sheetHeight)
    }

    private fun closeTheme() {
        themeSheet.hide()
        playerPage.setPadding(0, 0, 0, 0)
        settingsPage.setPadding(0, 0, 0, 0)
    }

    private fun copyToPc() {
        Toast.makeText(this, "Отправляю на ПК…", Toast.LENGTH_SHORT).show()
        Sender.postTo(this, "/theme-in", JSONObject().put("theme", ThemeStore.exportShared())) { resp ->
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (resp != null) "Готово: пластинка, текст, ползунок и кнопки плеера скопированы на ПК"
                    else "Нет связи с ПК. Запущен ли NowPlaying в той же Wi-Fi сети?",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Ползунок трека: дорожка, заполнение и бегунок рисуются по теме (цвет, прозрачность, обводка, размер). */
    private fun applySeek() {
        val tr = ThemeStore.style("seekTrack")
        val fl = ThemeStore.style("seekFill")
        val th = ThemeStore.style("seekThumb")
        val density = resources.displayMetrics.density
        val h = max(2, (dp(4) * tr.scale).toInt())
        val bgD = GradientDrawable().apply {
            cornerRadius = h / 2f
            setColor(tr.fill)
            if (tr.lineW > 0) setStroke(max(1, (tr.lineW * density).toInt()), tr.line)
        }
        val fillD = GradientDrawable().apply {
            cornerRadius = h / 2f
            setColor(fl.fill)
        }
        val ld = LayerDrawable(arrayOf(bgD, ClipDrawable(fillD, Gravity.START, ClipDrawable.HORIZONTAL)))
        ld.setId(0, android.R.id.background)
        ld.setId(1, android.R.id.progress)
        for (i in 0..1) {
            ld.setLayerHeight(i, h)
            ld.setLayerGravity(i, Gravity.CENTER_VERTICAL)
        }
        val d = max(dp(6), (dp(14) * th.scale).toInt())
        val thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(d, d)
            setColor(th.fill)
            if (th.lineW > 0) setStroke(max(1, (th.lineW * density).toInt()), th.line)
        }
        seek.progressDrawable = ld
        seek.thumb = thumb
        seek.setPadding(max(dp(2), d / 2), dp(10), max(dp(2), d / 2), dp(10))
    }

    // ---------------------------------------------------------------- плеер

    private fun buildPlayer(): ScrollView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }

        // ---- верхняя панель: статус связи, кнопка оформления и кнопка настроек ----
        chipDot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GRAY) } }
        chipText = TextView(this).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener { showSettings(true) }
            addView(chipDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            addView(chipText, LinearLayout.LayoutParams(-2, -2))
        }
        surface(chip, "chip", Page.PLAYER)
        reg {
            val s = ThemeStore.style("chip")
            chipText.setTextColor(s.fg)
            chipText.textSize = 13f * s.scale
            chip.setPadding(dpf(12f * s.scale), dpf(8f * s.scale), dpf(14f * s.scale), dpf(8f * s.scale))
        }

        val tune = iconButton(IconButton.Kind.TUNE, "pillBtn") { openTheme() }
        val tuneLp = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) }
        reg {
            val px = (dp(40) * ThemeStore.style("pillBtn").scale).toInt()
            tuneLp.width = px
            tuneLp.height = px
            tune.requestLayout()
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(tune, tuneLp)
            addView(pill("Настройки") { showSettings(true) })
        }
        col.addView(top, LinearLayout.LayoutParams(-1, -2))

        // ---- пластинка по центру свободного места ----
        val dm = resources.displayMetrics
        val baseSize = min(min(dm.widthPixels - dp(72), dp(320)), (dm.heightPixels * 0.40f).toInt())
        vinyl = VinylView(this)
        spin = ObjectAnimator.ofFloat(vinyl, "angle", 0f, 360f).apply {
            duration = 6000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
            pause()
        }
        val vinylLp = FrameLayout.LayoutParams(baseSize, baseSize, Gravity.CENTER)
        val vinylBox = FrameLayout(this).apply {
            minimumHeight = baseSize + dp(32)
            addView(vinyl, vinylLp)
        }
        reg {
            vinyl.applyTheme()
            val px = (baseSize * ThemeStore.style("vinyl").scale).toInt()
            vinylLp.width = px
            vinylLp.height = px
            vinylBox.minimumHeight = px + dp(32)
            vinyl.requestLayout()
        }
        col.addView(vinylBox, LinearLayout.LayoutParams(-1, 0, 1f))

        // ---- название, исполнитель и сердечко ----
        tvTitle = text(21f, "title", bold = true).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
        }
        tvArtist = text(15f, "artist").apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        tvApp = text(12f, "appLabel").apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        btnLike = iconButton(IconButton.Kind.HEART, "btnLike") { controller?.let { MediaUtil.execute(it, "like") } }
        val likeLp = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) }
        reg {
            val px = (dp(48) * ThemeStore.style("btnLike").scale).toInt()
            likeLp.width = px
            likeLp.height = px
            btnLike.requestLayout()
        }
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tvTitle)
            addView(tvArtist, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
            addView(tvApp, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(names, LinearLayout.LayoutParams(0, -2, 1f))
            addView(btnLike, likeLp)
        }
        col.addView(titleRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // ---- кнопка «Включить доступ», если его нет ----
        btnSetup = pill("Включить доступ к уведомлениям", "btnSetup") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btnSetup.visibility = View.GONE
        col.addView(btnSetup, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // ---- ползунок и время ----
        seek = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) tvTime.text = fmt(p.toLong())
                }

                override fun onStartTrackingTouch(sb: SeekBar) {
                    userSeeking = true
                }

                override fun onStopTrackingTouch(sb: SeekBar) {
                    userSeeking = false
                    controller?.let { MediaUtil.execute(it, "seek", sb.progress.toLong()) }
                }
            })
        }
        reg { applySeek() }
        col.addView(seek, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        tvTime = text(12f, "times").apply { text = "00:00" }
        tvTotal = text(12f, "times").apply { text = "--:--" }
        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(tvTime, LinearLayout.LayoutParams(0, -2, 1f))
            addView(tvTotal)
        }
        col.addView(times, LinearLayout.LayoutParams(-1, -2))

        // ---- кнопки управления: три крупные кнопки по центру ----
        btnPrev = iconButton(IconButton.Kind.PREV, "btnPrev") { controller?.let { MediaUtil.execute(it, "prev") } }
        btnPlay = iconButton(IconButton.Kind.PLAY, "btnPlay") { controller?.let { MediaUtil.execute(it, "toggle") } }
        btnNext = iconButton(IconButton.Kind.NEXT, "btnNext") { controller?.let { MediaUtil.execute(it, "next") } }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for ((b, spec) in listOf(btnPrev to ("btnPrev" to 60), btnPlay to ("btnPlay" to 80), btnNext to ("btnNext" to 60))) {
            val cellLp = LinearLayout.LayoutParams(0, dp(80), 1f)
            controlLps.add(cellLp)
            controls.addView(cell(b, spec.second, spec.first), cellLp)
        }
        reg {
            // ряд кнопок растёт вместе с самой крупной из них
            val m = max(1f, max(ThemeStore.style("btnPrev").scale, max(ThemeStore.style("btnPlay").scale, ThemeStore.style("btnNext").scale)))
            for (l in controlLps) l.height = (dp(80) * m).toInt()
            controls.requestLayout()
        }
        col.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        return ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            background = playerBg
            addView(col, FrameLayout.LayoutParams(-1, -2))
        }
    }

    /** Ячейка одинаковой ширины, в центре которой стоит кнопка; её размер берётся из темы. */
    private fun cell(button: View, baseDp: Int, id: String): FrameLayout {
        val lp = FrameLayout.LayoutParams(dp(baseDp), dp(baseDp), Gravity.CENTER)
        reg {
            val px = (dp(baseDp) * ThemeStore.style(id).scale).toInt()
            lp.width = px
            lp.height = px
            button.requestLayout()
        }
        return FrameLayout(this).apply { addView(button, lp) }
    }

    private fun card(title: String, description: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(18))
        surface(this, "setCard", Page.SETTINGS, ripple = false)
        addView(text(16f, "cardTitle", bold = true).also { it.text = title })
        addView(
            text(13f, "cardText").apply { text = description },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        )
    }

    private fun note(message: String) = text(12f, "cardNote").apply { text = message }

    private fun buildSettings(): ScrollView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(32))
        }

        val headerVinyl = VinylView(this)
        reg { headerVinyl.applyTheme() }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(pill("← Назад", page = Page.SETTINGS) { showSettings(false) })
            addView(
                text(22f, "cardTitle", bold = true).apply { text = "Настройки" },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16) }
            )
            addView(headerVinyl, LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        col.addView(header, LinearLayout.LayoutParams(-1, -2))

        // ---- 1. доступ к уведомлениям ----
        tvAccess = text(14f, "cardTitle", bold = true)
        val c1 = card("1. Доступ к уведомлениям", "Нужен, чтобы приложение видело, что играет, и могло управлять плеером.")
        c1.addView(tvAccess, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        c1.addView(
            pill("Открыть настройки доступа", "pillAccent", tall = true, page = Page.SETTINGS) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        )
        c1.addView(
            note("Если Android пишет «ограниченная настройка»: Настройки → Приложения → NowPlaying → ⋮ → «Разрешить ограниченные настройки»."),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        )
        col.addView(c1, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })

        // ---- 2. работа в фоне ----
        val c2 = card("2. Работа в фоне", "Чтобы Android не отключал связь с ПК при выключенном экране.")
        c2.addView(
            pill("Открыть настройки приложения", tall = true, page = Page.SETTINGS) {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        )
        c2.addView(
            note("Там откройте «Батарея» и выберите «Без ограничений»."),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        )
        col.addView(c2, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // ---- 3. связь с ПК ----
        tvConn = text(14f, "cardTitle", bold = true)
        val c3 = card("3. Связь с ПК", "Телефон ищет компьютер сам: NowPlaying должен быть запущен на ПК в той же Wi-Fi сети.")
        c3.addView(tvConn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        c3.addView(
            note("IP компьютера (нужен, только если автопоиск не сработал):"),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        )
        etHost = EditText(this).apply {
            hint = "например 192.168.1.50"
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setText(Sender.host(this@MainActivity))
        }
        surface(etHost, "input", Page.SETTINGS, ripple = false)
        reg {
            val s = ThemeStore.style("input")
            etHost.setTextColor(s.fg)
            etHost.setHintTextColor((s.fg and 0xFFFFFF) or (0x80 shl 24))
        }
        c3.addView(etHost, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        val save = pill("Сохранить", tall = true, page = Page.SETTINGS) {
            Sender.saveHost(this, etHost.text.toString())
            Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        }
        val test = pill("Проверить связь", "pillAccent", tall = true, page = Page.SETTINGS) { testConnection() }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(save, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            addView(test, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        }
        c3.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        col.addView(c3, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // ---- 4. звук на ПК ----
        tvAudio = text(14f, "cardTitle", bold = true)
        val c4 = card(
            "4. Звук на ПК",
            "Когда в NowPlaying на ПК выбран источник «Телефон», звук телефона идёт в наушники ПК. Нужен Android 10 или новее."
        )
        c4.addView(tvAudio, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val audioRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pill("Разрешить", "pillAccent", tall = true, page = Page.SETTINGS) { enableAudio() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            addView(pill("Выключить", tall = true, page = Page.SETTINGS) { stopService(Intent(this@MainActivity, AudioStreamService::class.java)) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        }
        c4.addView(audioRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        c4.addView(
            note(
                "Нажмите «Разрешить» и в системном окне подтвердите «Начать». Это нужно один раз после каждого перезапуска телефона или приложения. " +
                    "Некоторые приложения запрещают перехват своего звука, тогда звук не пойдёт. Голос и звонки не передаются. " +
                    "Чтобы звук не играл ещё и на телефоне, уберите громкость на телефоне или подключите к нему наушники."
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        )
        col.addView(c4, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // ---- 5. оформление ----
        val c5 = card(
            "5. Оформление",
            "Цвет, прозрачность, обводка, матовость и размер каждого элемента, а также Liquid Glass. Оформление можно скопировать на ПК."
        )
        c5.addView(
            pill("Открыть оформление", "pillAccent", tall = true, page = Page.SETTINGS) { openTheme() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        )
        col.addView(c5, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        return ScrollView(this).apply {
            background = settingsBg
            addView(col, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private fun enableAudio() {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, "Для передачи звука нужен Android 10 или новее", Toast.LENGTH_LONG).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) enableAudio()
            else Toast.makeText(this, "Без доступа к записи звука передача не работает", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                startForegroundService(
                    Intent(this, AudioStreamService::class.java).putExtra("code", resultCode).putExtra("data", data)
                )
            } else {
                Toast.makeText(this, "Разрешение не выдано", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showSettings(show: Boolean) {
        settingsPage.visibility = if (show) View.VISIBLE else View.GONE
        playerPage.visibility = if (show) View.GONE else View.VISIBLE
        if (themeSheet.isShown) themeSheet.show(show)
        applyBackgrounds()
        refresh()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            themeSheet.isShown -> closeTheme()
            settingsPage.visibility == View.VISIBLE -> showSettings(false)
            else -> super.onBackPressed()
        }
    }

    private fun testConnection() {
        Sender.saveHost(this, etHost.text.toString())
        val json = JSONObject()
            .put("title", "Связь работает")
            .put("artist", "NowPlaying")
            .put("app", "Тест")
            .put("playing", false)
            .put("position", 0)
            .put("duration", 0)
        Toast.makeText(this, "Проверяю...", Toast.LENGTH_SHORT).show()
        Sender.post(this, json) { resp ->
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (resp != null) "Готово, карточка появилась на ПК"
                    else "Нет связи с ПК. Запущен ли NowPlaying? Та же ли Wi-Fi сеть? Порты 8765 и 8766 открыты в брандмауэре?",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ---------------------------------------------------------------- обновление данных

    override fun onResume() {
        super.onResume()
        AudioStreamService.restoreIfStale(this)   // если громкость осталась выключенной после закрытия приложения
        ThemeStore.listener = { applyTheme() }
        ThemeStore.externalListener = { themeSheet.refresh() }
        applyTheme()   // оформление могло прийти с ПК, пока приложение было свёрнуто
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        ThemeStore.listener = null
        ThemeStore.externalListener = null
        handler.removeCallbacks(ticker)
    }

    private fun fmt(ms: Long): String {
        if (ms < 0) return "--:--"
        val s = ms / 1000
        val h = s / 3600
        val m = s % 3600 / 60
        val x = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, x) else "%02d:%02d".format(m, x)
    }

    private fun notificationAccessGranted(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(packageName)
    }

    /** Цвет фона из средней окраски обложки, затемнённый, чтобы белый текст читался. */
    private fun tintFor(bmp: Bitmap?): Int {
        if (bmp == null || bmp.isRecycled) return DEFAULT_TINT
        return try {
            val px = Bitmap.createScaledBitmap(bmp, 1, 1, true).getPixel(0, 0)
            val hsv = FloatArray(3)
            Color.colorToHSV(px, hsv)
            hsv[1] = min(1f, hsv[1] * 1.1f)
            hsv[2] = hsv[2].coerceIn(0.28f, 0.42f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            DEFAULT_TINT
        }
    }

    private fun setChip(color: Int, label: String) {
        (chipDot.background as GradientDrawable).setColor(color)
        chipText.text = label
    }

    private fun refresh() {
        val access = notificationAccessGranted()
        val list: List<MediaController>? = try {
            (getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager)
                .getActiveSessions(ComponentName(this, MediaListenerService::class.java))
        } catch (_: SecurityException) {
            null
        }

        val c = if (list != null) MediaUtil.pick(list) else null
        controller = c
        val md = c?.metadata
        val st = c?.playbackState
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()

        if (c == null || md == null || title.isBlank()) {
            tvTitle.text = if (list == null) "Нужен доступ" else "Ничего не играет"
            tvArtist.text = if (list == null) "Выдайте доступ к уведомлениям, чтобы видеть трек" else "Включите музыку в любом плеере"
            tvApp.text = ""
            tvTotal.text = "--:--"
            if (!userSeeking) {
                tvTime.text = "00:00"
                seek.progress = 0
            }
            seek.max = 1
            seek.isEnabled = false
            btnPlay.kind = IconButton.Kind.PLAY
            btnLike.kind = IconButton.Kind.HEART
            for (b in listOf(btnPrev, btnPlay, btnNext, btnLike)) b.isEnabled = false
            vinyl.cover = null
            shownCover = null
            if (coverFor != null || tintColor != DEFAULT_TINT) {
                applyTint(null)
                applyBackgrounds()
                rebuildBackdrops()
            }
            if (!spin.isPaused) spin.pause()
        } else {
            val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
            val playing = st?.state == PlaybackState.STATE_PLAYING
            val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
            val pos = MediaUtil.position(st)
            val like = MediaUtil.likeAction(st)

            tvTitle.text = title
            tvArtist.text = artist
            tvApp.text = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(c.packageName, 0)).toString()
            } catch (_: Exception) {
                c.packageName
            }
            tvTotal.text = if (duration > 0) fmt(duration) else "--:--"
            seek.max = if (duration > 0) duration.toInt() else 1
            if (!userSeeking) {
                seek.progress = pos.coerceAtMost(seek.max.toLong()).toInt()
                tvTime.text = fmt(pos)
            }
            seek.isEnabled = st != null && (st.actions and PlaybackState.ACTION_SEEK_TO) != 0L && duration > 0

            btnPlay.kind = if (playing) IconButton.Kind.PAUSE else IconButton.Kind.PLAY
            btnLike.kind = if (MediaUtil.isLiked(like)) IconButton.Kind.HEART_FILLED else IconButton.Kind.HEART
            for (b in listOf(btnPrev, btnPlay, btnNext)) b.isEnabled = true
            btnLike.isEnabled = like != null

            val cover = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            if (cover !== shownCover) {
                shownCover = cover
                vinyl.cover = cover
                applyTint(cover)
                applyBackgrounds()
                rebuildBackdrops()
            }
            if (playing) {
                if (spin.isPaused) spin.resume()
            } else if (!spin.isPaused) {
                spin.pause()
            }
        }

        // ---- статус связи ----
        val ago = System.currentTimeMillis() - Sender.lastOk
        val target = Sender.target(this)
        val connected = Sender.lastOk > 0 && ago < 15000
        btnSetup.visibility = if (access) View.GONE else View.VISIBLE
        when {
            !access -> setChip(stColor("stErr", 0xFFFF5A5F.toInt()), "Нет доступа к уведомлениям")
            connected -> setChip(stColor("stOk", 0xFF3DDC84.toInt()), "ПК подключён")
            else -> setChip(stColor("stWarn", 0xFFFFB020.toInt()), "Ищу ПК в Wi-Fi...")
        }

        if (settingsPage.visibility == View.VISIBLE) {
            tvAccess.text = if (access) "✓ Доступ выдан" else "✗ Доступ не выдан"
            tvAccess.setTextColor(if (access) stColor("stOk", 0xFF3DDC84.toInt()) else stColor("stErr", 0xFFFF5A5F.toInt()))
            tvConn.text = when {
                connected -> "✓ Подключено" + if (target.isNotEmpty()) " ($target)" else ""
                target.isEmpty() -> "… Ищу компьютер в Wi-Fi сети"
                else -> "✗ Нет ответа от $target"
            }
            val (audioText, audioColor) = when {
                !AudioStreamService.armed -> "Не разрешено: нажмите «Разрешить»" to stColor("stWarn", 0xFFFFB020.toInt())
                AudioStreamService.active -> "✓ Звук идёт на ПК" to stColor("stOk", 0xFF3DDC84.toInt())
                AudioStreamService.error.isNotEmpty() -> "✗ ${AudioStreamService.error}" to stColor("stErr", 0xFFFF5A5F.toInt())
                AudioStreamService.wanted -> "… Подключаюсь к ПК" to stColor("stWarn", 0xFFFFB020.toInt())
                else -> "Разрешено. Передача включится, когда на ПК выбран источник «Телефон»" to ThemeStore.style("cardText").fill
            }
            tvAudio.text = audioText +
                (if (AudioStreamService.mutedNow) "\nЗвук «Медиа» на телефоне выключен: музыка играет только на ПК" else "") +
                (if (AudioStreamService.muteNote.isNotEmpty()) "\n" + AudioStreamService.muteNote else "")
            tvAudio.setTextColor(audioColor)
            tvConn.setTextColor(
                when {
                    connected -> stColor("stOk", 0xFF3DDC84.toInt())
                    target.isEmpty() -> stColor("stWarn", 0xFFFFB020.toInt())
                    else -> stColor("stErr", 0xFFFF5A5F.toInt())
                }
            )
        }
    }

    private fun applyTint(cover: Bitmap?) {
        shownCover = cover
        tintColor = tintFor(cover)
    }

    companion object {
        private const val REQ_MIC = 11
        private const val REQ_PROJECTION = 12
        private const val BG = 0xFF0E0F13.toInt()
        private const val DEFAULT_TINT = 0xFF2A2140.toInt()

        // стиль экрана настроек по умолчанию (как у виджета на ПК)
        private const val S_TOP = 0xFF1D1842.toInt()
        private const val S_BOTTOM = 0xFF0D0B1C.toInt()
    }
}
