package com.phoneautopilot.feature.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.database.entity.TaskItemEntity
import java.time.LocalTime
import java.time.ZoneId

@Composable
fun TasksScreen(
    modifier: Modifier = Modifier,
    viewModel: TasksViewModel = hiltViewModel(),
) {
    val allTasks by viewModel.tasks.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }

    val tabs = listOf("오늘", "예정", "지남", "완료")
    val nowZdt = viewModel.clock.nowZoned()
    val todayStart = nowZdt.toLocalDate().atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli()
    val todayEnd = nowZdt.toLocalDate().atTime(LocalTime.MAX).atZone(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli()

    val visible = remember(allTasks, selectedTab, todayStart, todayEnd) {
        when (selectedTab) {
            0 -> allTasks.filter { task ->
                val due = task.dueAtEpochMs
                task.completedAtEpochMs == null && (due == null || due in todayStart..todayEnd)
            }
            1 -> allTasks.filter { task ->
                val due = task.dueAtEpochMs
                task.completedAtEpochMs == null && due != null && due > todayEnd
            }
            2 -> allTasks.filter { task ->
                val due = task.dueAtEpochMs
                task.completedAtEpochMs == null && due != null && due < todayStart
            }
            else -> allTasks.filter { it.completedAtEpochMs != null }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddDialog = true },
                modifier = Modifier.semantics { contentDescription = "새 할 일 추가" },
            ) { Icon(Icons.Default.Add, contentDescription = "추가") }
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { idx, label ->
                    Tab(selected = selectedTab == idx, onClick = { selectedTab = idx }, text = { Text(label) })
                }
            }
            if (visible.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { Text("${tabs[selectedTab]} 할 일이 없어요.", style = MaterialTheme.typography.bodyLarge) }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(visible, key = { it.id }) { item ->
                        TaskRowCard(item, { viewModel.toggleComplete(item) }, { viewModel.delete(item) })
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddTaskDialog(
            onDismiss = { showAddDialog = false },
            onAdd = {
                viewModel.addTask(it)
                showAddDialog = false
            },
        )
    }
}

@Composable
private fun TaskRowCard(
    item: TaskItemEntity,
    onToggleComplete: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onToggleComplete) {
                Icon(
                    imageVector = if (item.completedAtEpochMs != null) Icons.Default.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = "완료 전환",
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (item.completedAtEpochMs != null) TextDecoration.LineThrough else null,
                )
                if (item.dueAtEpochMs != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "우선순위: ${item.priority}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "할 일 삭제") }
        }
    }
}

@Composable
private fun AddTaskDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var title by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("새 할 일 추가") },
        text = {
            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("할 일 내용") }, singleLine = true)
        },
        confirmButton = { TextButton(onClick = { onAdd(title) }) { Text("추가") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}
