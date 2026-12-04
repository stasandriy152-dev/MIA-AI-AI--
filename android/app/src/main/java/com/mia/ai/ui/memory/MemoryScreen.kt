package com.mia.ai.ui.memory

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mia.ai.R
import com.mia.ai.data.db.MemoryCategory
import com.mia.ai.data.db.MemoryEntity
import com.mia.ai.ui.common.ConfirmDialog
import com.mia.ai.ui.common.EmptyState
import com.mia.ai.ui.common.miaViewModel
import com.mia.ai.ui.theme.LocalMiaPalette

@StringRes
fun categoryLabel(category: String): Int = when (category) {
    MemoryCategory.NAME -> R.string.cat_name
    MemoryCategory.INTEREST -> R.string.cat_interest
    MemoryCategory.PREFERENCE -> R.string.cat_preference
    MemoryCategory.PLAN -> R.string.cat_plan
    MemoryCategory.AGREEMENT -> R.string.cat_agreement
    MemoryCategory.PERSON -> R.string.cat_person
    else -> R.string.cat_fact
}

private data class EditTarget(val memory: MemoryEntity?)

@Composable
fun MemoryScreen(onBack: () -> Unit) {
    val vm = miaViewModel { MemoryViewModel(it) }
    val p = LocalMiaPalette.current
    val memories by vm.memories.collectAsStateWithLifecycle()
    val summaries by vm.summaries.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    var editingSummary by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(p.backgroundBrush)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = p.textPrimary) }
                Text(stringResource(R.string.memory), style = MaterialTheme.typography.titleLarge, color = p.textPrimary, modifier = Modifier.weight(1f))
                IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.DeleteSweep, stringResource(R.string.clear_memory), tint = p.textSecondary) }
            }
            Text(
                stringResource(R.string.memory_explainer), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            TabRow(selectedTabIndex = tab, containerColor = Color.Transparent, contentColor = p.accent) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.memory_facts, memories.size)) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.memory_summaries, summaries.size)) })
            }
            LazyColumn(contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (tab == 0) {
                    if (memories.isEmpty()) item { EmptyState(stringResource(R.string.memory_empty)) }
                    items(memories, key = { it.id }) { m ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(start = 14.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(categoryLabel(m.category)) + "  " + "★".repeat(m.importance),
                                    style = MaterialTheme.typography.labelSmall, color = p.accentSoft,
                                )
                                Text(m.content, color = p.textPrimary, style = MaterialTheme.typography.bodyLarge)
                            }
                            IconButton(onClick = { editing = EditTarget(m) }) { Icon(Icons.Filled.Edit, stringResource(R.string.edit), tint = p.textSecondary) }
                            IconButton(onClick = { vm.delete(m.id) }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = p.textSecondary) }
                        }
                    }
                } else {
                    if (summaries.isEmpty()) item { EmptyState(stringResource(R.string.summaries_empty)) }
                    items(summaries, key = { it.id }) { c ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(start = 14.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(c.title.ifBlank { stringResource(R.string.untitled_chat) }, style = MaterialTheme.typography.labelSmall, color = p.accentSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(c.summary.orEmpty(), color = p.textPrimary, style = MaterialTheme.typography.bodyMedium)
                            }
                            IconButton(onClick = { editingSummary = c.id to c.summary.orEmpty() }) { Icon(Icons.Filled.Edit, stringResource(R.string.edit), tint = p.textSecondary) }
                            IconButton(onClick = { vm.deleteSummary(c.id) }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = p.textSecondary) }
                        }
                    }
                }
            }
        }
        if (tab == 0) {
            FloatingActionButton(
                onClick = { editing = EditTarget(null) },
                containerColor = p.accent, contentColor = Color.White,
                modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp),
            ) { Icon(Icons.Filled.Add, stringResource(R.string.add_memory)) }
        }
    }

    editing?.let { target ->
        MemoryEditDialog(
            initial = target.memory,
            onSave = { cat, text, imp ->
                if (target.memory == null) vm.add(cat, text, imp) else vm.update(target.memory.id, cat, text, imp)
            },
            onDismiss = { editing = null },
        )
    }
    editingSummary?.let { (id, text) ->
        var value by remember(id) { mutableStateOf(text) }
        AlertDialog(
            onDismissRequest = { editingSummary = null },
            title = { Text(stringResource(R.string.edit_summary)) },
            text = { OutlinedTextField(value, { value = it }, modifier = Modifier.fillMaxWidth(), minLines = 3) },
            confirmButton = { TextButton(onClick = { vm.editSummary(id, value); editingSummary = null }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { editingSummary = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.clear_memory),
            text = stringResource(R.string.clear_memory_text),
            confirm = stringResource(R.string.clear),
            onConfirm = vm::clearAll,
            onDismiss = { confirmClear = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryEditDialog(initial: MemoryEntity?, onSave: (String, String, Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial?.content.orEmpty()) }
    var category by remember { mutableStateOf(initial?.category ?: MemoryCategory.FACT) }
    var importance by remember { mutableIntStateOf(initial?.importance ?: 3) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.add_memory else R.string.edit_memory)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.memory_content)) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MemoryCategory.all.forEach { c ->
                        FilterChip(selected = category == c, onClick = { category = c }, label = { Text(stringResource(categoryLabel(c))) })
                    }
                }
                Text(stringResource(R.string.importance, importance))
                Slider(value = importance.toFloat(), onValueChange = { importance = it.toInt() }, valueRange = 1f..5f, steps = 3)
            }
        },
        confirmButton = {
            TextButton(onClick = { if (text.isNotBlank()) { onSave(category, text, importance); onDismiss() } }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
