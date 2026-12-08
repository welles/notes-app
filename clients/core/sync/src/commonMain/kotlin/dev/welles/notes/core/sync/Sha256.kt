package dev.welles.notes.core.sync

/** SHA-256 of [bytes], lowercase hex (the name of an uploaded image). */
expect fun sha256Hex(bytes: ByteArray): String
