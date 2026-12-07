package org.jellyfin.mobile.ui.screens.connect

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.ApiClientController
import org.jellyfin.mobile.romeserver.net.RsConnection
import org.jellyfin.mobile.setup.ConnectionHelper
import org.jellyfin.mobile.ui.state.CheckUrlState
import org.jellyfin.mobile.ui.state.ServerSelectionMode
import org.koin.compose.koinInject

private const val NOTHING_FOUND_MS = 6_000L

@OptIn(ExperimentalComposeUiApi::class)
@Suppress("LongMethod")
@Composable
fun ServerSelection(
    showExternalConnectionError: Boolean,
    accent: Color,
    apiClientController: ApiClientController = koinInject(),
    connectionHelper: ConnectionHelper = koinInject(),
    onConnected: suspend (String) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    var serverSelectionMode by remember { mutableStateOf(ServerSelectionMode.ADDRESS) }
    var hostname by remember { mutableStateOf("") }
    val serverSuggestions = remember { mutableStateListOf<ServerSuggestion>() }
    var discovering by remember { mutableStateOf(true) }
    var checkUrlState by remember<MutableState<CheckUrlState>> { mutableStateOf(CheckUrlState.Unchecked) }
    var externalError by remember { mutableStateOf(showExternalConnectionError) }

    // Prefill currently selected server if available
    LaunchedEffect(Unit) {
        val server = apiClientController.loadSavedServer()
        if (server != null) {
            hostname = shownAddress(server.hostname)
        }
    }

    LaunchedEffect(Unit) {
        // Suggest saved servers
        apiClientController.loadPreviouslyUsedServers()
            .map { server -> server to shownAddress(server.hostname) }
            .filter { (_, address) -> address.isNotBlank() }
            .distinctBy { (_, address) -> address.trimEnd('/').lowercase() }
            .mapTo(serverSuggestions) { (server, address) ->
                ServerSuggestion(
                    type = ServerSuggestion.Type.SAVED,
                    name = address,
                    address = address,
                    timestamp = server.lastUsedTimestamp,
                )
            }

        // Prepend discovered servers to suggestions
        try {
            connectionHelper.discoverServersAsFlow().collect { serverInfo ->
                serverSuggestions.removeIf { existing -> existing.address == serverInfo.address }
                serverSuggestions.add(
                    index = 0,
                    ServerSuggestion(
                        type = ServerSuggestion.Type.DISCOVERED,
                        name = serverInfo.name,
                        address = serverInfo.address,
                        timestamp = System.currentTimeMillis(),
                    ),
                )
            }
        } finally {
            discovering = false
        }
    }

    fun onSubmit() {
        if (checkUrlState == CheckUrlState.Pending || hostname.isBlank()) return

        externalError = false
        keyboardController?.hide()
        checkUrlState = CheckUrlState.Pending
        coroutineScope.launch {
            val state = connectionHelper.checkServerUrl(hostname)
            if (state is CheckUrlState.Success) {
                // Ladeanzeige bleibt, bis die Seite weich ausgeblendet ist und die Webseite übernimmt
                onConnected(state.address)
                checkUrlState = CheckUrlState.Unchecked
            } else {
                checkUrlState = state
            }
        }
    }

    RsCard {
        Crossfade(
            targetState = serverSelectionMode,
            animationSpec = tween(durationMillis = 220),
            label = "Server selection mode",
        ) { selectionType ->
            when (selectionType) {
                ServerSelectionMode.ADDRESS -> AddressSelection(
                    text = hostname,
                    accent = accent,
                    errorText = when {
                        externalError -> stringResource(R.string.connection_error_cannot_connect)
                        else -> (checkUrlState as? CheckUrlState.Error)?.message
                    },
                    loading = checkUrlState is CheckUrlState.Pending,
                    onTextChange = { value ->
                        externalError = false
                        checkUrlState = CheckUrlState.Unchecked
                        hostname = value
                    },
                    onDiscoveryClick = {
                        externalError = false
                        keyboardController?.hide()
                        serverSelectionMode = ServerSelectionMode.AUTO_DISCOVERY
                    },
                    onSubmit = {
                        onSubmit()
                    },
                )
                ServerSelectionMode.AUTO_DISCOVERY -> ServerDiscoveryList(
                    serverSuggestions = serverSuggestions,
                    discovering = discovering,
                    accent = accent,
                    onGoBack = {
                        serverSelectionMode = ServerSelectionMode.ADDRESS
                    },
                    onSelectServer = { url ->
                        hostname = url
                        serverSelectionMode = ServerSelectionMode.ADDRESS
                        onSubmit()
                    },
                )
            }
        }
    }
}

