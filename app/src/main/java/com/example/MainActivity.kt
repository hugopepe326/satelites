package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.OrbitalMainScreen
import com.example.ui.OrbitalViewModel
import com.example.ui.theme.OrbitalTrackerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            OrbitalTrackerTheme {
                OrbitalTrackerApp()
            }
        }
    }
}

@Composable
fun OrbitalTrackerApp(
    viewModel: OrbitalViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    BackHandler(enabled = uiState.isDetailOpen || uiState.selectedSatellite != null) {
        if (uiState.isDetailOpen) {
            viewModel.closeDetailSheet()
        } else {
            viewModel.clearSelectionAndResetView()
        }
    }

    OrbitalMainScreen(
        uiState = uiState,
        onToggleAgency = viewModel::toggleAgency,
        onToggleInstitutional = viewModel::setInstitutionalOnly,
        onSearchQueryChange = viewModel::updateSearchQuery,
        onSelectSearchResult = viewModel::selectSatelliteByRecord,
        onSatelliteTapped = viewModel::selectLiveSatellite,
        onToggleFollowOrGlobal = viewModel::toggleFollowOrGlobalView,
        onRefreshCatalog = { viewModel.loadCatalog(forceRefresh = true) },
        onCloseDetail = viewModel::closeDetailSheet,
        onReopenDetail = {
            uiState.selectedSatellite?.let { viewModel.selectLiveSatellite(it) }
        },
        onRetryLoad = { viewModel.loadCatalog(forceRefresh = true) },
    )
}
