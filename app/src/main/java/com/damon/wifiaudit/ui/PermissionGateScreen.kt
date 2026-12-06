package com.damon.wifiaudit.ui

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.damon.wifiaudit.util.PermissionRequirements

private const val PREFS_NAME = "permission_prefs"
private const val KEY_BACKGROUND_PROMPT_DISMISSED = "background_prompt_dismissed"

@Composable
fun PermissionGateScreen(
    onAllGranted: @Composable () -> Unit
) {
    val viewModel: PermissionViewModel = viewModel()
    val allGranted by viewModel.allGranted.collectAsState()
    val backgroundGranted by viewModel.backgroundLocationGranted.collectAsState()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var backgroundPromptDismissed by remember {
        mutableStateOf(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_BACKGROUND_PROMPT_DISMISSED, false)
        )
    }

    val multiPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshStatus()
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshStatus()
    }

    // On Android 11+ the background-location prompt hands off to the app's
    // settings page, so re-check whenever the activity comes back to the front.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshStatus()
    }

    if (allGranted) {
        val needsBackground =
            !backgroundGranted && PermissionRequirements.backgroundLocationPermission() != null
        if (needsBackground && !backgroundPromptDismissed) {
            // Optional step: wardriving can keep logging with the screen off, but
            // the app is fully usable without it, so this screen can be skipped.
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("Background scanning", style = MaterialTheme.typography.headlineSmall)
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "Keep logging Wi-Fi and BLE while the screen is off or the app is " +
                        "in the background. This is only needed for wardriving — the app " +
                        "works without it.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(24.dp))
                Button(onClick = {
                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }) {
                    Text("Allow background scanning")
                }
                TextButton(onClick = {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(KEY_BACKGROUND_PROMPT_DISMISSED, true)
                        .apply()
                    backgroundPromptDismissed = true
                }) {
                    Text("Not now — use the app without it")
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "You can enable this later from the Scan tab.",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            onAllGranted()
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Setup Required", style = MaterialTheme.typography.headlineSmall)
        PermissionSection(onClick = {
            multiPermissionLauncher.launch(PermissionRequirements.requiredPermissions().toTypedArray())
        })
    }
}

@Composable
private fun PermissionSection(onClick: () -> Unit) {
    Text(
        "This app needs location, Bluetooth, and notification access to scan " +
            "for Wi-Fi networks and BLE devices.",
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center
    )
    Spacer(modifier = Modifier.height(24.dp))
    Button(onClick = onClick) { Text("Grant Permissions") }
}
