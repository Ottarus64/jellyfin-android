package at.romeserver.nativ

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(st: AppState) {
    val pal = LocalPal.current
    var server by remember { mutableStateOf(st.session.server ?: "") }
    var user by remember { mutableStateOf(st.session.userName ?: "") }
    var pw by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun go() {
        if (busy || server.isBlank() || user.isBlank()) return
        busy = true; err = null
        scope.launch {
            try {
                st.api.login(server, user.trim(), pw)
                st.loggedIn()
            } catch (x: ApiException) {
                err = if (x.code == 401) "Name oder Passwort stimmt nicht." else "Der Server antwortet mit Fehler ${x.code}."
            } catch (x: Exception) {
                err = "Server nicht erreichbar. Adresse prüfen (z. B. 192.168.1.10:8096)."
            } finally {
                busy = false
            }
        }
    }

    Box(Modifier.fillMaxSize().background(pal.bg).systemBarsPadding().imePadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(painterResource(R.drawable.rs_logo_mark), null, Modifier.size(88.dp))
            Spacer(Modifier.height(18.dp))
            Text("Romeserver", style = Ts.hero, color = pal.text)
            Spacer(Modifier.height(6.dp))
            Text("Probe-App · nativ", style = Ts.meta, color = pal.dim)
            Spacer(Modifier.height(34.dp))
            Field("Server-Adresse", server, { server = it }, KeyboardType.Uri)
            Field("Benutzername", user, { user = it }, KeyboardType.Text)
            Field("Passwort", pw, { pw = it }, KeyboardType.Password, password = true, done = { go() })
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.fillMaxWidth().height(54.dp).press({ go() }).clip(RoundedCornerShape(16.dp)).background(if (busy) pal.accentFill.copy(alpha = 0.6f) else pal.accentFill),
                contentAlignment = Alignment.Center,
            ) { Text(if (busy) "Wird verbunden …" else "Anmelden", style = Ts.button, color = Color.White) }
            err?.let {
                Spacer(Modifier.height(14.dp))
                Text(it, style = Ts.meta, color = Color(0xFFF08A8D), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, type: KeyboardType, password: Boolean = false, done: (() -> Unit)? = null) {
    val pal = LocalPal.current
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = Ts.small, color = pal.dim, modifier = Modifier.padding(start = 4.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = Ts.body.copy(color = pal.text),
            cursorBrush = SolidColor(pal.accent),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = if (done != null) ImeAction.Done else ImeAction.Next, autoCorrectEnabled = false),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { done?.invoke() }),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(pal.surface)
                .border(1.dp, Color(0x14FFFFFF), RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 15.dp),
        )
    }
}
