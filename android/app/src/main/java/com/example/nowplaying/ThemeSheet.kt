package com.example.nowplaying

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/**
 * Выдвижная панель «Оформление» внизу экрана: выбор элемента, цвет, непрозрачность, обводка, матовость,
 * размер и Liquid Glass. Сам интерфейс панели не зависит от темы, чтобы им можно было пользоваться при любых настройках.
 * Приложение под панелью меняется сразу: каждое изменение уходит в [ThemeStore], а он сообщает MainActivity.
 */
class ThemeSheet(
    private val act: Activity,
    private val onPage: (settings: Boolean) -> Unit,
    private val onCopyToPc: () -> Unit,
    private val onClose: () -> Unit
) {
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val playerIds = listOf(
        "pageBg", "pageCover", "chip", "pillBtn", "vinyl", "sheen", "spindle", "appLabel", "title", "artist", "times",
        "seekTrack", "seekFill", "seekThumb", "btnPrev", "btnPlay", "btnNext", "btnLike", "likeOn", "btnSetup"
    )
    private val settingsIds = listOf(
        "settingsBg", "setCard", "cardTitle", "cardText", "cardNote", "input", "pillAccent", "pillBtn", "stOk", "stWarn", "stErr"
    )

    private var settingsPage = false
    private var sel = "pageBg"
    private var updating = false

    private val chips = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
    private val body = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(6), dp(16), dp(24))
    }
    private val tabPlayer = pill("Плеер") { switchPage(false) }
    private val tabSettings = pill("Настройки") { switchPage(true) }

    val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(P_BG)
            cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f)
            setStroke(dp(1), 0x33FFFFFF)
        }
        elevation = dp(12).toFloat()
        isClickable = true   // касания не проходят к экрану под панелью
        visibility = View.GONE
    }

    init {
        val head = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(4))
            addView(label("Оформление", 17f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(pill("Готово", accent = true) { onClose() })
        }
        view.addView(head, LinearLayout.LayoutParams(-1, -2))

        val tabs = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(tabPlayer, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            addView(tabSettings)
        }
        view.addView(tabs, LinearLayout.LayoutParams(-1, -2))

        val presets = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(2), dp(16), dp(4))
        }
        for (p in ThemeSchema.presets) {
            presets.addView(pill(p.label, accent = p.id == "glass") {
                ThemeStore.applyPreset(act, p.id)
                renderChips()
                renderBody()
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        presets.addView(pill("Скопировать на ПК →") { onCopyToPc() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        presets.addView(pill("Сбросить всё") {
            ThemeStore.resetAll(act)
            renderChips()
            renderBody()
            Toast.makeText(act, "Оформление сброшено", Toast.LENGTH_SHORT).show()
        })
        view.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(presets) }, LinearLayout.LayoutParams(-1, -2))

        val chipRow = HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(16), dp(4), dp(16), dp(6))
            clipToPadding = false
            addView(chips)
        }
        view.addView(chipRow, LinearLayout.LayoutParams(-1, -2))

        view.addView(ScrollView(act).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        renderChips()
        renderBody()
        paintTabs()
    }

    val isShown: Boolean get() = view.visibility == View.VISIBLE

    fun show(settings: Boolean) {
        settingsPage = settings
        sel = if (settings) "settingsBg" else "pageBg"
        paintTabs()
        renderChips()
        renderBody()
        view.visibility = View.VISIBLE
    }

    fun hide() {
        view.visibility = View.GONE
    }

    /** Тема изменилась не отсюда (например, пришла с ПК): обновляем поля. */
    fun refresh() {
        if (!isShown) return
        renderChips()
        renderBody()
    }

    private fun switchPage(settings: Boolean) {
        if (settings == settingsPage) return
        settingsPage = settings
        sel = if (settings) "settingsBg" else "pageBg"
        paintTabs()
        renderChips()
        renderBody()
        onPage(settings)
    }

    // ---------------------------------------------------------------- построение

    private fun paintTabs() {
        styleTab(tabPlayer, !settingsPage)
        styleTab(tabSettings, settingsPage)
    }

    private fun styleTab(t: TextView, on: Boolean) {
        t.setTextColor(if (on) 0xFF1A1536.toInt() else Color.WHITE)
        t.background = round(if (on) Color.WHITE else 0x24FFFFFF, 20)
    }

    private fun renderChips() {
        chips.removeAllViews()
        val ids = (if (settingsPage) settingsIds else playerIds).filter { ThemeSchema.elements.containsKey(it) }
        chips.addView(chip("Параметры стекла", "__glass"))
        for (id in ids) {
            val e = ThemeSchema.elements[id]!!
            chips.addView(chip(e.label + if (ThemeStore.isChanged(id)) " •" else "", id))
        }
    }

    private fun chip(text: String, id: String): View {
        val t = pill(text) {
            sel = id
            renderChips()
            renderBody()
        }
        if (id == sel) {
            t.setTextColor(0xFF1A1536.toInt())
            t.background = round(0xFFFFD666.toInt(), 20)
        }
        return FrameLayout(act).apply {
            setPadding(0, 0, dp(8), 0)
            addView(t)
        }
    }

    private fun renderBody() {
        body.removeAllViews()
        if (sel == "__glass") {
            body.addView(label("Параметры Liquid Glass", 16f, Color.WHITE, true))
            body.addView(label("Общие для всех стеклянных элементов. Включить стекло у конкретного элемента можно переключателем «Liquid Glass» в его настройках или набором «Liquid Glass» сверху.", 12f, P_MUTED, false), lp(top = 4))
            for ((k, g) in ThemeSchema.glassProps) {
                if (k == "fps") continue   // частота обновления нужна только карточке на ПК
                addSlider(g.label, g.min, g.max, ThemeStore.glass(k), g.unit) { ThemeStore.setGlass(act, k, it) }
            }
            return
        }
        val e = ThemeSchema.elements[sel] ?: return
        body.addView(label(e.label, 16f, Color.WHITE, true))
        for (p in e.props) {
            val spec = ThemeSchema.props[p] ?: continue
            when (spec.type) {
                "color" -> addColor(e, p)
                "bool" -> addToggle(e, p)
                else -> {
                    val r = e.range(p)
                    addSlider(e.labelOf(p), r[0], r[1], ThemeStore.style(e.id).int(p), spec.unit) { ThemeStore.set(act, e.id, p, it) }
                }
            }
        }
        body.addView(pill("Сбросить этот элемент") {
            ThemeStore.reset(act, e.id)
            renderChips()
            renderBody()
        }, lp(top = 14, wrap = true))
    }

    private fun addSlider(title: String, min: Int, max: Int, value: Int, unit: String, onChange: (Int) -> Unit) {
        val shown = label("$value$unit", 13f, Color.WHITE, true)
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label(title, 13f, P_MUTED, false), LinearLayout.LayoutParams(0, -2, 1f))
            addView(shown)
        }
        body.addView(row, lp(top = 12))
        body.addView(bar(max - min, value - min) { p, fromUser ->
            if (fromUser) {
                val v = min + p
                shown.text = "$v$unit"
                onChange(v)
            }
        }, lp(top = 0))
    }

    private fun addToggle(e: ThemeSchema.Element, p: String) {
        val on = ThemeStore.style(e.id).bool(p)
        val t = pill(if (on) "Включено" else "Выключено", accent = on) {}
        t.setOnClickListener {
            val now = !ThemeStore.style(e.id).bool(p)
            ThemeStore.set(act, e.id, p, now)
            t.text = if (now) "Включено" else "Выключено"
            t.background = round(if (now) ACC else 0x24FFFFFF, 20)
            renderChips()
        }
        body.addView(label(e.labelOf(p), 13f, P_MUTED, false), lp(top = 12))
        body.addView(t, lp(top = 6, wrap = true))
    }

    private fun addColor(e: ThemeSchema.Element, p: String) {
        val spec = ThemeSchema.props[p]!!
        val cur = ThemeStore.style(e.id).str(p)
        val start = if (cur.isEmpty()) Color.WHITE else Color.parseColor(cur)
        val hsv = FloatArray(3)
        Color.colorToHSV(start, hsv)

        val swatch = View(act)
        val hex = EditText(act).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(7))
            background = round(0x40000000, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        fun paintSwatch(c: Int?) {
            swatch.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(c ?: 0x00000000)
                setStroke(dp(1), 0x66FFFFFF)
            }
        }
        val hBar = bar(360, hsv[0].roundToInt()) { _, _ -> }
        val sBar = bar(100, (hsv[1] * 100).roundToInt()) { _, _ -> }
        val vBar = bar(100, (hsv[2] * 100).roundToInt()) { _, _ -> }

        fun fromBars() {
            val c = Color.HSVToColor(floatArrayOf(hBar.progress.toFloat(), sBar.progress / 100f, vBar.progress / 100f))
            val s = String.format("#%06x", c and 0xFFFFFF)
            updating = true
            hex.setText(s)
            updating = false
            paintSwatch(c)
            ThemeStore.set(act, e.id, p, s)
        }
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) fromBars()
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                renderChips()
            }
        }
        hBar.setOnSeekBarChangeListener(listener)
        sBar.setOnSeekBarChangeListener(listener)
        vBar.setOnSeekBarChangeListener(listener)

        hex.setText(if (cur.isEmpty()) "авто" else cur)
        paintSwatch(if (cur.isEmpty()) null else start)
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                var t = s?.toString()?.trim().orEmpty()
                if (Regex("^[0-9a-fA-F]{6}$").matches(t)) t = "#$t"
                if (!Regex("^#[0-9a-fA-F]{6}$").matches(t)) return
                val c = Color.parseColor(t)
                Color.colorToHSV(c, hsv)
                hBar.progress = hsv[0].roundToInt()
                sBar.progress = (hsv[1] * 100).roundToInt()
                vBar.progress = (hsv[2] * 100).roundToInt()
                paintSwatch(c)
                ThemeStore.set(act, e.id, p, t.lowercase())
            }
        })

        body.addView(label(e.labelOf(p), 13f, P_MUTED, false), lp(top = 14))
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(swatch, LinearLayout.LayoutParams(dp(40), dp(34)).apply { marginEnd = dp(10) })
            addView(hex, LinearLayout.LayoutParams(dp(110), -2))
            if (spec.empty) {
                addView(pill("Авто") {
                    ThemeStore.set(act, e.id, p, "")
                    updating = true
                    hex.setText("авто")
                    updating = false
                    paintSwatch(null)
                    renderChips()
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            }
        }
        body.addView(row, lp(top = 6))
        body.addView(label("Тон", 11f, P_MUTED, false), lp(top = 6))
        body.addView(hBar)
        body.addView(label("Насыщенность", 11f, P_MUTED, false), lp(top = 2))
        body.addView(sBar)
        body.addView(label("Яркость", 11f, P_MUTED, false), lp(top = 2))
        body.addView(vBar)
    }

    // ---------------------------------------------------------------- мелочи

    private fun bar(max: Int, progress: Int, onChange: (Int, Boolean) -> Unit): SeekBar = SeekBar(act).apply {
        this.max = max
        this.progress = progress.coerceIn(0, max)
        progressTintList = ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList = ColorStateList.valueOf(0x40FFFFFF)
        thumbTintList = ColorStateList.valueOf(0xFFFFD666.toInt())
        setPadding(dp(4), dp(8), dp(4), dp(8))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) = onChange(p, fromUser)
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                renderChips()
            }
        })
    }

    private fun lp(top: Int = 0, wrap: Boolean = false) =
        LinearLayout.LayoutParams(if (wrap) -2 else -1, -2).apply { topMargin = dp(top) }

    private fun round(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean) = TextView(act).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun pill(text: String, accent: Boolean = false, onClick: () -> Unit) = TextView(act).apply {
        this.text = text
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = round(if (accent) ACC else 0x24FFFFFF, 20)
        isClickable = true
        setOnClickListener { onClick() }
    }

    companion object {
        private const val P_BG = 0xFF1B1930.toInt()
        private const val P_MUTED = 0xFFB9B6D6.toInt()
        private const val ACC = 0xFFD2466E.toInt()
    }
}
