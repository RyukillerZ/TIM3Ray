package com.v2ray.ang.ui.main

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import com.v2ray.ang.R
import com.v2ray.ang.dto.PromoConfig
import com.v2ray.ang.dto.PromoImage
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.delay

/**
 * The in-app promo popup: an optional image or GIF on a dark band, a title and paragraphs
 * (blank line = new paragraph, **text** = bold, emoji as typed), a coloured link button and a
 * close button. With `skip_after`, the close button counts down before it unlocks (like a
 * YouTube "skip"); back and tap-outside are locked for the same time. Reports seen/close/click
 * through [MainAction]. Purely presentational — no network or storage here.
 */
@Composable
fun PromoDialog(
    promo: PromoConfig,
    onAction: (MainAction) -> Unit,
    preloaded: PromoImage? = null,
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

    // Close countdown. Saved across rotation so turning the phone does not restart it; it runs
    // even if the image fails to load, so nobody is ever stuck.
    val skipSeconds = remember(promo.id, promo.skipAfter) { PromoFormat.skipSeconds(promo.skipAfter) }
    var remaining by rememberSaveable(promo.id) { mutableIntStateOf(skipSeconds) }
    LaunchedEffect(promo.id) {
        while (remaining > 0) {
            delay(1_000)
            remaining -= 1
        }
    }
    val canClose = remaining <= 0
    val close = { if (canClose) onAction(MainAction.PromoClosed) }
    val progress by animateFloatAsState(
        targetValue = if (skipSeconds == 0) 1f else 1f - remaining.toFloat() / skipSeconds,
        animationSpec = tween(durationMillis = 1_000, easing = LinearEasing),
        label = "PromoSkipProgress",
    )

    val image = promo.image?.takeIf { it.isNotBlank() }
    val title = promo.title?.takeIf { it.isNotBlank() }
    val paragraphs = remember(promo.text) { PromoFormat.paragraphs(promo.text) }
    val centred = !promo.textAlign.equals("start", ignoreCase = true)
    val textAlign = if (centred) TextAlign.Center else TextAlign.Start
    val btnText = promo.buttonText?.takeIf { it.isNotBlank() }
    val btnUrl = promo.buttonUrl?.takeIf { it.isNotBlank() }

    val customArgb = remember(promo.buttonColor) { PromoFormat.parseColor(promo.buttonColor) }
    val accent = customArgb?.let { Color(it) } ?: MaterialTheme.colorScheme.primary
    val onAccent = customArgb
        ?.let { if (PromoFormat.prefersLightText(it)) Color.White else Color.Black }
        ?: MaterialTheme.colorScheme.onPrimary

    // Cap the image so any poster/GIF shows whole at its own aspect ratio and never fills the phone.
    val maxImageHeight = (LocalConfiguration.current.screenHeightDp * 0.55f).dp
    val closeLabel = if (canClose) {
        stringResource(R.string.action_close)
    } else {
        stringResource(R.string.tim3_promo_close_in, remaining)
    }

    Dialog(
        onDismissRequest = { if (promo.dismissible) close() },
        properties = DialogProperties(
            dismissOnBackPress = canClose && promo.dismissible,
            dismissOnClickOutside = canClose && promo.dismissible,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .widthIn(max = 420.dp),
        ) {
            Column {
                if (image != null) {
                    // Dark band behind the picture, so a narrow portrait poster looks framed, not gappy.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        // A preloaded picture opens with the popup and gets its exact space at once
                        // (its own aspect ratio, capped in height), so nothing jumps when it draws.
                        val ratio = preloaded?.aspectRatio
                        AsyncImage(
                            model = preloaded?.bytes ?: image,
                            imageLoader = imageLoader,
                            // The title (if any) is read as text below; the picture adds no extra label.
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = if (ratio != null) {
                                Modifier
                                    .heightIn(max = maxImageHeight)
                                    .aspectRatio(ratio)
                            } else {
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = maxImageHeight)
                            },
                        )
                    }
                }

                if (title != null || paragraphs.isNotEmpty()) {
                    // The text scrolls when long, so the buttons below always stay on screen.
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(start = 24.dp, end = 24.dp, top = 22.dp),
                        horizontalAlignment = if (centred) Alignment.CenterHorizontally else Alignment.Start,
                    ) {
                        if (title != null) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = textAlign,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        paragraphs.forEachIndexed { index, spans ->
                            Text(
                                text = spans.toAnnotatedString(),
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = textAlign,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = if (index == 0) (if (title != null) 10.dp else 0.dp) else 12.dp),
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (skipSeconds > 0 && !canClose) {
                        LinearProgressIndicator(
                            progress = { progress },
                            color = accent,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                    }
                    if (btnText != null && btnUrl != null) {
                        Button(
                            onClick = {
                                onAction(MainAction.PromoClicked)
                                Utils.openUri(context, btnUrl)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = onAccent),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp),
                        ) {
                            Text(btnText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        }
                        TextButton(
                            onClick = close,
                            enabled = canClose,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(closeLabel)
                        }
                    } else {
                        // No link: the close button is the only action, so it gets the filled style.
                        FilledTonalButton(
                            onClick = close,
                            enabled = canClose,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp),
                        ) {
                            Text(closeLabel, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

private fun List<PromoFormat.Span>.toAnnotatedString(): AnnotatedString = buildAnnotatedString {
    forEach { span ->
        if (span.bold) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(span.text) }
        } else {
            append(span.text)
        }
    }
}
