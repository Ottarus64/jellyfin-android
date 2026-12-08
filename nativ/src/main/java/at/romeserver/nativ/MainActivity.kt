package at.romeserver.nativ

import android.graphics.Color as AColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    private lateinit var st: AppState

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        st = AppState(applicationContext)
        if (st.session.loggedIn) st.loadHome()
        setContent { App(st) }
    }

    private var paused = false
    override fun onPause() { super.onPause(); paused = true }
    override fun onResume() {
        super.onResume()
        if (paused) { paused = false; st.refreshAfterPlay() }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@androidx.compose.runtime.Composable
fun App(st: AppState) {
    CompositionLocalProvider(LocalPal provides RsPal) {
        Box(Modifier.fillMaxSize().background(RsPal.bg)) {
            SharedTransitionLayout {
                AnimatedContent(
                    targetState = st.top,
                    contentKey = { it.key },
                    transitionSpec = {
                        if (st.forward) {
                            (fadeIn(tween(220, easing = LinearOutSlowInEasing)) + scaleIn(tween(260, easing = FastOutSlowInEasing), initialScale = 0.985f)) togetherWith
                                fadeOut(tween(160))
                        } else {
                            fadeIn(tween(200)) togetherWith (fadeOut(tween(180)) + scaleOut(tween(220), targetScale = 0.985f))
                        }
                    },
                    label = "nav",
                ) { s ->
                    when (s) {
                        is Screen.Login -> LoginScreen(st)
                        is Screen.Home -> HomeScreen(st, this@SharedTransitionLayout, this@AnimatedContent)
                        is Screen.Detail -> DetailScreen(st, s, this@SharedTransitionLayout, this@AnimatedContent)
                    }
                }
            }
        }
        BackHandler(enabled = st.stack.size > 1) { st.pop() }
    }
}
