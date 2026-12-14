package dev.welles.notes.feature.ideas

import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.feature.ideas.data.Idea
import dev.welles.notes.feature.ideas.data.IdeaRepository
import kotlinx.coroutines.flow.first

/** What an assistant asked for could not be done; [notFound]: nothing matched (else: the input was wrong). */
class AssistantException(message: String, val notFound: Boolean) : Exception(message)

/**
 * What assistants (Android AppFunctions for Gemini) can do with ideas, without platform types so it can be tested:
 * write down a new idea and add to one named by its title.
 */
class IdeaAssistant(private val repository: IdeaRepository, private val contexts: ContextRepository) {

    /** A new idea; without [contextName] in the active context. */
    suspend fun create(text: String, contextName: String?): Idea {
        if (text.isBlank()) throw AssistantException("Empty idea", notFound = false)
        val id = repository.create(context(contextName).id, text) ?: throw AssistantException("Empty idea", notFound = false)
        return repository.get(id) ?: throw AssistantException("Idea not created", notFound = true)
    }

    /**
     * Adds [text] as a new paragraph to the idea whose title best matches [title]; several match: the one touched last.
     * Archived ideas are not searched.
     */
    suspend fun append(title: String, text: String): Idea {
        if (text.isBlank()) throw AssistantException("Nothing to add", notFound = false)
        val idea = repository.find(title) ?: throw AssistantException("No idea matches \"$title\"", notFound = true)
        repository.append(idea.id, text)
        return repository.get(idea.id) ?: idea
    }

    /** Name of the context an idea is in (for answers). */
    suspend fun contextName(id: String): String? = contexts.contexts.first().firstOrNull { it.id == id }?.name

    private suspend fun context(name: String?): NotesContext {
        contexts.ensureDefaultContext()
        val all = contexts.contexts.first()
        if (name.isNullOrBlank()) {
            val active = contexts.activeIdOrDefault()
            return all.firstOrNull { it.id == active } ?: all.first { it.isDefault }
        }
        val q = name.trim().lowercase()
        val exact = all.filter { it.name.lowercase() == q }
        val matches = exact.ifEmpty { all.filter { it.name.lowercase().contains(q) } }
        return when (matches.size) {
            1 -> matches.single()
            0 -> throw AssistantException("No context named \"$name\" (there are: ${all.joinToString { it.name }})", notFound = true)
            else -> throw AssistantException("Several contexts match \"$name\": ${matches.joinToString { it.name }}", notFound = false)
        }
    }
}
