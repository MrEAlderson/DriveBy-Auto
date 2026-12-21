package de.marcely.testauto.projection

import androidx.car.app.model.CarText
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarAppNavigationTest {

    @Test
    fun tripState_extractsGuidanceFields() {
        val arrival = DateTimeWithZone.create(1_700_000_000_000L, 0, "UTC")
        val maneuver = Maneuver.Builder(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE)
            .setRoundaboutExitAngle(90)
            .setRoundaboutExitNumber(1)
            .build()
        val trip = Trip.Builder()
            .setCurrentRoad("B75")
            .addStep(
                Step.Builder("Take the 1st exit onto Bahnhofstraße").setManeuver(maneuver).setRoad("Bahnhofstraße").build(),
                TravelEstimate.Builder(Distance.create(250.0, Distance.UNIT_METERS), arrival)
                    .setRemainingTimeSeconds(20)
                    .build(),
            )
            .addDestination(
                Destination.Builder().setName("Stop 1").build(),
                TravelEstimate.Builder(Distance.create(1.5, Distance.UNIT_KILOMETERS_P1), arrival)
                    .setRemainingTimeSeconds(120)
                    .build(),
            )
            .addDestination(
                Destination.Builder().setName("Berlin").build(),
                TravelEstimate.Builder(Distance.create(12.4, Distance.UNIT_KILOMETERS_P1), arrival)
                    .setRemainingTimeSeconds(720)
                    .build(),
            )
            .build()

        val state = carAppTripState(true, trip)
        assertEquals(true, state["active"])
        assertEquals("B75", state["currentRoad"])
        assertEquals(13, state["turnEvent"])
        assertEquals(2, state["turnSide"])
        assertEquals(90, state["turnAngle"])
        assertEquals(1, state["turnNumber"])
        assertEquals("Bahnhofstraße", state["road"])
        assertEquals(250, state["meters"])
        assertEquals(Distance.UNIT_METERS, state["distanceUnit"])
        assertEquals(2, state["stopsLeft"])
        assertNull(state["waypoint"])
        assertEquals(false, state["roundaboutClockwise"])
        assertEquals(12400, state["metersLeft"])
        assertEquals(720L, state["secondsLeft"])
        assertEquals("Berlin", state["destination"])
    }

    @Test
    fun tripState_handlesLoadingReroutingAndUnits() {
        val loadingTrip = Trip.Builder().setLoading(true).build()
        val calcState = carAppTripState(true, loadingTrip)
        assertEquals(true, calcState["active"])
        assertEquals(true, calcState["calculating"])
        assertNull(calcState["turnEvent"])

        val step = Step.Builder("Continue straight").setManeuver(Maneuver.Builder(Maneuver.TYPE_STRAIGHT).build()).build()
        val arrival = DateTimeWithZone.create(0, 0, "UTC")
        val activeTrip = Trip.Builder()
            .addStep(step, TravelEstimate.Builder(Distance.create(100.0, Distance.UNIT_METERS), arrival).build())
            .build()
        val activeState = carAppTripState(true, activeTrip)
        assertEquals(true, activeState["active"])
        assertEquals(14, activeState["turnEvent"])

        assertEquals(1609, distanceToMeters(Distance.create(1.0, Distance.UNIT_MILES)))
        assertEquals(305, distanceToMeters(Distance.create(1000.0, Distance.UNIT_FEET)))
        assertEquals(91, distanceToMeters(Distance.create(100.0, Distance.UNIT_YARDS)))
        assertEquals(10 to 1, carAppManeuver(Maneuver.TYPE_MERGE_LEFT))
        assertEquals(10 to 2, carAppManeuver(Maneuver.TYPE_MERGE_RIGHT))
        assertEquals(19 to 2, carAppManeuver(Maneuver.TYPE_DESTINATION_RIGHT))
    }
}
