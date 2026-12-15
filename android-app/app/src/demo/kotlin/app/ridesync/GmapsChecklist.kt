package app.ridesync

import androidx.compose.runtime.Composable

@Composable internal fun GmapsChecklist(
    canStart: Boolean,
    hasBike: Boolean,
    destination: String,
    onDestinationChange: (String) -> Unit,
    onBike: (String?) -> Unit,
    onPhone: (String?) -> Unit
) {}

@Composable internal fun GmapsDiagnostics(canStart: Boolean, onVdashDemo: () -> Unit, onVdashMaps: () -> Unit) {}
