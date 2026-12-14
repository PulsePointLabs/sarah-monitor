package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.SarahPhotos
import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit finding 8: mirrored EXIF orientations (2, 4, 5, 7) were imported unmirrored, so left and right swapped. */
class ExifTurnTest {
    @Test fun everyOrientationIsHandled() {
        assertEquals(0f to false, SarahPhotos.exifTurn(1))
        assertEquals(0f to true, SarahPhotos.exifTurn(2))
        assertEquals(180f to false, SarahPhotos.exifTurn(3))
        assertEquals(180f to true, SarahPhotos.exifTurn(4))
        assertEquals(90f to true, SarahPhotos.exifTurn(5))
        assertEquals(90f to false, SarahPhotos.exifTurn(6))
        assertEquals(270f to true, SarahPhotos.exifTurn(7))
        assertEquals(270f to false, SarahPhotos.exifTurn(8))
    }
}
