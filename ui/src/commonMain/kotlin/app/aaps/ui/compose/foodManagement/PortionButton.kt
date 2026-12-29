package app.aaps.ui.compose.foodManagement

import androidx.compose.runtime.Composable

@Composable
internal expect fun PortionButton(current: Int?, limit: Int?, onDraft: (PortionDraft) -> Unit)
