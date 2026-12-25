package com.example.nowplaying

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Схема оформления: assets/theme-schema.json (тот же файл, что и на ПК).
 * Здесь только элементы телефона; общие с ПК перечислены в [shared].
 */
object ThemeSchema {
    class Prop(val key: String, val type: String, val label: String, val min: Int, val max: Int, val unit: String, val empty: Boolean)

    class Element(
        val id: String,
        val label: String,
        val props: List<String>,
        val def: Map<String, Any>,
        val labels: Map<String, String>,
        val ranges: Map<String, IntArray>
    ) {
        fun range(p: String): IntArray = ranges[p] ?: intArrayOf(ThemeSchema.props[p]!!.min, ThemeSchema.props[p]!!.max)
        fun labelOf(p: String): String = labels[p] ?: ThemeSchema.props[p]!!.label
    }

    class GlassProp(val key: String, val min: Int, val max: Int, val unit: String, val label: String)
    class Preset(val id: String, val label: String, val glass: JSONObject, val el: JSONObject)

    val props = LinkedHashMap<String, Prop>()
    val elements = LinkedHashMap<String, Element>()
    val shared = HashSet<String>()
    val glassDefaults = LinkedHashMap<String, Int>()
    val glassProps = LinkedHashMap<String, GlassProp>()
    val presets = ArrayList<Preset>()
    private var loaded = false

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        val root = JSONObject(ctx.assets.open("theme-schema.json").bufferedReader(Charsets.UTF_8).use { it.readText() })

        val pr = root.getJSONObject("props")
        for (k in pr.keys()) {
            val o = pr.getJSONObject(k)
            props[k] = Prop(k, o.getString("type"), o.getString("label"), o.optInt("min"), o.optInt("max"), o.optString("unit"), o.optBoolean("empty"))
        }

        val gd = root.getJSONObject("glassDefaults")
        for (k in gd.keys()) glassDefaults[k] = gd.getInt(k)
        val gp = root.getJSONObject("glassProps")
        for (k in gp.keys()) {
            val o = gp.getJSONObject(k)
            glassProps[k] = GlassProp(k, o.getInt("min"), o.getInt("max"), o.optString("unit"), o.getString("label"))
        }

        val sh = root.getJSONArray("shared")
        for (i in 0 until sh.length()) shared.add(sh.getString(i))

        val els = root.getJSONArray("elements")
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val dev = e.getJSONArray("dev")
            var phone = false
            for (j in 0 until dev.length()) if (dev.getString(j) == "phone") phone = true
            if (!phone) continue

            val plist = ArrayList<String>()
            val pa = e.getJSONArray("props")
            for (j in 0 until pa.length()) plist.add(pa.getString(j))

            val def = LinkedHashMap<String, Any>()
            val d = e.getJSONObject("def")
            for (k in d.keys()) def[k] = d.get(k)
            val dp = e.optJSONObject("defPhone")
            if (dp != null) for (k in dp.keys()) def[k] = dp.get(k)

            val labels = HashMap<String, String>()
            val lo = e.optJSONObject("labels")
            if (lo != null) for (k in lo.keys()) labels[k] = lo.getString(k)

            val ranges = HashMap<String, IntArray>()
            val ro = e.optJSONObject("ranges")
            if (ro != null) for (k in ro.keys()) {
                val a = ro.getJSONArray(k)
                ranges[k] = intArrayOf(a.getInt(0), a.getInt(1))
            }
            val id = e.getString("id")
            elements[id] = Element(id, e.getString("label"), plist, def, labels, ranges)
        }

        val ps = root.getJSONArray("presets")
        for (i in 0 until ps.length()) {
            val p = ps.getJSONObject(i)
            presets.add(Preset(p.getString("id"), p.getString("label"), p.optJSONObject("glass") ?: JSONObject(), p.optJSONObject("el") ?: JSONObject()))
        }
        loaded = true
    }
}

