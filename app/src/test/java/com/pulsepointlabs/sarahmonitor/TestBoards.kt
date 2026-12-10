package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.CardSlot
import com.pulsepointlabs.sarahmonitor.ui.CardType

/** A fixed 24-column board for the arranging tests (the 0.57 Response default), so changing a default can't change them. */
object TestBoards {
    val response: List<CardSlot> = listOf(
        CardSlot(CardType.Phase, 0, 0, 6, 4),
        CardSlot(CardType.NearClimax, 6, 0, 6, 4),
        CardSlot(CardType.Pelvic, 12, 0, 6, 8),
        CardSlot(CardType.QuickMarks, 18, 0, 6, 4),
        CardSlot(CardType.Matrix, 0, 4, 6, 4),
        CardSlot(CardType.Hrv, 6, 4, 6, 4),
        CardSlot(CardType.Recovery, 18, 4, 3, 4),
        CardSlot(CardType.Respiration, 21, 4, 3, 4),
        CardSlot(CardType.ResponseTimeline, 0, 8, 12, 4),
        CardSlot(CardType.Emg, 12, 8, 6, 4),
        CardSlot(CardType.Load, 18, 8, 6, 4),
        CardSlot(CardType.Cardiac, 0, 12, 12, 4),
        CardSlot(CardType.HeartRate, 12, 12, 12, 4),
        CardSlot(CardType.Ecg, 0, 16, 12, 4, visible = false),
        CardSlot(CardType.BloodPressure, 12, 16, 6, 4, visible = false),
        CardSlot(CardType.PelvicTrend, 0, 20, 12, 4, visible = false),
        CardSlot(CardType.HrTrend, 12, 20, 12, 4, visible = false),
        CardSlot(CardType.Howl, 0, 24, 8, 6, visible = false)
    )
}
