package com.mia.ai.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mia.ai.AppContainer
import com.mia.ai.MiaApp
import com.mia.ai.R
import com.mia.ai.ai.ErrorKind
import com.mia.ai.ai.LlmException
import com.mia.ai.ui.theme.LocalMiaPalette

/** Creates a ViewModel that receives the app's [AppContainer]. */
@Composable
inline fun <reified VM : ViewModel> miaViewModel(key: String? = null, crossinline create: (AppContainer) -> VM): VM {
    val container = (LocalContext.current.applicationContext as MiaApp).container
    return viewModel(key = key, factory = viewModelFactory { initializer { create(container) } })
}

@StringRes
fun errorMessageRes(e: LlmException): Int = when (e.kind) {
    ErrorKind.NOT_CONFIGURED -> R.string.err_not_configured
    ErrorKind.NO_MODEL -> R.string.err_no_model
    ErrorKind.AUTH -> R.string.err_auth
    ErrorKind.NO_CREDIT -> R.string.err_no_credit
    ErrorKind.RATE_LIMIT -> R.string.err_rate_limit
    ErrorKind.NETWORK -> R.string.err_network
    ErrorKind.SERVER -> R.string.err_server
    ErrorKind.BAD_REQUEST -> R.string.err_bad_request
    ErrorKind.OTHER -> R.string.err_other
}

enum class ConnectionStatus { CHECKING, ONLINE, OFFLINE, NOT_CONFIGURED }

@Composable
fun StatusChip(status: ConnectionStatus, modifier: Modifier = Modifier) {
    val p = LocalMiaPalette.current
    val (color, text) = when (status) {
        ConnectionStatus.ONLINE -> p.online to stringResource(R.string.status_online)
        ConnectionStatus.OFFLINE -> p.offline to stringResource(R.string.status_offline)
        ConnectionStatus.CHECKING -> p.textSecondary to stringResource(R.string.status_checking)
        ConnectionStatus.NOT_CONFIGURED -> p.offline to stringResource(R.string.status_not_configured)
    }
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(p.surface.copy(alpha = 0.8f))
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).shadow(6.dp, CircleShape, ambientColor = color, spotColor = color).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = p.textPrimary)
    }
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val p = LocalMiaPalette.current
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(p.surface)
            .border(1.dp, p.glow.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = p.accentSoft, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, color = LocalMiaPalette.current.textSecondary, style = MaterialTheme.typography.bodyLarge)
    }
}

fun formatMinutes(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)

@Composable
fun Gap(h: Int) = Spacer(Modifier.height(h.dp))

