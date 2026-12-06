package dev.welles.notes.core.android

import android.content.Context
import android.util.Log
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
                // INTERNAL means the scanner returned without an error code: what leaving it by back looks like,
                // indistinguishable from a crash of the scanner. Treated as cancel, but logged.
                if ((it as? MlKitException)?.errorCode == MlKitException.INTERNAL) {
                    Log.w("GmsQrScanner", "Scanner returned without a code", it)
                    cont.resume(null)
                } else cont.resumeWithException(it)
            }
    }
}
