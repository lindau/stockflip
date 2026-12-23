package com.stockflip.ui.watchlist

import com.stockflip.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.stockflip.ui.components.EmptyState
import com.stockflip.ui.components.SectionLabel
import com.stockflip.ui.components.SkeletonRow
import com.stockflip.ui.components.WatchRow
import com.stockflip.ui.stockdetail.AlertAction
import com.stockflip.ui.stockdetail.alertActionFor
import com.stockflip.ui.theme.Space

/**
 * Startsidan: en platt lista utan kort. Utlösta överst, sedan väntande. Tillståndslös —
 * värden och händelser kommer från värden (kopplas mot `MainViewModel` i nästa steg).
 *
 * @param onDelete anropas när en rad svepts bort; värden raderar och visar ångra-snackbar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchlistScreen(
    sections: WatchListSections,
    stockSections: StockListSections = StockListSections(emptyList(), emptyList()),
    view: WatchView = WatchView.WATCHES,
    onViewChange: (WatchView) -> Unit = {},
    isLoading: Boolean,
    isRefreshing: Boolean,
    loadError: String?,
    query: String,
    onQueryChange: (String) -> Unit,
    sort: WatchSort = WatchSort(),
    onSortChange: (WatchSort) -> Unit = {},
    onRefresh: () -> Unit,
    onRowClick: (WatchRowModel) -> Unit,
    onDelete: (WatchRowModel) -> Unit,
    onAddWatch: () -> Unit,
    onAddPair: () -> Unit,
    onAddCombined: () -> Unit,
    lastUpdated: String? = null,
    onRowAction: (WatchRowModel, AlertAction) -> Unit = { _, _ -> },
    onReactivateAll: () -> Unit = {},
    fabLifted: Boolean = false,
    showSwipeHint: Boolean = false,
    onDismissSwipeHint: () -> Unit = {},
    sparklines: Map<String, List<Double>> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = Space.screenH, end = Space.md, top = Space.md).heightIn(min = com.stockflip.ui.components.TabHeaderHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(stringResource(R.string.watchlist_bevakningar), style = MaterialTheme.typography.headlineMedium)
                lastUpdated?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (searchOpen) onQueryChange(""); searchOpen = !searchOpen }) {
                    Icon(
                        if (searchOpen) Icons.Outlined.Close else Icons.Outlined.Search,
                        contentDescription = stringResource(if (searchOpen) R.string.market_rensa_sokning else R.string.watchlist_sok_bland_bevakningar),
                    )
                }
                var sortOpen by remember { mutableStateOf(false) }
                Box {
                    // Standardsorteringen: neutral ikon. Annars accentfärg och pil som visar riktningen.
                    IconButton(onClick = { sortOpen = true }) {
                        if (sort.isDefault) {
                            Icon(Icons.Outlined.SwapVert, contentDescription = stringResource(R.string.watchlist_sortera))
                        } else {
                            Icon(
                                if (sort.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                                contentDescription = stringResource(
                                    R.string.watchlist_sortera_nu,
                                    stringResource(sort.key.labelRes()),
                                    stringResource(sort.key.directionLabelRes(sort.descending)),
                                ),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                        WatchSortKey.entries.forEach { key ->
                            val selected = key == sort.key
                            DropdownMenuItem(
                                text = { Text(stringResource(key.labelRes())) },
                                trailingIcon = if (selected) {
                                    {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                                            Text(
                                                stringResource(key.directionLabelRes(sort.descending)),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            Icon(
                                                if (sort.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                } else null,
                                // Tryck på vald sortering vänder riktningen; en annan väljs med sin standardriktning.
                                onClick = { sortOpen = false; onSortChange(sort.tapped(key)) },
                            )
                        }
                    }
                }
            }
        }
        ViewSwitcher(view, onViewChange)
        if (searchOpen || query.isNotEmpty()) SearchField(query, onQueryChange)
        val listEmpty = if (view == WatchView.WATCHES) sections.isEmpty else stockSections.isEmpty

        PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            when {
                isLoading && listEmpty -> Column { repeat(6) { SkeletonRow() } }
                listEmpty && loadError != null ->
                    EmptyState(loadError, actionLabel = stringResource(R.string.watchlist_forsok_igen), onAction = onRefresh)
                listEmpty && query.isNotBlank() -> EmptyState(stringResource(R.string.watchlist_inga_traffar, query.trim()))
                listEmpty -> EmptyState(stringResource(R.string.watchlist_inga_bevakningar_an), actionLabel = stringResource(R.string.watchlist_ny_bevakning), onAction = onAddWatch)
                view == WatchView.STOCKS -> StockList(stockSections, sparklines, onRowClick)
                else -> WatchList(sections, sparklines, onRowClick, onDelete, onRowAction, onReactivateAll, showSwipeHint, onDismissSwipeHint)
            }
        }
    }
    Box(Modifier.align(Alignment.BottomEnd).padding(start = Space.screenH, end = Space.screenH, top = Space.screenH, bottom = if (fabLifted) 88.dp else Space.screenH)) {
        var menuOpen by remember { mutableStateOf(false) }
        androidx.compose.material3.FloatingActionButton(onClick = { menuOpen = true }) {
            Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.watchlist_ny_bevakning))
        }
        com.stockflip.ui.createwatch.AddWatchMenu(
            expanded = menuOpen,
            onDismiss = { menuOpen = false },
            singleLabel = stringResource(R.string.watchlist_aktie_sok_i_marknad),
            onSingle = onAddWatch,
            onPair = onAddPair,
            onCombined = onAddCombined,
        )
    }
    }
}

private fun WatchSortKey.labelRes(): Int = when (this) {
    WatchSortKey.CREATED -> R.string.watchlist_sort_skapad
    WatchSortKey.NAME -> R.string.watchlist_sort_namn
    WatchSortKey.CHANGE -> R.string.watchlist_sort_dagsutveckling
    WatchSortKey.PROXIMITY -> R.string.watchlist_sort_narmast
}

private fun WatchSortKey.directionLabelRes(descending: Boolean): Int = when (this) {
    WatchSortKey.CREATED -> if (descending) R.string.watchlist_sort_nyast_forst else R.string.watchlist_sort_aldst_forst
    WatchSortKey.NAME -> if (descending) R.string.watchlist_sort_o_a else R.string.watchlist_sort_a_o
    WatchSortKey.CHANGE -> if (descending) R.string.watchlist_sort_storst_uppgang else R.string.watchlist_sort_storst_nedgang
    WatchSortKey.PROXIMITY -> if (descending) R.string.watchlist_sort_langst_bort_forst else R.string.watchlist_sort_narmast_forst
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewSwitcher(view: WatchView, onViewChange: (WatchView) -> Unit) {
    val options = listOf(WatchView.WATCHES to R.string.watchlist_vy_bevakningar, WatchView.STOCKS to R.string.watchlist_vy_per_aktie)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = Space.screenH, vertical = Space.sm)) {
        options.forEachIndexed { index, (option, label) ->
            SegmentedButton(
                selected = view == option,
                onClick = { onViewChange(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(stringResource(label)) }
        }
    }
}

/** Aktievyn: en rad per aktie (tryck öppnar aktiedetaljen), sedan aktiepar (öppnar pardetaljen). */
@Composable
private fun StockList(
    sections: StockListSections,
    sparklines: Map<String, List<Double>>,
    onRowClick: (WatchRowModel) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        if (sections.stocks.isNotEmpty()) {
            item(key = "h-stocks") { SectionLabel(stringResource(R.string.watchlist_vy_aktier), count = sections.stocks.size) }
            items(sections.stocks, key = { "s-${it.symbol}" }) { row -> StockRow(row, row != sections.stocks.first(), sparklines[row.symbol], onRowClick) }
        }
        if (sections.pairs.isNotEmpty()) {
            item(key = "h-pairs") { SectionLabel(stringResource(R.string.watchlist_aktiepar), count = sections.pairs.size) }
            items(sections.pairs, key = { "p-${it.id}" }) { row -> StockRow(row, row != sections.pairs.first(), null, onRowClick) }
        }
        item(key = "end") { Box(Modifier.height(88.dp)) } // luft under FAB:en
    }
}

