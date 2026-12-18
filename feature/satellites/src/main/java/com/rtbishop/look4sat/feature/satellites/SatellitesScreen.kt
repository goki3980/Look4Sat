/*
 * Look4Sat. Amateur radio satellite tracker and pass predictor.
 * Copyright (C) 2019-2026 Arty Bishop and contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.rtbishop.look4sat.feature.satellites

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rtbishop.look4sat.core.domain.model.SatItem
import com.rtbishop.look4sat.core.domain.repository.IContainerProvider
import com.rtbishop.look4sat.core.presentation.CardLoadingIndicator
import com.rtbishop.look4sat.core.presentation.EmptyListCard
import com.rtbishop.look4sat.core.presentation.IconCard
import com.rtbishop.look4sat.core.presentation.InfoDialog
import com.rtbishop.look4sat.core.presentation.LocalSpacing
import com.rtbishop.look4sat.core.presentation.MainTheme
import com.rtbishop.look4sat.core.presentation.PrimaryIconCard
import com.rtbishop.look4sat.core.presentation.R
import com.rtbishop.look4sat.core.presentation.SearchBar
import com.rtbishop.look4sat.core.presentation.TopBar
import com.rtbishop.look4sat.core.presentation.infiniteMarquee
import com.rtbishop.look4sat.core.presentation.isVerticalLayout
import com.rtbishop.look4sat.core.presentation.layoutPadding

@Composable
fun SatellitesDestination(navigateUp: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as IContainerProvider).getMainContainer()
    val viewModel: SatellitesViewModel = viewModel(factory = SatellitesViewModel.factory(container))
    val uiState = viewModel.uiState.collectAsStateWithLifecycle().value
    SatellitesScreen(uiState, viewModel::onAction, navigateUp)
}

@Composable
private fun SatellitesScreen(
    uiState: SatellitesState,
    onAction: (SatellitesAction) -> Unit,
    navigateUp: () -> Unit
) {
    if (uiState.isDialogShown) {
        MultiModesDialog(
            allModes = uiState.modesList,
            modes = uiState.currentModes,
            cancel = { onAction(SatellitesAction.ToggleModesDialog) },
            accept = { onAction(SatellitesAction.SelectModes(it)) }
        )
    }
    if (uiState.shouldSeeWarning) {
        val dismiss = { onAction(SatellitesAction.DismissWarning) }
        InfoDialog(
            title = stringResource(R.string.sat_warning_title),
            onDismiss = dismiss,
            onAccept = dismiss
        ) {
            Text(
                text = stringResource(R.string.sat_warning_message),
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = LocalSpacing.current.large)
            )
            Spacer(modifier = Modifier.height(0.dp))
        }
    }

    val saveAndNavigateUp = {
        onAction(SatellitesAction.SaveSelection)
        navigateUp()
    }
    val primCardCd = stringResource(R.string.btn_accept)
    val clearAllCd = stringResource(R.string.sat_clear_all)
    val selectAllCd = stringResource(R.string.sat_select_all)

    Column(modifier = Modifier.layoutPadding(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (isVerticalLayout()) {
            TopBar {
                ModeCard(
                    modes = uiState.currentModes,
                    onClick = { onAction(SatellitesAction.ToggleModesDialog) },
                    modifier = Modifier.weight(1f)
                )
                PrimaryIconCard(
                    onClick = saveAndNavigateUp,
                    resId = R.drawable.ic_done,
                    modifier = Modifier.semantics { contentDescription = primCardCd }
                )
            }
            TopBar {
                SearchBar(
                    onQueryChange = { onAction(SatellitesAction.SearchFor(it)) },
                    modifier = Modifier.weight(1f)
                )
                IconCard(
                    action = { onAction(SatellitesAction.UnselectAll) },
                    resId = R.drawable.ic_check_off,
                    modifier = Modifier.semantics { contentDescription = clearAllCd }
                )
                IconCard(
                    action = { onAction(SatellitesAction.SelectAll) },
                    resId = R.drawable.ic_check_on,
                    modifier = Modifier.semantics { contentDescription = selectAllCd }
                )
            }
        } else {
            TopBar {
                PrimaryIconCard(
                    onClick = saveAndNavigateUp,
                    resId = R.drawable.ic_done,
                    modifier = Modifier.semantics { contentDescription = primCardCd }
                )
                ModeCard(
                    modes = uiState.currentModes,
                    onClick = { onAction(SatellitesAction.ToggleModesDialog) },
                    modifier = Modifier.weight(1f)
                )
                SearchBar(
                    onQueryChange = { onAction(SatellitesAction.SearchFor(it)) },
                    modifier = Modifier.weight(1f)
                )
                IconCard(
                    action = { onAction(SatellitesAction.UnselectAll) },
                    resId = R.drawable.ic_check_off,
                    modifier = Modifier.semantics { contentDescription = clearAllCd }
                )
                IconCard(
                    action = { onAction(SatellitesAction.SelectAll) },
                    resId = R.drawable.ic_check_on,
                    modifier = Modifier.semantics { contentDescription = selectAllCd }
                )
            }
        }
        ElevatedCard(modifier = Modifier.fillMaxSize()) {
            val emptyMessage = stringResource(R.string.sat_empty_list_message)
            when {
                uiState.isLoading -> CardLoadingIndicator()
                uiState.itemsList.isEmpty() -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = emptyMessage,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(24.dp)
                    )
                }
                else -> SatellitesCard(uiState.itemsList) { id, isTicked ->
                    onAction(SatellitesAction.SelectSingle(id, isTicked))
                }
            }
        }
    }
}

@Composable
private fun ModeCard(modes: List<String>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val modesText = if (modes.isEmpty()) "All" else modes.joinToString(", ")
    ElevatedCard(modifier = modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .height(48.dp)
                .clickable { onClick() }) {
            Spacer(Modifier)
            Icon(
                painter = painterResource(id = R.drawable.ic_radios),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.sat_type_hint, modesText),
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 6.dp)
                    .infiniteMarquee()
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SatellitePreview() {
    val satItem = SatItem(44444, "Ultra Super Mega long satellite name", true)
    MainTheme { Satellite(item = satItem, onSelected = { _, _ -> }) }
}

@Composable
private fun Satellite(
    item: SatItem,
    onSelected: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val passSatId = stringResource(id = R.string.pass_satId, item.catnum)
    Column(modifier = modifier.clickable { onSelected(item.catnum, item.isSelected) }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .then(
                    if (item.isSelected) {
                        Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                    } else {
                        Modifier
                    }
                )
                .padding(start = 14.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)
        ) {
            Text(text = "$passSatId - ", color = MaterialTheme.colorScheme.primary)
            Text(
                text = item.name,
                modifier = Modifier.weight(1f),
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface
            )
            Checkbox(
                checked = item.isSelected,
                onCheckedChange = null,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.background)
    }
}

@Preview(showBackground = true)
@Composable
private fun SatellitesPreview() {
    val entries = listOf(
        SatItem(8888, "Meteor", false),
        SatItem(44444, "ISS", true),
        SatItem(88888, "Starlink", false)
    )
    MainTheme { SatellitesCard(entries) { _, _ -> } }
}

@Composable
private fun SatellitesCard(items: List<SatItem>, onSelected: (Int, Boolean) -> Unit) {
    var onlySelected by rememberSaveable { mutableStateOf(false) }
    // One list in a fixed (alphabetical) order: ticking a satellite only marks it and
    // does not move it, so the list stays where it is
    val sortedItems = remember(items) { items.sortedWith(compareBy({ it.name.lowercase() }, { it.catnum })) }
    val selectedCount = remember(items) { items.count { it.isSelected } }
    val shownItems = if (onlySelected) sortedItems.filter { it.isSelected } else sortedItems

    LazyVerticalGrid(columns = GridCells.Adaptive(320.dp)) {
        stickyHeader(key = "sat_summary_header") {
            SummaryHeader(
                selectedText = stringResource(R.string.sat_group_selected_count, selectedCount),
                availableText = stringResource(R.string.sat_group_available_count, items.size - selectedCount),
                onlySelected = onlySelected,
                onToggleOnlySelected = { onlySelected = !onlySelected }
            )
        }
        if (shownItems.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = "Нет отмеченных КА",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().padding(24.dp)
                )
            }
        }
        items(items = shownItems, key = { item -> item.catnum }) { entry ->
            Satellite(entry, onSelected, Modifier.animateItem())
        }
    }
}

@Composable
private fun SummaryHeader(
    selectedText: String,
    availableText: String,
    onlySelected: Boolean,
    onToggleOnlySelected: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = selectedText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = availableText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FilterChip(
            selected = onlySelected,
            onClick = onToggleOnlySelected,
            label = { Text("Только отмеченные") }
        )
    }
}