/** Готовые (с учётом умолчаний) значения одного элемента. */
class Style(private val v: Map<String, Any>) {
    fun has(k: String) = v.containsKey(k)
    fun int(k: String, d: Int = 0): Int = (v[k] as? Number)?.toInt() ?: d
    fun bool(k: String) = v[k] == true
    fun str(k: String): String = (v[k] as? String) ?: ""

    /** Цвет без прозрачности или null, если не задан (пустая строка = «авто»). */
    fun rgb(k: String): Int? {
        val s = v[k] as? String
        if (s.isNullOrEmpty()) return null
        return try {
            Color.parseColor(s)
        } catch (_: Exception) {
            null
        }
    }

    private fun withAlpha(rgb: Int, pct: Int): Int = (rgb and 0xFFFFFF) or ((pct.coerceIn(0, 100) * 255 / 100) shl 24)

    /** Цвет заливки/текста с учётом непрозрачности. */
    val fill: Int get() = withAlpha(rgb("color") ?: Color.TRANSPARENT, if (has("opacity")) int("opacity", 100) else 100)

    /** Цвет значка с учётом его непрозрачности. */
    val fg: Int get() = withAlpha(rgb("fg") ?: Color.WHITE, if (has("fgA")) int("fgA", 100) else 100)

    val line: Int get() = withAlpha(rgb("stroke") ?: Color.WHITE, int("strokeA", 100))
    val lineW: Int get() = if (has("strokeW")) int("strokeW", 0) else 0
    val frost: Int get() = int("frost", 0)
    val scale: Float get() = int("size", 100) / 100f
    val radius: Int get() = int("radius", 0)
    val glass: Boolean get() = bool("glass")
    val opacity: Int get() = int("opacity", 100)
}

/** Текущая тема телефона: хранит только правки относительно умолчаний, сохраняется в SharedPreferences. */
object ThemeStore {
    private const val PREFS = "theme"
    private const val KEY = "json"
    private val HEX = Regex("^#[0-9a-fA-F]{6}$")
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var theme = JSONObject()
    private var loaded = false

    /** Вызывается в главном потоке после любого изменения (в том числе пришедшего с ПК). */
    @Volatile
    var listener: (() -> Unit)? = null