@Composable
private fun StockRow(row: WatchRowModel, showDivider: Boolean, sparkline: List<Double>?, onRowClick: (WatchRowModel) -> Unit) {
    WatchRow(
        title = row.title,
        subtitle = row.subtitle,
        price = row.price,
        priceValue = row.priceValue,
        change = row.change,
        changePositive = row.changePositive,
        triggered = row.triggered,
        onClick = { onRowClick(row) },
        showDivider = showDivider,
        sparkline = SparklineStore.withLivePrice(sparkline, row.priceValue),
        staleLabel = row.staleLabel,
        hasNote = row.hasNote,
        hasPodcast = row.hasPodcast,
        logoSymbol = row.symbol,
    )
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.watchlist_sok_bland_bevakningar)) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.market_rensa_sokning))
                }
            }
        },
        shape = MaterialTheme.shapes.small,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.screenH, vertical = Space.sm)
            .focusRequester(focus),
    )
}

@Composable
private fun WatchList(
    sections: WatchListSections,
    sparklines: Map<String, List<Double>>,
    onRowClick: (WatchRowModel) -> Unit,
    onDelete: (WatchRowModel) -> Unit,
    onRowAction: (WatchRowModel, AlertAction) -> Unit,
    onReactivateAll: () -> Unit,
    showSwipeHint: Boolean,
    onDismissSwipeHint: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        if (showSwipeHint) {
            item(key = "swipe-hint") {
                Row(
                    Modifier.fillMaxWidth().padding(start = Space.screenH, end = Space.sm, top = Space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.watchlist_sveptips),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissSwipeHint) { Text(stringResource(R.string.watchlist_sveptips_ok)) }
                }
            }
        }
        if (sections.triggered.isNotEmpty()) {
            item(key = "h-triggered") {
                Box(Modifier.fillMaxWidth()) {
                    SectionLabel(stringResource(R.string.watchlist_utlosta), count = sections.triggered.size)
                    if (sections.triggered.any { it.reactivatable }) {
                        TextButton(
                            onClick = onReactivateAll,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(end = Space.sm),
                        ) { Text(stringResource(R.string.watchlist_aterstall_alla)) }
                    }
                }
            }
            items(sections.triggered, key = { it.id }) { row ->
                SwipeableRow(row, showDivider = row != sections.triggered.first(), sparklines[row.symbol], onRowClick, onDelete, onRowAction)
            }
        }
        if (sections.waiting.isNotEmpty()) {
            item(key = "h-waiting") { SectionLabel(stringResource(R.string.watchlist_vantar), count = sections.waiting.size) }
            items(sections.waiting, key = { it.id }) { row ->
                SwipeableRow(row, showDivider = row != sections.waiting.first(), sparklines[row.symbol], onRowClick, onDelete, onRowAction)
            }
        }
        item(key = "end") { Box(Modifier.height(88.dp)) } // luft under FAB:en
    }
}

