package dev.welles.notes.feature.tasks

import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.feature.tasks.data.PRIORITIES
import dev.welles.notes.feature.tasks.data.Task
import dev.welles.notes.feature.tasks.data.TaskRepository
import kotlinx.coroutines.flow.first

/** A request an assistant cannot carry out; [message] tells it why. [notFound]: nothing matched. */
class AssistantException(message: String, val notFound: Boolean) : Exception(message)

/**
 * What assistants (Android AppFunctions for Gemini) can do with tasks, without platform types so it can be tested:
 * create, list and complete, optionally in a context named by the user.
 */
class TaskAssistant(private val repository: TaskRepository, private val contexts: ContextRepository, private val dates: TaskDates = TaskDates()) {

    /** A new open task; without [contextName] in the active context. Day and priority words in [title] count ("morgen Zahnarzt anrufen"). */
    suspend fun create(title: String, priority: Int?, contextName: String?): Task {
        val priority = priority?.takeIf { it != 0 } // 0 = none, as the list reports it
        if (priority != null && priority !in PRIORITIES) throw AssistantException("Priority must be 1, 2 or 3", notFound = false)
        if (title.isBlank()) throw AssistantException("Empty title", notFound = false)
        val context = context(contextName)
        // Read like the quick entry (the server's AI reads it once more and repairs what the rules got wrong). A priority
        // given apart goes first into the input, so the rules and the AI see it too.
        val typed = input(title.trim(), priority)
        val id = (if (priority == null || TaskInput.parse(typed, dates.today).priority == priority) repository.capture(context.id, typed, dates.today)
            // The rules would lose the priority given (nothing left as a title): the title as said, the AI still reads the input.
            else repository.create(context.id, title, priority, input = typed.take(TaskRepository.MAX_INPUT)))
            ?: throw AssistantException("Empty title", notFound = false)
        return repository.get(id) ?: throw AssistantException("Task not created", notFound = true)
    }

    private fun input(title: String, priority: Int?): String {
        if (priority == null) return title
        // Only the same priority said again at the start or end goes ("Steuer p1"), and only if no other P-word is left:
        // then they are part of the title ("P1 und P2 vergleichen").
        val same = Regex("^[pP]$priority(?![\\p{L}\\p{N}])|(?<![\\p{L}\\p{N}])[pP]$priority\$").find(title)
        val rest = same?.let { title.removeRange(it.range).trim() }?.takeIf { r -> !Regex("(?<![\\p{L}\\p{N}])[pP][1-3](?![\\p{L}\\p{N}])").containsMatchIn(r) }
        return "P$priority " + (rest ?: title)
    }

    /** Open tasks in the named context, else in the active one, in the order of the app's manual list. */
    suspend fun list(contextName: String?): List<Task> =
        TaskList.sorted(repository.openTasks(context(contextName).id), TaskSort.Manual)

    /** Ticks off the open task named [title] (in [contextName] if given, else in any context), right away: a recurring one moves on. */
    suspend fun complete(title: String, contextName: String?): Task {
        val candidates = if (contextName.isNullOrBlank()) repository.allOpenTasks() else repository.openTasks(context(contextName).id)
        val task = when (val m = Matching.find(title, candidates) { it.title }) {
            is Match.Found -> m.item
            Match.None -> throw AssistantException("No open task matches \"$title\"", notFound = true)
            is Match.Ambiguous -> {
                val names = contexts.contexts.first().associate { it.id to it.name }
                throw AssistantException(
                    "Several open tasks match \"$title\": ${m.candidates.joinToString { "\"${it.title}\" (${names[it.contextId] ?: "?"})" }}. Say which one, or the context.",
                    notFound = false,
                )
            }
        }
        // A recurring task moves on to its next day instead (as when ticked in the app).
        repository.tick(task.id, dates.today)
        return repository.get(task.id) ?: task
    }

    /** Name of the context a task is in (for answers). */
    suspend fun contextName(id: String): String? = contexts.contexts.first().firstOrNull { it.id == id }?.name

    private suspend fun context(name: String?): NotesContext {
        contexts.ensureDefaultContext()
        val all = contexts.contexts.first()
        if (name.isNullOrBlank()) {
            val active = contexts.activeIdOrDefault()
            return all.firstOrNull { it.id == active } ?: all.first { it.isDefault }
        }
        return when (val m = Matching.find(name, all) { it.name }) {
            is Match.Found -> m.item
            Match.None -> throw AssistantException("No context named \"$name\" (there are: ${all.joinToString { it.name }})", notFound = true)
            is Match.Ambiguous -> throw AssistantException("Several contexts match \"$name\": ${m.candidates.joinToString { it.name }}", notFound = false)
        }
    }
}
