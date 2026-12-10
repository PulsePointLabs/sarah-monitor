package com.pulsepointlabs.sarahmonitor

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Constraints
import com.pulsepointlabs.sarahmonitor.ui.ColumnFlow
import com.pulsepointlabs.sarahmonitor.ui.EvenGrid
import com.pulsepointlabs.sarahmonitor.ui.FitColumn
import com.pulsepointlabs.sarahmonitor.ui.Masonry
import com.pulsepointlabs.sarahmonitor.ui.boundedWidth
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 0.58.1: a chip grid inside a pop-up menu was offered unlimited width, made a chip 715 million pixels wide and
 * crashed the app. Every custom grid is measured here the way a pop-up measures it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class UnboundedWidthTest {
    @Test fun widthFallsBackWhenUnlimited() {
        assertEquals(500, Constraints(maxWidth = 500).boundedWidth(300))
        assertEquals(300, Constraints().boundedWidth(300))
        assertEquals(4_000, Constraints().boundedWidth(Int.MAX_VALUE / 3))
    }

    @Test fun gridsInsideAPopUpDontCrash() {
        val a = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        a.setContent {
            // What a DropdownMenu does: natural (intrinsic) width around a scrolling column.
            Column(Modifier.width(IntrinsicSize.Max).verticalScroll(rememberScrollState())) {
                EvenGrid(Modifier.fillMaxWidth()) { listOf("Off", "Quiet", "Normal", "Loud").forEach { Text(it) } }
                ColumnFlow(2, Modifier.fillMaxWidth()) { repeat(6) { Text("Setting $it") } }
                Masonry(2, Modifier.fillMaxWidth()) { repeat(4) { Text("Card $it") } }
                FitColumn(Modifier.fillMaxWidth()) { fixed { Text("Top") } }
            }
        }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val v = a.window.decorView
        v.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(2400, android.view.View.MeasureSpec.EXACTLY)
        )
        v.layout(0, 0, 1080, 2400)
    }
}