/**
 * Svep åt höger = pausa/aktivera/återaktivera (beroende på radens läge, se [alertActionFor]); svep åt vänster = ta bort.
 * Åtgärden vid höger-svep lämnar raden kvar (den snäpper tillbaka), så listan ändras bara av det som händer i datat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableRow(
    row: WatchRowModel,
    showDivider: Boolean,
    sparkline: List<Double>?,
    onRowClick: (WatchRowModel) -> Unit,
    onDelete: (WatchRowModel) -> Unit,
    onRowAction: (WatchRowModel, AlertAction) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val deleteLabel = stringResource(R.string.watchlist_ta_bort)
    val action = alertActionFor(triggered = row.triggered, isActive = !row.paused)
    val actionLabel = stringResource(action.labelRes)
    // confirmValueChange sparas av rememberSwipeToDismissBoxState vid första komponeringen; utan dessa läser den
    // gamla värden (t.ex. "Pausa" trots att raden redan är pausad).
    val currentRow by rememberUpdatedState(row)
    val currentAction by rememberUpdatedState(action)
    val currentOnDelete by rememberUpdatedState(onDelete)
    val currentOnRowAction by rememberUpdatedState(onRowAction)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.EndToStart -> {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    currentOnDelete(currentRow)
                    true
                }
                SwipeToDismissBoxValue.StartToEnd -> {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    currentOnRowAction(currentRow, currentAction)
                    false
                }
                else -> false
            }
        },
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = true,
        backgroundContent = {
            val toRight = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier.fillMaxSize()
                    .background(if (toRight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = Space.screenH),
                contentAlignment = if (toRight) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (toRight) {
                    Text(actionLabel, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                } else {
                    Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.watchlist_ta_bort), tint = MaterialTheme.colorScheme.error)
                }
            }
        },
    ) {
        Box(
            Modifier.background(MaterialTheme.colorScheme.background).semantics {
                // Svepgesterna har inget tillgängligt alternativ annars.
                customActions = listOf(
                    CustomAccessibilityAction(actionLabel) { onRowAction(row, action); true },
                    CustomAccessibilityAction(deleteLabel) { onDelete(row); true },
                )
            },
        ) {
            WatchRow(
                title = row.title,
                subtitle = row.condition,
                statusSuffix = row.statusSuffix,
                price = row.price,
                priceValue = row.priceValue,
                change = row.change,
                changePositive = row.changePositive,
                triggered = row.triggered,
                onClick = { onRowClick(row) },
                showDivider = showDivider,
                sparkline = SparklineStore.withLivePrice(sparkline, row.priceValue),
                staleLabel = row.staleLabel,
                hasNote = row.hasNote,
                hasPodcast = row.hasPodcast,
                logoSymbol = row.symbol,
                proximity = row.proximity,
            )
        }
    }
}
