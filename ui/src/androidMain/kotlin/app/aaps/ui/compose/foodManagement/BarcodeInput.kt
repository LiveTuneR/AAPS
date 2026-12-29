package app.aaps.ui.compose.foodManagement

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Read retail barcodes only. Never treat a link, QR or other arbitrary text as an instruction. */
internal fun readRetailCode(pixels: IntArray, width: Int, height: Int): String? {
    if (width !in 1..1600 || height !in 1..1600 || pixels.size != width * height) return null
    val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A)
    )
    fun read(rgb: IntArray, w: Int, h: Int): String? = try {
        MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, rgb))), hints)
            .text.takeIf(::validBarcode)
    } catch (_: NotFoundException) { null }
    return read(pixels, width, height) ?: run {
        val rotated = IntArray(pixels.size) { i -> pixels[(height - 1 - i % height) * width + i / height] }
        read(rotated, height, width)
    }
}

private fun <T> decodeImage(context: Context, uri: Uri, decode: (Bitmap) -> T?): T? {
    if (uri.scheme != "content") return null
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val longest = maxOf(info.size.width, info.size.height)
        require(longest in 1..32000)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize((longest + 1599) / 1600)
    }
    return try {
        val w = image.width
        val h = image.height
        if (w !in 1..1600 || h !in 1..1600) return null
        decode(image)
    } finally { image.recycle() }
}

@Composable
internal fun BarcodeInput(enabled: Boolean, onScanning: (Boolean) -> Unit, onRead: (String?) -> Unit) {
    MealImageInput(enabled, onScanning, { image ->
        val w = image.width
        val h = image.height
        val bits = IntArray(w * h)
        image.getPixels(bits, 0, w, 0, 0, w, h)
        readRetailCode(bits, w, h)
    }, onRead)
}

@Composable
internal fun <T> MealImageInput(enabled: Boolean, onScanning: (Boolean) -> Unit,
                                decode: (Bitmap) -> T?, onRead: (T?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var capture by rememberSaveable { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    val cache = File(context.cacheDir, "apex9-barcode")
    fun read(uri: Uri, temporary: File? = null) {
        scanning = true
        onScanning(true)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val value = try {
                withContext(Dispatchers.IO) { decodeImage(context, uri, decode) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            finally {
                temporary?.delete()
                scanning = false
                onScanning(false)
            }
            onRead(value)
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) read(uri)
    }
    fun uriOf(file: File) = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val name = capture
        capture = null
        if (name != null && name.matches(Regex("[a-f0-9-]{36}[.]jpg"))) {
            val file = File(cache, name)
            if (!ok) file.delete()
            else try { read(uriOf(file), file) } catch (_: RuntimeException) { file.delete(); onRead(null) }
        }
    }
    fun camera() {
        val file = File(cache, UUID.randomUUID().toString() + ".jpg")
        try {
            check(cache.isDirectory || cache.mkdirs())
            // A process killed during capture can leave an unclaimed file in this dedicated cache.
            cache.listFiles()?.filter { it.name.matches(Regex("[a-f0-9-]{36}[.]jpg")) &&
                System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
            capture = file.name
            take.launch(uriOf(file))
        } catch (_: Exception) { capture = null; file.delete(); onRead(null) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) camera() else onRead(null)
    }
    val ready = enabled && capture == null && !scanning
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera()
            else permission.launch(Manifest.permission.CAMERA)
        }, enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Icon(Icons.Default.PhotoCamera, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(UiStrings.apex9_camera))
        }
        OutlinedButton(onClick = {
            try { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            catch (_: RuntimeException) { onRead(null) }
        }, enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Icon(Icons.Default.PhotoLibrary, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(UiStrings.apex9_gallery))
        }
    }
    if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
}