    /** Вызывается только когда тема пришла извне (с ПК): панель оформления обновляет свои поля. */
    @Volatile
    var externalListener: (() -> Unit)? = null

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        ThemeSchema.load(ctx)
        val text = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        theme = try {
            sanitize(JSONObject(text ?: "{}"))
        } catch (_: Exception) {
            sanitize(JSONObject())
        }
        loaded = true
    }

    // ---------------- чтение ----------------

    private fun el(): JSONObject = theme.optJSONObject("el") ?: JSONObject().also { theme.put("el", it) }
    private fun glassObj(): JSONObject = theme.optJSONObject("glass") ?: JSONObject().also { theme.put("glass", it) }

    fun style(id: String): Style {
        val e = ThemeSchema.elements[id] ?: return Style(emptyMap())
        val m = LinkedHashMap<String, Any>(e.def)
        val o = el().optJSONObject(id)
        if (o != null) for (k in o.keys()) if (e.props.contains(k)) m[k] = o.get(k)
        return Style(m)
    }

    fun glass(key: String): Int = glassObj().optInt(key, ThemeSchema.glassDefaults[key] ?: 0)

    fun isChanged(id: String): Boolean = el().has(id)

    // ---------------- проверка значений ----------------

    private fun clean(e: ThemeSchema.Element, p: String, raw: Any?): Any? {
        val spec = ThemeSchema.props[p] ?: return null
        if (!e.props.contains(p)) return null
        return when (spec.type) {
            "color" -> {
                val s = raw as? String ?: return null
                if (s.isEmpty() && spec.empty) "" else if (HEX.matches(s)) s.lowercase() else null
            }
            "bool" -> raw as? Boolean
            else -> {
                val n = (raw as? Number)?.toDouble() ?: return null
                if (n.isNaN() || n.isInfinite()) return null
                val r = e.range(p)
                n.roundToInt().coerceIn(r[0], r[1])
            }
        }
    }

    private fun cleanGlassValue(key: String, raw: Any?): Int? {
        val spec = ThemeSchema.glassProps[key] ?: return null
        val n = (raw as? Number)?.toDouble() ?: return null
        if (n.isNaN() || n.isInfinite()) return null
        return n.roundToInt().coerceIn(spec.min, spec.max)
    }

    /** Приводит любые входные данные к безопасной теме: лишнее отбрасывается, числа ограничиваются. */
    private fun sanitize(raw: JSONObject): JSONObject {
        val out = JSONObject()
        val g = JSONObject()
        val rg = raw.optJSONObject("glass")
        if (rg != null) for (k in ThemeSchema.glassProps.keys) {
            if (rg.has(k)) cleanGlassValue(k, rg.opt(k))?.let { g.put(k, it) }
        }
        val els = JSONObject()
        val re = raw.optJSONObject("el")
        if (re != null) {
            for (id in re.keys()) {
                val e = ThemeSchema.elements[id] ?: continue
                val ro = re.optJSONObject(id) ?: continue
                val o = JSONObject()
                for (p in e.props) {
                    if (!ro.has(p)) continue
                    clean(e, p, ro.opt(p))?.let { o.put(p, it) }
                }
                if (o.length() > 0) els.put(id, o)
            }
        }
        out.put("v", 1)
        out.put("glass", g)
        out.put("el", els)
        return out
    }

    // ---------------- изменение ----------------

    @Synchronized
    fun set(ctx: Context, id: String, prop: String, value: Any?) {
        val e = ThemeSchema.elements[id] ?: return
        val o = el().optJSONObject(id) ?: JSONObject()
        if (value == null) {
            o.remove(prop)
        } else {
            val v = clean(e, prop, value) ?: return
            o.put(prop, v)
        }
        if (o.length() == 0) el().remove(id) else el().put(id, o)
        save(ctx)
    }

    @Synchronized
    fun setGlass(ctx: Context, key: String, value: Int) {
        val v = cleanGlassValue(key, value) ?: return
        glassObj().put(key, v)
        save(ctx)
    }

    @Synchronized
    fun reset(ctx: Context, id: String) {
        el().remove(id)
        save(ctx)
    }

    @Synchronized
    fun resetAll(ctx: Context) {
        theme = sanitize(JSONObject())
        save(ctx)
    }

    @Synchronized
    fun applyPreset(ctx: Context, presetId: String) {
        val p = ThemeSchema.presets.firstOrNull { it.id == presetId } ?: return
        theme = sanitize(JSONObject().put("glass", p.glass).put("el", p.el))
        save(ctx)
    }

    // ---------------- обмен с ПК ----------------

    /** Готовые значения общих элементов: на ПК они применятся как есть, и вид совпадёт. */
    @Synchronized
    fun exportShared(): JSONObject {
        val out = JSONObject()
        val g = JSONObject()
        for (k in ThemeSchema.glassProps.keys) g.put(k, glass(k))
        val els = JSONObject()
        for (id in ThemeSchema.shared) {
            val e = ThemeSchema.elements[id] ?: continue
            val o = JSONObject()
            val st = style(id)
            for (p in e.props) {
                val v = when (ThemeSchema.props[p]?.type) {
                    "bool" -> st.bool(p)
                    "color" -> st.str(p)
                    else -> st.int(p)
                }
                o.put(p, v)
            }
            els.put(id, o)
        }
        out.put("v", 1)
        out.put("glass", g)
        out.put("el", els)
        return out
    }

    /** Принимает тему с ПК: заменяются только общие элементы и параметры стекла, остальное остаётся как было. */
    @Synchronized
    fun importShared(ctx: Context, raw: JSONObject) {
        val inc = sanitize(raw)
        val g = inc.getJSONObject("glass")
        for (k in g.keys()) glassObj().put(k, g.get(k))
        val ie = inc.getJSONObject("el")
        for (id in ThemeSchema.shared) {
            if (ie.has(id)) el().put(id, ie.getJSONObject(id))
        }
        save(ctx)
        main.post { externalListener?.invoke() }
    }

    private fun save(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, theme.toString()).apply()
        main.post { listener?.invoke() }
    }
}
