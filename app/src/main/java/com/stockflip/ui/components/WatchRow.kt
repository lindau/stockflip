package com.stockflip.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.ui.res.stringResource
import com.stockflip.R
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stockflip.ui.theme.LocalPriceDown
import com.stockflip.ui.theme.LocalPriceUp
import com.stockflip.ui.theme.NumericSecondaryStyle
import com.stockflip.ui.theme.NumericStyle
import com.stockflip.ui.theme.Space

/**
 * Platt listrad: namn + andrarad till vänster, valfri sparkline, kurs + dagsförändring till höger.
 * Utlöst bevakning markeras med en liten accentprick före namnet — inga badges.
 *
 * @param priceValue råvärdet bakom [price]; används för den tonade blinkningen vid uppdatering.
 * @param changePositive `null` = neutral färg (t.ex. 0,0 %); annars grön/röd. Tecknet finns alltid i [change].
 */
@Composable
fun WatchRow(
    title: String,
    subtitle: String,
    price: String,
    priceValue: Double,
    change: String?,
    changePositive: Boolean?,
    triggered: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sparkline: List<Double>? = null,
    showDivider: Boolean = true,
    staleLabel: String? = null,
    hasNote: Boolean = false,
    hasPodcast: Boolean = false,
    statusSuffix: String? = null,
    logoSymbol: String? = null,
    proximity: Double? = null,
) {
    val triggeredLabel = stringResource(R.string.watchlist_utlost)
    Column(modifier.fillMaxWidth()) {
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = Space.screenH),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (triggered) Modifier.background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)) else Modifier)
                .heightIn(min = Space.touch)
                .clickable(onClick = onClick)
                .padding(horizontal = Space.screenH, vertical = Space.md)
                .semantics(mergeDescendants = true) {
                    if (triggered) stateDescription = triggeredLabel
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.md),
        ) {
            if (logoSymbol != null) CompanyLogoAvatar(symbol = logoSymbol, size = 36.dp)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (triggered) {
                        Box(
                            Modifier
                                .padding(end = Space.sm)
                                .size(7.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // Små, dämpade markeringar: anteckning och poddomnämnande (som på gamla aktiekortet).
                    if (hasNote) {
                        Icon(
                            Icons.AutoMirrored.Outlined.Notes,
                            contentDescription = stringResource(R.string.watchrow_har_anteckning),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 6.dp).size(14.dp),
                        )
                    }
                    if (hasPodcast) {
                        Icon(
                            Icons.Outlined.Mic,
                            contentDescription = stringResource(R.string.watchrow_omnamnd_i_poddavsnitt),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 6.dp).size(14.dp),
                        )
                    }
                }
                if (statusSuffix != null) {
                    // Villkoret får kortas med ellips, men "utlöst 09:14" / "pausad" ska alltid synas.
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = " · $statusSuffix",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                // Närhet till utlösning på alla väntande bevakningar; accentfärg inom 2 %.
                if (!triggered && proximity != null) {
                    Text(
                        text = stringResource(R.string.watchrow_kvar, String.format(java.util.Locale("sv", "SE"), "%.1f", proximity * 100)),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (proximity <= 0.02) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (1.0 - proximity).coerceIn(0.0, 1.0).toFloat() },
                        modifier = Modifier.padding(top = 3.dp).fillMaxWidth().heightIn(max = 2.dp),
                        color = if (proximity <= 0.02) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                }
                if (staleLabel != null) {
                    // Dämpad, inte röd: rött är reserverat för kursfall (se Color.kt).
                    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 1.dp, end = 4.dp).size(12.dp),
                        )
                        Text(
                            text = staleLabel,
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (sparkline != null) Sparkline(sparkline)
            Column(Modifier.widthIn(min = 76.dp), horizontalAlignment = Alignment.End) {
                PriceText(
                    text = price,
                    value = priceValue,
                    style = NumericStyle,
                    textAlign = TextAlign.End,
                )
                if (change != null) {
                    Text(
                        text = change,
                        style = NumericSecondaryStyle,
                        color = when (changePositive) {
                            true -> LocalPriceUp.current
                            false -> LocalPriceDown.current
                            null -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
        }
    }
}
