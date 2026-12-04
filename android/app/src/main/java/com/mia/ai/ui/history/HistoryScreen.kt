package com.mia.ai.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mia.ai.R
import com.mia.ai.data.db.Roles
import com.mia.ai.ui.common.ConfirmDialog
import com.mia.ai.ui.common.EmptyState
import com.mia.ai.ui.common.miaViewModel
import com.mia.ai.ui.theme.LocalMiaPalette
import java.text.DateFormat
import java.util.Date

@Composable
fun HistoryScreen(onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val vm = miaViewModel { HistoryViewModel(it) }
    val p = LocalMiaPalette.current
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    var toDelete by remember { mutableStateOf<Long?>(null) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    Column(Modifier.fillMaxSize().background(p.backgroundBrush).statusBarsPadding().navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = p.textPrimary) }
            Text(stringResource(R.string.history), style = MaterialTheme.typography.titleLarge, color = p.textPrimary)
        }
        OutlinedTextField(
            value = query, onValueChange = { vm.query.value = it },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            placeholder = { Text(stringResource(R.string.search_history)) },
            singleLine = true, shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (query.isNotBlank()) {
                if (results.isEmpty()) item { EmptyState(stringResource(R.string.nothing_found)) }
                items(results, key = { "r${it.messageId}" }) { r ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface)
                            .clickable { onOpen(r.conversationId) }.padding(14.dp)
                    ) {
                        Text(
                            (if (r.role == Roles.USER) stringResource(R.string.you) else stringResource(R.string.mia_name)) + " · " + fmt.format(Date(r.createdAt)),
                            style = MaterialTheme.typography.labelSmall, color = p.accentSoft,
                        )
                        Text(r.content, maxLines = 3, overflow = TextOverflow.Ellipsis, color = p.textPrimary)
                        Text(r.conversationTitle, style = MaterialTheme.typography.labelSmall, color = p.textSecondary, maxLines = 1)
                    }
                }
            } else {
                if (conversations.isEmpty()) item { EmptyState(stringResource(R.string.history_empty)) }
                items(conversations, key = { it.id }) { c ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface)
                            .clickable { onOpen(c.id) }.padding(start = 14.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(c.title.ifBlank { stringResource(R.string.untitled_chat) }, color = p.textPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(fmt.format(Date(c.updatedAt)), style = MaterialTheme.typography.labelSmall, color = p.accentSoft)
                            c.summary?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, color = p.textSecondary, style = MaterialTheme.typography.bodyMedium) }
                        }
                        IconButton(onClick = { toDelete = c.id }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = p.textSecondary) }
                    }
                }
            }
        }
    }
    toDelete?.let { id ->
        ConfirmDialog(
            title = stringResource(R.string.delete_chat_title),
            text = stringResource(R.string.delete_chat_text),
            confirm = stringResource(R.string.delete),
            onConfirm = { vm.delete(id) },
            onDismiss = { toDelete = null },
        )
    }
}
