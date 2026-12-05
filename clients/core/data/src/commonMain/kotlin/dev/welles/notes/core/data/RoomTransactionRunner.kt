package dev.welles.notes.core.data

import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection

/** [TransactionRunner] on an app's Room database (one writer transaction). */
class RoomTransactionRunner(private val db: RoomDatabase) : TransactionRunner {
    override suspend fun <R> run(block: suspend () -> R): R =
        db.useWriterConnection { it.immediateTransaction { block() } }
}
