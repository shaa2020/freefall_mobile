package app.freefall.mobile.ui.onboarding

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.freefall.mobile.R
import app.freefall.mobile.ui.theme.LocalFreefallExtras
import kotlinx.coroutines.launch

private data class Page(val title: String, val body: String)

private val pages = listOf(
    Page(
        "Meet Freefall",
        "An AI assistant on your phone. Ask questions, draft messages, think things through, by text today and by voice soon.",
    ),
    Page(
        "Your server, your keys",
        "Freefall talks to a Freefall server. AI provider keys stay on that server, never on this phone. " +
            "Your conversations are stored there so you can pick them up again.",
    ),
    Page(
        "You stay in control",
        "This version only chats: it cannot act on your phone. When phone actions arrive, Freefall will ask before " +
            "anything sensitive and you can stop it at any time.",
    ),
)

@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == pages.lastIndex

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(LocalFreefallExtras.current.sky),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.ic_freefall_mark), contentDescription = "Freefall", modifier = Modifier.size(160.dp))
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { i ->
            Column(
                Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(pages[i].title, style = MaterialTheme.typography.displaySmall)
                Text(pages[i].body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Page ${pager.currentPage + 1} of ${pages.size}" },
            horizontalArrangement = Arrangement.Center,
        ) {
            repeat(pages.size) { i ->
                Surface(
                    color = if (i == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    shape = CircleShape,
                    modifier = Modifier.padding(4.dp).size(8.dp),
                ) {}
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onFinish) { Text(if (last) "" else "Skip") }
            Button(onClick = {
                if (last) onFinish() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            }) { Text(if (last) "Get started" else "Next") }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Built on the open-source Freefall agent (MIT).",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        )
    }
}