@Composable
private fun AddressSelection(
    text: String,
    accent: Color,
    errorText: String?,
    loading: Boolean,
    onTextChange: (String) -> Unit,
    onDiscoveryClick: () -> Unit,
    onSubmit: () -> Unit,
) {
    Column {
        Text(text = stringResource(R.string.rs_connect_label), style = RsUi.Label)
        Spacer(modifier = Modifier.height(8.dp))
        ServerUrlField(
            text = text,
            accent = accent,
            isError = errorText != null,
            enabled = !loading,
            onTextChange = onTextChange,
            onSubmit = onSubmit,
        )
        AnimatedVisibility(
            visible = errorText != null,
            enter = fadeIn(tween(180)) + expandVertically(tween(220)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
        ) {
            Text(
                text = errorText.orEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, start = 2.dp, end = 2.dp),
                style = RsUi.Label.copy(color = RsUi.Error, fontWeight = FontWeight.Normal),
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        RsPrimaryButton(
            text = stringResource(R.string.rs_connect_button),
            enabled = text.isNotBlank(),
            loading = loading,
            onClick = onSubmit,
        )
        Spacer(modifier = Modifier.height(10.dp))
        RsOutlineButton(
            text = stringResource(R.string.rs_connect_search),
            enabled = !loading,
            onClick = onDiscoveryClick,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ServerUrlField(
    text: String,
    accent: Color,
    isError: Boolean,
    enabled: Boolean,
    onTextChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val stroke by animateColorAsState(
        targetValue = when {
            isError -> RsUi.Error.copy(alpha = 0.75f)
            focused -> accent
            else -> RsUi.FieldStroke
        },
        animationSpec = tween(160),
        label = "Field stroke",
    )
    val fieldStyle = RsUi.Body.copy(fontSize = 16.sp, lineHeight = 22.sp)
    BasicTextField(
        value = text,
        onValueChange = onTextChange,
        enabled = enabled,
        singleLine = true,
        textStyle = fieldStyle,
        cursorBrush = SolidColor(accent),
        interactionSource = interaction,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Go,
            autoCorrectEnabled = false,
        ),
        keyboardActions = KeyboardActions(
            onGo = {
                onSubmit()
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .onKeyEvent { keyEvent ->
                val native = keyEvent.nativeKeyEvent
                if (native.keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (native.action == KeyEvent.ACTION_UP) onSubmit()
                    true
                } else {
                    false
                }
            },
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(RsUi.ControlShape)
                    .background(RsUi.Field)
                    .border(BorderStroke(1.dp, stroke), RsUi.ControlShape)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = stringResource(R.string.rs_connect_placeholder),
                        style = fieldStyle.copy(color = RsUi.TextFaint),
                        maxLines = 1,
                    )
                }
                inner()
            }
        },
    )
}

@Composable
private fun ServerDiscoveryList(
    serverSuggestions: SnapshotStateList<ServerSuggestion>,
    discovering: Boolean,
    accent: Color,
    onGoBack: () -> Unit,
    onSelectServer: (String) -> Unit,
) {
    var waitedLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(NOTHING_FOUND_MS)
        waitedLong = true
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RsUi.ControlShape)
                    .clickable(onClick = onGoBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.rs_connect_back),
                    tint = RsUi.Text,
                )
            }
            Text(
                text = stringResource(R.string.rs_connect_list_title),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                style = RsUi.Body.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
            )
            if (discovering) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(18.dp),
                    color = accent,
                    strokeWidth = 2.dp,
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (serverSuggestions.isEmpty()) {
            Text(
                text = stringResource(if (waitedLong || !discovering) R.string.rs_connect_none else R.string.rs_connect_searching),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 4.dp, vertical = 12.dp),
                style = RsUi.Body.copy(color = RsUi.TextDim, fontSize = 14.sp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RsUi.ControlShape)
                    .background(RsUi.Field),
            ) {
                serverSuggestions.forEachIndexed { index, server ->
                    if (index > 0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp)
                                .height(1.dp)
                                .background(RsUi.CardStroke),
                        )
                    }
                    ServerDiscoveryItem(
                        serverSuggestion = server,
                        onClickServer = {
                            onSelectServer(server.address)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerDiscoveryItem(
    serverSuggestion: ServerSuggestion,
    onClickServer: () -> Unit,
) {
    val saved = serverSuggestion.type == ServerSuggestion.Type.SAVED
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClickServer)
            .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = serverSuggestion.name,
                style = RsUi.Body.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (saved && serverSuggestion.name == serverSuggestion.address) {
                    stringResource(R.string.rs_connect_saved)
                } else {
                    serverSuggestion.address
                },
                style = RsUi.Label.copy(fontWeight = FontWeight.Normal),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = RsUi.TextFaint,
        )
    }
}

/**
 * Romeserver: Die App spricht intern über ihren Vermittler (http://127.0.0.1:48096) – diese Adresse sagt niemandem etwas
 * und funktioniert auf keinem anderen Gerät. Gezeigt wird stattdessen die eingerichtete Server-Adresse (Heimnetz, sonst Tailscale).
 */
private fun shownAddress(hostname: String): String = when {
    RsConnection.isProxy(hostname) -> runCatching { RsConnection.localAddress ?: RsConnection.tailscaleAddress }.getOrNull().orEmpty()
    else -> hostname
}
