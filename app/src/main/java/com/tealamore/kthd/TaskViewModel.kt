package com.tealamore.kthd

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.Task
import com.tealamore.kthd.data.TaskDao
import com.tealamore.kthd.data.TaskStatus
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TaskViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val taskDao: TaskDao = db.taskDao()

    val activeTask: Flow<Task?> = taskDao.getActiveTaskFlow()
    val completedTasks: Flow<List<Task>> = taskDao.getCompletedTasks()

    suspend fun hasActiveTask(): Boolean {
        return taskDao.getActiveTask() != null
    }

    suspend fun startTask(label: String, focusedTask: Boolean = false): Long {
        val newTask = Task(label = label, focusedTask = focusedTask)
        return taskDao.insert(newTask)
    }

    fun completeTask(task: Task) {
        viewModelScope.launch {
            // The screen closes right after this, which cancels viewModelScope: finish anyway.
            withContext(NonCancellable) {
                val completedTask = task.copy(
                    status = TaskStatus.COMPLETED,
                    completedAt = System.currentTimeMillis()
                )
                taskDao.update(completedTask)
                taskReporter(getApplication(), completedTask, db)
            }
        }
    }

    companion object {
        /** Sends the record of a completed task. Replaced in tests. */
        @VisibleForTesting
        internal var taskReporter: suspend (Context, Task, AppDatabase) -> Unit =
            { context, task, db -> TaskRecord.report(context, task, db) }
    }
}
