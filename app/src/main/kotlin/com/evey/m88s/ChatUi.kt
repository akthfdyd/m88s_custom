package com.evey.m88s

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Card
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/** 대화방 목록과, 고른 대화방. */
@Composable
fun ChatScreen(onBack: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    val room = selected?.let { id -> Chat.messages.filter { it.room == id }.takeIf { it.isNotEmpty() } }
    if (room == null) {
        RoomList(onBack = onBack, onOpen = { selected = it })
    } else {
        BackHandler { selected = null }
        Room(room, onBack = { selected = null })
    }
}

@Composable
private fun RoomList(onBack: () -> Unit, onOpen: (Long) -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val rooms = Chat.rooms(Chat.messages)

    Page(stringResource(R.string.chat_title), onBack, onDelete = if (rooms.isEmpty()) null else ({ confirm = true })) {
        if (rooms.isEmpty()) Text(stringResource(R.string.none), style = MaterialTheme.typography.bodyMedium)
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rooms, key = { it.first().room }) { messages ->
                val first = messages.first()
                Card(Modifier.fillMaxWidth().clickable { onOpen(first.room) }) {
                    val cover = messages.lastOrNull { it.image != null }?.image
                    val thumbnail = remember(cover) { cover?.let { load(it, 200) } }
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    thumbnail?.let {
                        Image(it, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.padding(end = 12.dp).size(56.dp).clip(RoundedCornerShape(8.dp)))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth()) {
                            Text(stringResource(first.mode.title), Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium)
                            Text(clock(first.time), style = MaterialTheme.typography.labelSmall)
                        }
                        val preview = messages.lastOrNull { it.text.isNotEmpty() }?.text.orEmpty()
                        val photos = messages.count { it.image != null }
                        Text(
                            (if (photos > 0) "📷$photos  " else "") + preview,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    }
                }
            }
        }
    }

    if (confirm) {
        Confirm(R.string.chat_clear_ask, onDismiss = { confirm = false }) { Chat.clear() }
    }
}

@Composable
private fun Room(room: List<Chat.Message>, onBack: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val messages = room.asReversed()
    val list = rememberLazyListState()
    // 맨 아래를 보고 있을 때만 새 말풍선을 따라간다.
    LaunchedEffect(messages.first().id) {
        if (list.firstVisibleItemIndex <= 1) list.scrollToItem(0)
    }

    Page(stringResource(room.first().mode.title), onBack, onDelete = { confirm = true }) {
        LazyColumn(
            state = list,
            reverseLayout = true,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top),
        ) {
            items(messages, key = { it.id }) { Bubble(it) }
        }
    }

    if (confirm) {
        Confirm(R.string.chat_delete_ask, onDismiss = { confirm = false }) { Chat.delete(room.first().room) }
    }
}

@Composable
private fun Page(title: String, onBack: () -> Unit, onDelete: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 12.dp))
            onDelete?.let { TextButton(onClick = it) { Text(stringResource(R.string.chat_clear)) } }
        }
        content()
    }
}

@Composable
private fun Confirm(question: Int, onDismiss: () -> Unit, onYes: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(question)) },
        confirmButton = {
            TextButton(onClick = { onYes(); onDismiss() }) { Text(stringResource(R.string.chat_clear)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.back)) } },
    )
}

/** 화면에 필요한 너비 안팎으로 줄여 읽는다. */
private fun load(name: String, width: Int): ImageBitmap? = Chat.image(name)?.let { file ->
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, bounds.outWidth / width) }
    BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
}

private fun clock(time: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
private fun Bubble(message: Chat.Message) {
    val colors = MaterialTheme.colorScheme
    val time = remember(message.time) { clock(message.time) }
    val picture = remember(message.image) { message.image?.let { load(it, 800) } }

    Box(Modifier.fillMaxWidth(), contentAlignment = if (message.mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(horizontalAlignment = if (message.mine) Alignment.End else Alignment.Start) {
            Surface(
                color = if (message.mine) colors.primaryContainer else colors.surfaceVariant,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.widthIn(max = 300.dp),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    picture?.let {
                        Image(it, contentDescription = null, contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth())
                    }
                    if (message.text.isNotEmpty()) {
                        SelectionContainer { Text(message.text, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            Text(time, style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant)
        }
    }
}
