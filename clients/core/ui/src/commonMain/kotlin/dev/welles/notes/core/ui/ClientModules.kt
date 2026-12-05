package dev.welles.notes.core.ui

import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.KtorNotesApi
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.SyncEngine
import dev.welles.notes.core.data.CaptureTargets
import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.EntityActions
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.bind
import org.koin.dsl.module

/** Core: generic store, contexts, capture and cross-module actions. The app provides the database and its DAOs. */
val coreModule = module {
    single { ContextHandler(get()) } bind LocalEntityHandler::class
    single { LocalStore(getAll(), get(), get()) }
    single { ContextRepository(get(), get(), get()) }
    single { CaptureTargets(getAll()) }
    single { EntityActions(get(), get(), get()) }
    viewModelOf(::ShellViewModel)
    viewModelOf(::ContextsViewModel)
}

/** Sync engine + controller. The platform provides [ClientInfo] and a [dev.welles.notes.core.sync.CredentialStore]. */
val syncModule = module {
    single { SyncEngine(get(), get(), get(), get(), getAll()) }
    single {
        val info = get<ClientInfo>()
        SyncController(
            engine = get(),
            credentials = get(),
            client = info,
            apiFactory = { config -> KtorNotesApi(config, info) },
            outbox = get(),
            stateDao = get(),
            contexts = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }
    single {
        val info = get<ClientInfo>()
        LiveSync(get(), get(), { config -> KtorNotesApi(config, info) }, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    }
    single { StatusSlot(get()) } bind TopBarAction::class
    single { ConnectionSection(get()) } bind SettingsSection::class
}
