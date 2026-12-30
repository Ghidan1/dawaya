package com.ahmed.dawaya.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahmed.dawaya.data.MedPhotoStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Loads a medication's on-device photo reactively without blocking the main thread. */
@Composable
internal fun rememberMedPhotoBitmap(medId: Long, draftFile: File? = null, removed: Boolean = false): Bitmap? {
    val ctx = LocalContext.current
    val rev by MedPhotoStore.revision.collectAsState()
    val bmp by produceState<Bitmap?>(initialValue = null, medId, draftFile, removed, rev) {
        value = withContext(Dispatchers.IO) {
            when {
                removed -> null
                draftFile != null -> MedPhotoStore.loadBitmapFromFile(draftFile)
                medId > 0L -> MedPhotoStore.loadBitmap(ctx, medId)
                else -> null
            }
        }
    }
    return bmp
}

/** Crisp rounded thumbnail of a medication box/strip photo; renders nothing if no photo exists. */
@Composable
internal fun MedPhotoThumb(
    medId: Long,
    size: Dp,
    corner: Dp = 14.dp,
    draftFile: File? = null,
    removed: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val bmp = rememberMedPhotoBitmap(medId, draftFile, removed) ?: return
    val shape = RoundedCornerShape(corner)
    val mod = Modifier
        .size(size)
        .clip(shape)
        .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), shape)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    Image(
        bitmap = bmp.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = mod
    )
}

/** Full-card zoomed photo preview so seniors can match the medicine box in their hand. */
@Composable
internal fun MedPhotoZoomDialog(
    medName: String,
    medId: Long,
    ar: Boolean,
    onDismiss: () -> Unit
) {
    val bmp = rememberMedPhotoBitmap(medId)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                medName,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                color = MaterialTheme.colorScheme.primary
            )
        },
        text = {
            if (bmp != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp, max = 360.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(softSurface()),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = medName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                Text(if (ar) "لا توجد صورة لهذا الدواء" else "No photo for this medication", color = Color.Gray)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(if (ar) "إغلاق" else "Close", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
    )
}
