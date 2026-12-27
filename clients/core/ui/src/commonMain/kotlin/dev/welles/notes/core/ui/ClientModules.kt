package dev.welles.notes.core.ui

import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.ImageLoader
import dev.welles.notes.core.sync.KtorNotesApi
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.SyncEngine
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.core.data.CaptureTargets
import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.EntityActions
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.Trash
import dev.welles.notes.core.data.contextTrash
import dev.welles.notes.core.model.ContextKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module

/** Generic store: every app. The app provides the database and its DAOs. */
val storeModule = module {
    single { LocalStore(getAll(), get(), get()) }
    single { Trash(get(), getAll()) }
    viewModelOf(::TrashViewModel)
}

/** Contexts, capture, cross-module actions and the shell's view models: apps whose modules live in contexts. */
val contextsModule = contextsModule(ContextKind.Core)

/**
 * Like [contextsModule], for an app with its own [kind] of contexts (e.g. `tasks.context`). The kind is provided once
 * and injected everywhere; the app's context-scoped handlers must report it as their
 * [LocalEntityHandler.contextType].
 */
fun contextsModule(kind: ContextKind) = module {
    single { kind }
    single { ContextHandler(get(), kind) } bind LocalEntityHandler::class
    // A deleted context shows in the trash (the default one cannot be deleted).
    single(named("trash:${kind.type}")) { contextTrash(kind.type) }
    single { ContextRepository(get(), get(), get(), kind) }
    single { CaptureTargets(getAll()) }
    single { EntityActions(get(), get(), get()) }
    single { ActiveContextCheck(get()) } bind SyncObserver::class
    viewModelOf(::ShellViewModel)
    viewModelOf(::ContextsViewModel)
}

/** Core of an app with contexts (Stickies). */
val coreModule = coreModule(ContextKind.Core)

/** Core of an app with its own [kind] of contexts. */
fun coreModule(kind: ContextKind) = module { includes(storeModule, contextsModule(kind)) }

/**
 * Sync engine + controller, pulling every type. The platform provides [ClientInfo], a
 * [dev.welles.notes.core.sync.CredentialStore] and a [dev.welles.notes.core.sync.ImageStore].
 */
val syncModule = syncModule(pullOwnTypesOnly = false)

/** Sync engine + controller; with [pullOwnTypesOnly] only the app's own entity types are pulled. */
fun syncModule(pullOwnTypesOnly: Boolean) = module {
    single { SyncEngine(get(), get(), get(), get(), getAll(), pullOwnTypesOnly = pullOwnTypesOnly, images = getOrNull()) }
    single {
        val info = get<ClientInfo>()
        SyncController(
            engine = get(),
            credentials = get(),
            client = info,
            apiFactory = { config -> KtorNotesApi(config, info) },
            outbox = get(),
            stateDao = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }
    single {
        val info = get<ClientInfo>()
        LiveSync(
            get(), get(), { config -> KtorNotesApi(config, info) }, CoroutineScope(SupervisorJob() + Dispatchers.Default),
            types = if (pullOwnTypesOnly) get<LocalStore>().entityTypes else null,
        )
    }
    single {
        val info = get<ClientInfo>()
        ImageLoader(get(), get(), { config -> KtorNotesApi(config, info) })
    }
    single {
        val info = get<ClientInfo>()
        dev.welles.notes.core.sync.ServerCalls(get(), { config -> KtorNotesApi(config, info) })
    }
    single { dev.welles.notes.core.sync.LinkPreviewLoader(get(), get()) }
    single { StatusSlot(get()) } bind TopBarAction::class
    single { ConnectionSection(get()) } bind SettingsSection::class
}

/** After every sync: the active context may have been deleted elsewhere. */
class ActiveContextCheck(private val contexts: ContextRepository) : SyncObserver {
    override suspend fun onSynced(result: dev.welles.notes.core.sync.SyncResult) = contexts.checkActiveStillExists()
}
