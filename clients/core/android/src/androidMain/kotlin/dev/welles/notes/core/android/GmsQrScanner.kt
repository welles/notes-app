package dev.welles.notes.core.android

import android.content.Context
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.welles.notes.core.sync.QrScanner
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Google code scanner (Play services): no camera permission needed. Without Play services the JSON paste remains. */
class GmsQrScanner(private val context: Context) : QrScanner {
    override suspend fun scan(): String? = suspendCancellableCoroutine { cont ->
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { cont.resume(it.rawValue) }
            .addOnCanceledListener { cont.resume(null) }
            .addOnFailureListener {
                // Leaving the scanner by back arrives as a failure (INTERNAL, sometimes the cancel code): not an error.
                if ((it as? MlKitException)?.errorCode in CANCELLED) cont.resume(null)
                else cont.resumeWithException(it)
            }
    }

    private companion object {
        val CANCELLED = setOf(MlKitException.CODE_SCANNER_CANCELLED, MlKitException.INTERNAL)
    }
}
