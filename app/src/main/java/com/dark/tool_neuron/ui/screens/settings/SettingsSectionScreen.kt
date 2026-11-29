package com.dark.tool_neuron.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dark.tool_neuron.ui.components.BodyLabel
import com.dark.tool_neuron.ui.components.CaptionText
import com.dark.tool_neuron.ui.screens.settings.components.SettingsDialogHost
import com.dark.tool_neuron.ui.screens.settings.components.SettingsItemRow
import com.dark.tool_neuron.ui.theme.LocalDimens
import com.dark.tool_neuron.viewmodel.SettingsViewModel

@Composable
fun SettingsSectionScreen(
    innerPadding: PaddingValues,
    sectionId: String,
    viewModel: SettingsViewModel,
    onNavigate: (route: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val dimens = LocalDimens.current
    val section = state.sections.firstOrNull { it.id == sectionId }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.navEvents.collect { route -> onNavigate(route) }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            state.sections.isEmpty() -> Unit
            section == null || section.items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(dimens.screenPadding),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BodyLabel(text = "Nothing to configure here yet.")
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = dimens.screenPadding,
                        end = dimens.screenPadding,
                        top = innerPadding.calculateTopPadding() + dimens.spacingSm,
                        bottom = innerPadding.calculateBottomPadding() + dimens.spacingSm,
                    ),
                    verticalArrangement = Arrangement.spacedBy(dimens.spacingXs),
                ) {
                    if (!section.description.isNullOrBlank()) {
                        item(key = "section-desc") {
                            CaptionText(
                                text = section.description,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = dimens.spacingXs),
                            )
                        }
                    }
                    items(section.items, key = { item -> item.id }) { item ->
                        SettingsItemRow(
                            item = item,
                            onOpenChoice = { choice -> viewModel.requestChoiceDialog(choice) },
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = innerPadding.calculateBottomPadding()),
        )
    }

    SettingsDialogHost(
        dialog = state.dialog,
        onDismiss = viewModel::dismissDialog,
    )
}
