package com.enderthor.kremote.extension

import io.hammerhead.karooext.models.RideState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RidingUpdateTest {
    @Test fun `restart mid ride is seen as riding`() {
        assertEquals(true, ridingUpdate(RideState.Recording, wasActive = false))
        assertEquals(true, ridingUpdate(RideState.Paused(auto = false), wasActive = false))
    }

    @Test fun `ride end stops riding`() = assertEquals(false, ridingUpdate(RideState.Idle, wasActive = true))

    @Test fun `idle before recording leaves the broadcast in charge`() =
        assertNull(ridingUpdate(RideState.Idle, wasActive = false))
}
