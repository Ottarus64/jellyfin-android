package org.jellyfin.mobile.ui.screens.connect

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jellyfin.mobile.MainViewModel
import org.jellyfin.mobile.R
import org.jellyfin.mobile.events.ActivityEvent
import org.jellyfin.mobile.events.ActivityEventHandler
import org.jellyfin.mobile.romeserver.RomeserverTheme
import org.koin.compose.koinInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.jellyfin.mobile.romeserver.net.RsConnection

private const val STAY_MS = 2_500L

/**
 * Romeserver: „Mit Server verbinden“ im eigenen Stil – derselbe ruhige dunkle Grund wie die Anmeldeseite der Webseite
 * (heller Schein oben, warmer Schein unten), das Zeichen, darunter eine Karte mit Adressfeld und Knöpfen.
 * Beim Verbinden blendet der Inhalt aus und nur der Grund bleibt – darauf baut die Webseite ihr Startbild auf (SplashHandoff).
 */
@Composable
fun ConnectScreen(
    mainViewModel: MainViewModel,
    showExternalConnectionError: Boolean,
    activityEventHandler: ActivityEventHandler = koinInject(),
) {
    val enter = remember { Animatable(0f) }
    val leave = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enter.animateTo(1f, tween(durationMillis = 520, easing = RsUi.EaseOut))
    }
    val accent = remember { Color(RomeserverTheme.accent()) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RsUi.Background)
            .drawBehind {
                val glow = 1f - leave.value
                if (glow <= 0f) return@drawBehind
                // heller Schein oben (wie die Anmeldeseite), elliptisch
                scale(scaleX = 1f, scaleY = 0.56f, pivot = Offset(size.width / 2f, 0f)) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0xFFD6D7DC).copy(alpha = 0.10f * glow), Color.Transparent),
                            center = Offset(size.width / 2f, 0f),
                            radius = size.width * 0.9f,
                        ),
                        topLeft = Offset.Zero,
                        size = size.copy(height = size.height / 0.56f),
                    )
                }
                // warmer Schein unten in der Akzentfarbe
                scale(scaleX = 1f, scaleY = 0.5f, pivot = Offset(size.width / 2f, size.height)) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = 0.09f * glow), Color.Transparent),
                            center = Offset(size.width / 2f, size.height),
                            radius = size.width * 0.75f,
                        ),
                        topLeft = Offset(0f, size.height - size.height / 0.5f),
                        size = size.copy(height = size.height / 0.5f),
                    )
                }
            },
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding(),
        ) {
            val minHeight = maxHeight
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = minHeight)
                    .padding(horizontal = 24.dp)
                    .graphicsLayer {
                        alpha = enter.value * (1f - leave.value)
                        translationY = (1f - enter.value) * 14.dp.toPx() - leave.value * 10.dp.toPx()
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.weight(0.8f).heightIn(min = 32.dp))
                Column(
                    modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LogoHeader()
                    Text(
                        text = stringResource(R.string.rs_connect_title),
                        style = RsUi.Title,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.rs_connect_subtitle),
                        style = RsUi.Body.copy(color = RsUi.TextDim),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(28.dp))
                    ServerSelection(
                        showExternalConnectionError = showExternalConnectionError,
                        accent = accent,
                        onConnected = { hostname ->
                            // Wege (zu Hause / unterwegs) gleich einrichten – automatisch wechseln ist immer an –, währenddessen
                            // den Inhalt ruhig ausblenden; dann übernimmt die Webseite auf demselben Grund
                            val target = coroutineScope {
                                val setup = async(Dispatchers.IO) { RsConnection.autoSetup(hostname) }
                                leave.animateTo(1f, tween(durationMillis = 260, easing = RsUi.EaseIn))
                                setup.await()
                            }
                            mainViewModel.switchServer(target)
                            // (normalerweise ist die Seite jetzt schon ersetzt; falls nicht, wieder zeigen)
                            delay(STAY_MS)
                            leave.animateTo(0f, tween(durationMillis = 220, easing = RsUi.EaseOut))
                        },
                    )
                }
                Spacer(modifier = Modifier.weight(1f).heightIn(min = 24.dp))
                RsGhostButton(
                    text = stringResource(R.string.rs_connect_downloads),
                    onClick = { activityEventHandler.emit(ActivityEvent.OpenDownloads) },
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

/** Farben, Formen und Schrift dieser Seite (wie die Anmeldeseite der Webseite) */
@Suppress("MagicNumber")
internal object RsUi {
    val Background = Color(0xFF18191C)
    val Card = Color(0xEB1E1F24)
    val CardStroke = Color(0x12FFFFFF)
    val Field = Color(0x0FFFFFFF)
    val FieldStroke = Color(0x1AFFFFFF)
    val Text = Color(0xFFEDEDF0)
    val TextDim = Color(0x99EDEDF0)
    val TextFaint = Color(0x66EDEDF0)
    val Error = Color(0xFFF2A18E)
    val Disabled = Color(0x14FFFFFF)
    val CardShape = RoundedCornerShape(22.dp)
    val ControlShape = RoundedCornerShape(14.dp)
    val EaseOut = CubicBezierEasing(0.2f, 0.7f, 0.2f, 1f)
    val EaseIn = CubicBezierEasing(0.4f, 0f, 1f, 1f)
    val Title = TextStyle(color = Text, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)
    val Body = TextStyle(color = Text, fontSize = 15.sp, lineHeight = 21.sp)
    val Label = TextStyle(color = TextDim, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp)
    val Button = TextStyle(color = Color.White, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
}

@Stable
@Composable
fun LogoHeader() {
    Image(
        painter = painterResource(R.drawable.rs_logo_mark),
        modifier = Modifier
            .padding(bottom = 22.dp)
            .size(76.dp),
        contentDescription = null,
    )
}

/** Karte wie das Anmeldefeld der Webseite */
@Composable
internal fun RsCard(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RsUi.CardShape)
            .background(RsUi.Card)
            .border(BorderStroke(1.dp, RsUi.CardStroke), RsUi.CardShape)
            .padding(20.dp),
    ) {
        content()
    }
}

/** Hauptknopf: gefüllt in der Akzentfarbe; beim Verbinden mit kleiner Ladeanzeige statt Text (nichts springt) */
@Composable
internal fun RsPrimaryButton(
    text: String,
    enabled: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val fill = remember { Color(RomeserverTheme.fill()) }
    val active = enabled && !loading
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RsUi.ControlShape)
            .background(if (enabled || loading) fill else RsUi.Disabled)
            .clickable(enabled = active, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        } else {
            Text(
                text = text,
                style = RsUi.Button.copy(color = if (enabled) Color.White else RsUi.TextFaint),
            )
        }
    }
}

/** Nebenknopf: nur feiner Rand (wie „Schnellverbindung“ auf der Anmeldeseite) */
@Composable
internal fun RsOutlineButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RsUi.ControlShape)
            .border(BorderStroke(1.dp, Color(0x21FFFFFF)), RsUi.ControlShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = RsUi.Button.copy(color = if (enabled) RsUi.Text else RsUi.TextFaint, fontSize = 15.sp, fontWeight = FontWeight.Medium))
    }
}

/** Ganz leiser Textknopf (unten auf der Seite) */
@Composable
internal fun RsGhostButton(
    text: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RsUi.ControlShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = RsUi.Label.copy(color = RsUi.TextDim, fontSize = 14.sp))
    }
}
