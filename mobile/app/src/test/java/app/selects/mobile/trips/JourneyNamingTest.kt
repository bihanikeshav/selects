package app.selects.mobile.trips

import app.selects.mobile.trips.JourneyNaming.Stop
import org.junit.Assert.assertEquals
import org.junit.Test

class JourneyNamingTest {
    private val india = setOf("IN")

    private fun city(name: String, state: String) = Stop(name, "IN", state)

    @Test
    fun citiesInOneStateTakeItsName() {
        assertEquals("Kerala", JourneyNaming.title(listOf(city("Kochi", "Kerala"), city("Munnar", "Kerala"), city("Alappuzha", "Kerala")), india))
    }

    @Test
    fun theNortheastIsNamedEvenWithAStopInDarjeeling() {
        val stops =
            listOf(
                city("Darjiling", "West Bengal"), city("Gangtok", "Sikkim"), city("Guwahati", "Assam"), city("Ziro", "Arunachal Pradesh"),
                city("Kohima", "Nagaland"), city("Imphal", "Manipur"), city("Agartala", "Tripura"), city("Aizawl", "Mizoram"),
            )
        assertEquals("Northeast", JourneyNaming.title(stops, india))
    }

    @Test
    fun twoCitiesAcrossStatesAreBothNamed() {
        assertEquals("Varanasi & Bodh Gaya", JourneyNaming.title(listOf(city("Varanasi", "Uttar Pradesh"), city("Bodh Gaya", "Bihar")), india))
    }

    @Test
    fun manyCitiesWithNoCommonPartAreFirstToLast() {
        val stops = listOf(city("Pune", "Maharashtra"), city("Kolhapur", "Maharashtra"), city("Hampi", "Karnataka"), city("Kamalapuram", "Andhra Pradesh"))
        assertEquals("Pune to Kamalapuram", JourneyNaming.title(stops, india))
    }

    @Test
    fun countriesInEuropeAreEurope() {
        assertEquals("Europe", JourneyNaming.title(listOf(Stop("France", "FR", null), Stop("Italy", "IT", null), Stop("Spain", "ES", null)), india))
    }

    @Test
    fun countriesAcrossRegionsAreNamedTogether() {
        assertEquals("Thailand & Japan", JourneyNaming.title(listOf(Stop("Thailand", "TH", null), Stop("Japan", "JP", null)), india))
        assertEquals("Middle East", JourneyNaming.title(listOf(Stop("Egypt", "EG", null), Stop("Jordan", "JO", null)), india))
    }

    @Test
    fun aDriveAtHomeIntoOneCountryNamesItsEnds() {
        assertEquals("Varanasi to Nepal", JourneyNaming.title(listOf(city("Varanasi", "Uttar Pradesh"), city("Bodh Gaya", "Bihar"), Stop("Nepal", "NP", null)), india))
    }
}
