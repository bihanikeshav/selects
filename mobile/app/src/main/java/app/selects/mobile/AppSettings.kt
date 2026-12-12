package app.selects.mobile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A place the owner lives. Photos within reach of it are everyday life, never trips. */
data class HomeTown(val name: String, val latitude: Double, val longitude: Double, val country: String = "")

/** What the owner can change in Settings. Plain preferences, read when needed. */
object AppSettings {
    private const val PREFS = "settings"

    /** "GENTLE", "BALANCED" or "RUTHLESS": how many photos make Best. */
    fun strictness(context: Context): String = prefs(context).getString("strictness", "BALANCED") ?: "BALANCED"

    fun setStrictness(context: Context, value: String) = prefs(context).edit().putString("strictness", value).apply()

    /** Panning shots with a sharp subject are kept, shaky ones are not. */
    fun keepMotionBlur(context: Context) = prefs(context).getBoolean("motion_blur", true)

    fun setKeepMotionBlur(context: Context, on: Boolean) = prefs(context).edit().putBoolean("motion_blur", on).apply()

    /** In group shots, the owner's eyes matter more than friends'. */
    fun myEyesFirst(context: Context) = prefs(context).getBoolean("my_eyes", true)

    fun setMyEyesFirst(context: Context, on: Boolean) = prefs(context).edit().putBoolean("my_eyes", on).apply()

    /** Heavy analysis waits for the charger. */
    fun chargingOnly(context: Context) = prefs(context).getBoolean("charging_only", false)

    fun setChargingOnly(context: Context, on: Boolean) = prefs(context).edit().putBoolean("charging_only", on).apply()

    /** "SYSTEM", "LIGHT" or "DARK": the app follows the phone unless the owner picks one. */
    fun themeMode(context: Context): String = prefs(context).getString("theme_mode", "SYSTEM") ?: "SYSTEM"

    fun setThemeMode(context: Context, value: String) = prefs(context).edit().putString("theme_mode", value).apply()

    /** Glass bars render as solid surfaces (accessibility; also easier on older phones). */
    fun reduceTransparency(context: Context) = prefs(context).getBoolean("reduce_transparency", false)

    fun setReduceTransparency(context: Context, on: Boolean) = prefs(context).edit().putBoolean("reduce_transparency", on).apply()

    /** Trips abroad: one per country (default), or one per city like trips at home. */
    fun tripsAbroadByCity(context: Context) = prefs(context).getBoolean("trips_abroad_by_city", false)

    fun setTripsAbroadByCity(context: Context, on: Boolean) = prefs(context).edit().putBoolean("trips_abroad_by_city", on).apply()

    /** Journeys the owner folded up on Trips, by key. Every other journey shows its cities. */
    fun foldedJourneys(context: Context): Set<String> = prefs(context).getStringSet("folded_journeys", emptySet()).orEmpty().toSet()

    fun setFoldedJourneys(context: Context, keys: Set<String>) = prefs(context).edit().putStringSet("folded_journeys", keys).apply()

    /** The owner closed "Set your home town" on Trips. */
    fun homePromptDismissed(context: Context) = prefs(context).getBoolean("home_prompt_dismissed", false)

    fun setHomePromptDismissed(context: Context) = prefs(context).edit().putBoolean("home_prompt_dismissed", true).apply()

    fun homeTowns(context: Context): List<HomeTown> =
        runCatching {
                val array = JSONArray(prefs(context).getString("home_towns", "[]"))
                (0 until array.length()).map { i ->
                    val item = array.getJSONObject(i)
                    HomeTown(item.getString("name"), item.getDouble("lat"), item.getDouble("lon"), item.optString("country"))
                }
            }
            .getOrDefault(emptyList())

    fun setHomeTowns(context: Context, towns: List<HomeTown>) {
        val array = JSONArray()
        towns.distinctBy { it.name to it.country }.forEach {
            array.put(JSONObject().put("name", it.name).put("lat", it.latitude).put("lon", it.longitude).put("country", it.country))
        }
        prefs(context).edit().putString("home_towns", array.toString()).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, 0)

    /** People the owner said are real, so they are not suggested as statues again. */
    fun keptAsPeople(context: android.content.Context): Set<Long> =
        context.getSharedPreferences("people", android.content.Context.MODE_PRIVATE)
            .getStringSet("kept", emptySet())
            .orEmpty()
            .mapNotNull { it.toLongOrNull() }
            .toSet()

    fun setKeptAsPeople(context: android.content.Context, ids: Set<Long>) {
        context.getSharedPreferences("people", android.content.Context.MODE_PRIVATE).edit().putStringSet("kept", ids.map { it.toString() }.toSet()).apply()
    }
}
