package com.phoneautopilot.feature.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.entity.TaskItemEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TasksViewModel @Inject constructor(
    private val repository: TaskRepository,
    val clock: AppClock,
) : ViewModel() {
    val tasks = repository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun addTask(title: String) = viewModelScope.launch {
        if (title.isNotBlank()) repository.createTask(title = title.trim())
    }

    fun toggleComplete(item: TaskItemEntity) = viewModelScope.launch {
        if (item.completedAtEpochMs == null) repository.completeTask(item.id) else repository.reopenTask(item.id)
    }

    fun delete(item: TaskItemEntity) = viewModelScope.launch {
        repository.deleteTask(item.id)
    }
}
