package dev.welles.notes.feature.checklists.data

import java.security.MessageDigest
import java.text.Normalizer

internal actual fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

internal actual fun sha1(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(bytes)
