package com.stockflip.ui.components.cards

import com.stockflip.LiveWatchData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Text för indikatorn om att senaste prisuppdateringen misslyckades, eller null om den lyckades.
 * Om tidigare värden finns anges när de hämtades, så att användaren ser hur gamla de är.
 */
internal fun updateFailedLabel(
    live: LiveWatchData,
    formatTime: (Long) -> String = { SimpleDateFormat("HH:mm", Locale("sv", "SE")).format(Date(it)) },
): String? {
    if (!live.updateFailed) return null
    return if (live.lastUpdatedAt > 0L) {
        "Kunde inte uppdateras · visar värden från ${formatTime(live.lastUpdatedAt)}"
    } else {
        "Kunde inte uppdateras"
    }
}
