package app.reader404.reader

import android.content.SharedPreferences
import java.security.MessageDigest

/** Independent method/order defaults with document/folder overrides and sparse page rules. */
internal object SpreadSettings {
    const val DOCUMENTS = "spread_method_documents"
    const val IMAGES = "spread_method_images"
    enum class Method(val label: Int) {
        OFF(app.reader404.R.string.spread_off), HALF(app.reader404.R.string.spread_half), AUTO(app.reader404.R.string.spread_auto)
    }
    enum class Order(val label: Int) {
        LEFT(app.reader404.R.string.spread_left_first), RIGHT(app.reader404.R.string.spread_right_first)
    }
    enum class Rule(val label: Int) {
        DEFAULT(app.reader404.R.string.spread_page_default), WHOLE(app.reader404.R.string.spread_keep_whole),
        HALF(app.reader404.R.string.spread_half)
    }
    data class Configuration(val method: Method, val order: Order) {
        val mode get() = if (method == Method.OFF) PageSequence.Mode.OFF
            else if (order == Order.LEFT) PageSequence.Mode.LEFT_FIRST else PageSequence.Mode.RIGHT_FIRST
    }
    private fun key(identity: String): String = "spread:" + MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    fun defaults(prefs: SharedPreferences, family: String) = Configuration(
        Method.entries.getOrElse(prefs.getInt(family, 0)) { Method.OFF },
        Order.entries.getOrElse(prefs.getInt(family + ":order", 0)) { Order.LEFT })
    fun configuration(prefs: SharedPreferences, family: String, identity: String): Configuration {
        val defaults = defaults(prefs, family)
        return Configuration(Method.entries.getOrElse(prefs.getInt(key(identity) + ":method", defaults.method.ordinal)) { defaults.method },
            Order.entries.getOrElse(prefs.getInt(key(identity) + ":order", defaults.order.ordinal)) { defaults.order })
    }
    fun mode(prefs: SharedPreferences, family: String, identity: String) = configuration(prefs, family, identity).mode
    fun saveDefaults(prefs: SharedPreferences, family: String, value: Configuration) {
        prefs.edit().putInt(family, value.method.ordinal).putInt(family + ":order", value.order.ordinal).apply()
    }
    fun choose(prefs: SharedPreferences, identity: String, value: Configuration?) {
        val edit = prefs.edit()
        if (value == null) edit.remove(key(identity) + ":method").remove(key(identity) + ":order")
        else edit.putInt(key(identity) + ":method", value.method.ordinal).putInt(key(identity) + ":order", value.order.ordinal)
        edit.apply()
    }
    fun overridden(prefs: SharedPreferences, identity: String) = prefs.contains(key(identity) + ":method")
    fun portable(prefs: SharedPreferences, family: String, identity: String, pageName: (String) -> String) = org.json.JSONObject().apply {
        val value=configuration(prefs,family,identity)
        put("useGlobal",!overridden(prefs,identity))
        if(overridden(prefs,identity)) {
            put("method",value.method.name.lowercase(java.util.Locale.ROOT))
            put("order",if(value.order==Order.LEFT) "ltr" else "rtl")
        }
        put("pageRules",org.json.JSONObject().apply {
            for(page in exceptions(prefs,identity)) put(pageName(page),"whole")
            for(page in forced(prefs,identity)) put(pageName(page),"half")
        })
    }
    fun restore(prefs: SharedPreferences, identity: String, data: org.json.JSONObject, pageKey: (String) -> String?) {
        val method=when(data.optString("method")) {"auto"->Method.AUTO;"half"->Method.HALF;else->Method.OFF}
        choose(prefs,identity,if(data.optBoolean("useGlobal",true)) null else Configuration(method,
            if(data.optString("order")=="rtl") Order.RIGHT else Order.LEFT))
        val rules=data.optJSONObject("pageRules") ?: org.json.JSONObject()
        val whole=mutableSetOf<String>();val half=mutableSetOf<String>()
        for(name in rules.keys()) {
            val rule = rules.optString(name)
            if (rule != "whole" && rule != "half") continue
            val page = pageKey(name) ?: continue
            if (rule == "whole") whole.add(page) else half.add(page)
        }
        prefs.edit().putStringSet(key(identity)+":whole",whole).putStringSet(key(identity)+":half",half).apply()
    }
    fun exceptions(prefs: SharedPreferences, identity: String): Set<String> =
        prefs.getStringSet(key(identity) + ":whole", emptySet())!!.toSet()
    fun forced(prefs: SharedPreferences, identity: String): Set<String> =
        prefs.getStringSet(key(identity) + ":half", emptySet())!!.toSet()
    fun rule(prefs: SharedPreferences, identity: String, page: String) = when (page) {
        in exceptions(prefs, identity) -> Rule.WHOLE
        in forced(prefs, identity) -> Rule.HALF
        else -> Rule.DEFAULT
    }
    fun pageRule(prefs: SharedPreferences, identity: String, page: String, rule: Rule) {
        val whole = exceptions(prefs, identity).toMutableSet().apply { remove(page); if (rule == Rule.WHOLE) add(page) }
        val half = forced(prefs, identity).toMutableSet().apply { remove(page); if (rule == Rule.HALF) add(page) }
        prefs.edit().putStringSet(key(identity) + ":whole", whole).putStringSet(key(identity) + ":half", half).apply()
    }
}
