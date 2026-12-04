package com.v2ray.ang.ui.main

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import com.v2ray.ang.R
import com.v2ray.ang.dto.PromoConfig
import com.v2ray.ang.util.Utils

/**
 * The in-app promo popup. Shows the owner's current promo (image or GIF, title, text) with a
 * close button, and an optional action button that opens a link. Reports "seen" once when it
 * appears and "close" when dismissed, through [MainAction]. Purely presentational — no network
 * or storage here.
 */
@Composable
fun PromoDialog(
    promo: PromoConfig,
    onAction: (MainAction) -> Unit,
) {
    val context = LocalContext.current

    // Report the impression once, when this promo first appears.
    LaunchedEffect(promo.id) { onAction(MainAction.PromoShown) }

    // A GIF-capable loader (animated promo). AnimatedImageDecoder covers GIF/WebP on API 28+,
    // GifDecoder covers older devices. Plain images work without either.
    val imageLoader = remember(context) {
        ImageLoader.Builder(context)
            .components {
                if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory())
                else add(GifDecoder.Factory())
            }
            .build()
    }

    // Cap the image at ~60% of screen height so any poster/GIF shows at its own aspect ratio,
    // scaled to fit, and never taller than the phone.
    val maxImageHeight = (LocalConfiguration.current.screenHeightDp * 0.6f).dp

    val close = { onAction(MainAction.PromoClosed) }

    AlertDialog(
        // Honour dismissible for tap-outside/back; the close button is always available below.
        onDismissRequest = { if (promo.dismissible) close() },
        title = promo.title?.takeIf { it.isNotBlank() }?.let { { Text(it) } },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                val image = promo.image?.takeIf { it.isNotBlank() }
                if (image != null) {
                    AsyncImage(
                        model = image,
                        imageLoader = imageLoader,
                        contentDescription = promo.title,
                        // Fit (not FillWidth) so a tall portrait poster/GIF shows whole, not cropped.
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = maxImageHeight)
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
                promo.text?.takeIf { it.isNotBlank() }?.let {
                    Text(text = it, modifier = Modifier.padding(top = if (image != null) 12.dp else 0.dp))
                }
            }
        },
        confirmButton = {
            val btnText = promo.buttonText?.takeIf { it.isNotBlank() }
            val btnUrl = promo.buttonUrl?.takeIf { it.isNotBlank() }
            if (btnText != null && btnUrl != null) {
                TextButton(onClick = {
                    onAction(MainAction.PromoClicked)
                    Utils.openUri(context, btnUrl)
                }) { Text(btnText) }
            }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.action_close)) }
        },
    )
}
