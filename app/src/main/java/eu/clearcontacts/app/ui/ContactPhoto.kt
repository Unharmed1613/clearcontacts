package eu.clearcontacts.app.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.ui.theme.clearColors
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Photos already read, so that they do not flicker while scrolling. */
private val photos = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
}

/** The photo of [contact], else the first letter of [title], else a figure. Decoration only: the name stands beside it. For [circle] see below. */
@Composable
fun ContactPhoto(contact: Contact, title: String?, modifier: Modifier = Modifier, size: Dp = 40.dp, circle: Color = clearColors.quiet) =
    ContactPhoto(rememberPhoto(contact, size), title, modifier, size, circle = circle)

/** [photo] in a circle, which needs another color than what is behind it, else the first letter of [title], else a figure; decoration only without a [description]. */
@Composable
fun ContactPhoto(photo: Bitmap?, title: String?, modifier: Modifier = Modifier, size: Dp = 40.dp, description: String? = null, circle: Color = clearColors.quiet) {
    val c = clearColors
    // The circle does not grow with the font size, so neither does the letter.
    val letterSize = with(LocalDensity.current) { (size * 0.45f).toSp() }
    val letter = title?.trim()?.takeIf { it.isNotEmpty() }?.let { String(Character.toChars(it.codePointAt(0))) }
        ?.takeIf { Character.isLetter(it.codePointAt(0)) }
    Box(
        modifier.size(size).clip(CircleShape).background(circle).clearAndSetSemantics {
            if (description != null) {
                contentDescription = description
                role = Role.Image
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        when {
            photo != null -> Image(photo.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
            letter != null -> Text(
                letter.uppercase(LocalResources.current.configuration.locales[0]),
                color = c.heading,
                fontWeight = FontWeight.Medium,
                fontSize = letterSize,
                lineHeight = letterSize,
            )
            else -> Icon(Icons.Filled.Person, contentDescription = null, tint = c.heading, modifier = Modifier.size(size * 0.6f))
        }
    }
}

@Composable
private fun rememberPhoto(contact: Contact, size: Dp): Bitmap? {
    val uri = contact.photoUri ?: return null
    val resolver = LocalContext.current.contentResolver
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    // The address can stay the same when the photo changes; the versions do not.
    val key = "$uri $pixels ${contact.raws.map { it.version }}"
    var photo by remember(key) { mutableStateOf(photos[key]) }
    LaunchedEffect(key) {
        if (photo == null) photo = withContext(Dispatchers.IO) { readPhoto(resolver, uri.toUri(), pixels) }?.also { photos.put(key, it) }
    }
    return photo
}

/** The photo, scaled down to little more than [pixels]; null if it is gone or damaged. */
private fun readPhoto(resolver: ContentResolver, uri: Uri, pixels: Int): Bitmap? = try {
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
    bytes?.let {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(it, 0, it.size, options)
        options.inSampleSize = Integer.highestOneBit((minOf(options.outWidth, options.outHeight) / pixels).coerceAtLeast(1))
        options.inJustDecodeBounds = false
        BitmapFactory.decodeByteArray(it, 0, it.size, options)
    }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}
