package app.selects.mobile.trips

import java.util.Locale

/**
 * Names a journey from its trips: the state they share ("Kerala"), a part of India ("Northeast"),
 * a part of the world ("Europe"), or its first and last stop.
 */
object JourneyNaming {
    /** One trip of a journey: its name, and where it is (ISO country, GeoNames state). */
    data class Stop(val name: String?, val country: String?, val region: String?)

    /** Share of stops that must sit in one part of India for the journey to take its name. */
    private const val ZONE_SHARE = 0.75

    private val zones: Map<String, String> =
        buildMap {
            fun zone(name: String, vararg states: String) = states.forEach { put(it, name) }
            zone("Northeast", "Assam", "Meghalaya", "Arunachal Pradesh", "Nagaland", "Manipur", "Mizoram", "Tripura", "Sikkim")
            zone(
                "North India",
                "Delhi", "Haryana", "Punjab", "Chandigarh", "Himachal Pradesh", "Jammu and Kashmir", "Ladakh", "Uttarakhand", "Uttar Pradesh", "Rajasthan",
            )
            zone("South India", "Kerala", "Tamil Nadu", "Karnataka", "Andhra Pradesh", "Telangana", "Puducherry", "Lakshadweep", "Andaman and Nicobar")
            zone("West India", "Maharashtra", "Goa", "Gujarat", "Dadra and Nagar Haveli and Daman and Diu")
            zone("East India", "West Bengal", "Odisha", "Bihar", "Jharkhand")
            zone("Central India", "Madhya Pradesh", "Chhattisgarh")
        }

    private val regions: Map<String, String> =
        buildMap {
            fun region(name: String, codes: String) = codes.split(' ').forEach { put(it, name) }
            region(
                "Europe",
                "AL AD AT BY BE BA BG HR CY CZ DK EE FI FR DE GR HU IS IE IT XK LV LI LT LU MT MD MC ME NL MK NO PL PT RO SM RS SK SI ES SE CH UA GB VA",
            )
            region("Southeast Asia", "TH VN KH LA MY SG ID PH MM BN TL")
            region("Middle East", "AE OM QA SA BH KW JO IL PS LB SY IQ IR YE EG TR")
            region("South Asia", "IN NP LK BT BD MV PK AF")
            region("Central Asia", "KZ UZ KG TJ TM")
            region("East Asia", "JP KR CN TW HK MO MN")
            region("North America", "US CA MX")
            region("Oceania", "AU NZ FJ")
            region("East Africa", "KE TZ UG RW ET")
            region("South America", "BR AR CL PE CO EC BO UY PY")
        }

    fun countryName(code: String): String =
        Locale("", code.uppercase(Locale.ROOT)).getDisplayCountry(Locale.ENGLISH).takeIf { it.isNotBlank() } ?: code

    fun title(stops: List<Stop>, homeCountries: Set<String>): String? {
        if (stops.size < 2) return stops.firstOrNull()?.name
        val home = homeCountries.map { it.uppercase(Locale.ROOT) }.toSet()
        val foreign = stops.mapNotNull { it.country?.uppercase(Locale.ROOT) }.filter { it !in home }.distinct()
        if (foreign.size >= 2) {
            foreign.map { regions[it] }.distinct().singleOrNull()?.let { return it }
            return if (foreign.size == 2) "${countryName(foreign[0])} & ${countryName(foreign[1])}"
            else "${countryName(foreign.first())} to ${countryName(foreign.last())}"
        }
        if (foreign.isEmpty()) {
            val states = stops.map { it.region?.takeIf(String::isNotBlank) }
            states.distinct().singleOrNull()?.let { return it }
            if ("IN" in home || stops.all { it.country.equals("IN", true) }) {
                val zone = states.mapNotNull { zones[it] }.groupingBy { it }.eachCount().maxByOrNull { it.value }
                if (zone != null && zone.value >= stops.size * ZONE_SHARE) return zone.key
            }
        }
        val names = stops.mapNotNull { it.name }
        return when {
            names.size < 2 -> names.firstOrNull()
            names.size == 2 || names.first() == names.last() && names.distinct().size == 2 -> names.distinct().joinToString(" & ")
            else -> "${names.first()} to ${names.last()}"
        }
    }

    /** Where a trip is: the country and state most of its located photos fall in (sampled evenly; deserts have no towns). */
    fun stop(trip: SmartGroup, lookup: (Double, Double) -> OfflinePlaces.Place?): Stop {
        val located = trip.photos.filter { it.latitude != null && it.longitude != null }
        val sample = if (located.size <= SAMPLE) located else (0 until SAMPLE).map { located[it * (located.size - 1) / (SAMPLE - 1)] }
        val places = sample.mapNotNull { lookup(it.latitude!!, it.longitude!!) }
        val country = places.groupingBy { it.country }.eachCount().maxByOrNull { it.value }?.key
        val region = places.filter { it.country == country }.groupingBy { it.region }.eachCount().maxByOrNull { it.value }?.key
        return Stop(trip.place, country, region)
    }

    private const val SAMPLE = 15
}
