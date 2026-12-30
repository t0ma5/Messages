// The messages with a star, of all conversations, the newest first
package messages.app.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import java.time.LocalDate
import messages.app.MessagesApp
import messages.app.R
import messages.app.data.Found

@Composable
fun StarredPage(app: MessagesApp, open: (Place) -> Unit, back: () -> Unit) {
    // null: still reading, that is short
    var found by remember { mutableStateOf<List<Found>?>(null) }
    LaunchedEffect(app.library.version) {
        val read = io { app.store.starred() } ?: return@LaunchedEffect
        app.contacts.load(read.flatMap { it.addresses })
        found = read
    }
    val today = LocalDate.now()
    ToolScreen(stringResource(R.string.starred), back) {
        val messages = found?.filterNot { app.library.isHidden(it.message.key, it.message.thread) }
        if (messages?.isEmpty() == true) {
            Empty(stringResource(R.string.no_starred))
        } else {
            LazyColumn(Modifier.page(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
                items(messages.orEmpty(), { "${it.message.key.isMms} ${it.message.key.id}" }) { one -> FoundRow(app, one, "", today, open) }
            }
        }
    }
}
