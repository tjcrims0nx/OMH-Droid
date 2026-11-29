package com.openmind.harness

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Purple hexagon logo mark (the OMH hexagon). */
@Composable
fun OmhLogoMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(36.dp)) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) / 2f
        val path = Path()
        for (i in 0..5) {
            val angle = (PI / 3.0 * i - PI / 2.0).toFloat()
            val x = cx + r * cos(angle)
            val y = cy + r * sin(angle)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(path, OmhAccent)
    }
}

/** App root: routes between chat, settings and runtime; owns the sidebar. */
@Composable
fun OmhApp(activity: MainActivity) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(OmhBackground)) {
        val isTablet = maxWidth >= 600.dp
        when (activity.screen) {
            "settings" -> SettingsScreen(activity = activity)
            "runtime" -> RuntimeScreen(activity = activity)
            else -> {
                if (isTablet) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (activity.sidebarOpen) {
                            ConversationSidebar(
                                activity = activity,
                                modifier = Modifier.width(280.dp).fillMaxHeight(),
                                onNavigate = { activity.screen = it }
                            )
                        }
                        ChatScreen(activity = activity, modifier = Modifier.weight(1f))
                    }
                } else {
                    ChatScreen(activity = activity, modifier = Modifier.fillMaxSize())
                    if (activity.sidebarOpen) {
                        Box(
                            modifier = Modifier.fillMaxSize()
                                .background(OmhBackground.copy(alpha = 0.6f))
                                .clickable { activity.sidebarOpen = false }
                        )
                        ConversationSidebar(
                            activity = activity,
                            modifier = Modifier.fillMaxHeight().width(280.dp),
                            onNavigate = {
                                activity.screen = it
                                activity.sidebarOpen = false
                            }
                        )
                    }
                }
            }
        }
    }
}

/** The chat column: top bar, wave, message list / empty state, composer. */
@Composable
fun ChatScreen(activity: MainActivity, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxSize().background(OmhBackground)) {
        TopBar(activity = activity)
        PurpleWave(
            modifier = Modifier.fillMaxWidth(),
            animated = activity.waveAnimated,
            onPhase = { activity.wavePhase = it }
        )
        val listState = rememberLazyListState()
        LaunchedEffect(activity.messages.size) {
            if (activity.messages.isNotEmpty()) {
                listState.scrollToItem(activity.messages.size - 1)
            }
        }
        if (activity.messages.isEmpty()) {
            EmptyState(activity = activity, modifier = Modifier.weight(1f))
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            ) {
                items(activity.messages) { msg -> MessageBubble(msg) }
            }
        }
        FloatingComposer(activity = activity, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
}

/** Top bar: sidebar toggle, logo + title, provider/model selector, gear. */
@Composable
fun TopBar(activity: MainActivity) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = { activity.sidebarOpen = !activity.sidebarOpen }) {
            Icon(Icons.Default.Menu, contentDescription = "Menu", tint = OmhAccent)
        }
        OmhLogoMark()
        Text(
            text = "OpenMind Harness",
            color = OmhText,
            fontSize = 20.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 8.dp)
        )
        ProviderSelector(activity = activity)
        IconButton(onClick = { activity.screen = "settings" }) {
            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = OmhAccent)
        }
    }
}

/** Provider + model selector dropdown (top bar). Shows the current model. */
@Composable
fun ProviderSelector(activity: MainActivity) {
    var expanded by remember { mutableStateOf(false) }
    val p = activity.prefix()
    val model = activity.prefs.getString(p + "model", "") ?: ""
    val label = if (model.isNotEmpty()) model else activity.providerNames[activity.selectedProvider]
    Box {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OmhSurface,
            modifier = Modifier.border(1.dp, OmhBorder, RoundedCornerShape(12.dp))
                .clickable { expanded = true }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = label,
                    color = OmhAccentLight,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(Icons.Default.ArrowDropDown, contentDescription = "Select provider", tint = OmhAccentLight)
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(OmhSurface)
        ) {
            activity.providerNames.forEachIndexed { idx, name ->
                DropdownMenuItem(
                    text = { Text(name, color = OmhText) },
                    onClick = {
                        activity.selectedProvider = idx
                        activity.prefs.edit().putInt("selected", idx).apply()
                        expanded = false
                    }
                )
            }
        }
    }
}

/** Empty state: heading, subtitle and suggestion cards (reference layout). */
@Composable
fun EmptyState(activity: MainActivity, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isNarrow = maxWidth < 600.dp
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "How can OpenMind Harness help today?",
                color = OmhText,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "Chat, build, and run with your preferred models — all in one place.",
                color = OmhMuted,
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            )
            if (isNarrow) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SuggestionCard("Write and refactor code", Icons.Default.Code, Modifier.fillMaxWidth()) {
                        activity.composerText = "Write and refactor code"
                    }
                    SuggestionCard("Design an AI workflow", Icons.Default.Layers, Modifier.fillMaxWidth()) {
                        activity.composerText = "Design an AI workflow"
                    }
                    SuggestionCard("Explore model options", Icons.Default.AutoAwesome, Modifier.fillMaxWidth()) {
                        activity.composerText = "Explore model options"
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SuggestionCard("Write and refactor code", Icons.Default.Code, Modifier.weight(1f)) {
                        activity.composerText = "Write and refactor code"
                    }
                    SuggestionCard("Design an AI workflow", Icons.Default.Layers, Modifier.weight(1f)) {
                        activity.composerText = "Design an AI workflow"
                    }
                    SuggestionCard("Explore model options", Icons.Default.AutoAwesome, Modifier.weight(1f)) {
                        activity.composerText = "Explore model options"
                    }
                }
            }
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
fun SuggestionCard(title: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = OmhSurface,
        modifier = modifier.border(1.dp, OmhBorder, RoundedCornerShape(16.dp)).clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Icon chip: purple-tinted rounded square (reference layout).
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = OmhSurfaceVariant,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(icon, contentDescription = null, tint = OmhAccent, modifier = Modifier.size(24.dp))
                }
            }
            Text(title, color = OmhText, fontSize = 15.sp, modifier = Modifier.padding(top = 12.dp))
            Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                Icon(Icons.Default.ArrowForward, contentDescription = null, tint = OmhMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** One chat message: user right (purple), assistant left (dark, with logo). */
@Composable
fun MessageBubble(msg: ChatMessage) {
    val isUser = msg.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            OmhLogoMark(modifier = Modifier.padding(end = 8.dp, top = 4.dp))
        }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (isUser) OmhSurfaceVariant else OmhSurface,
            modifier = Modifier.fillMaxWidth(0.8f).border(1.dp, OmhBorder, RoundedCornerShape(16.dp))
        ) {
            Text(msg.content, color = OmhText, fontSize = 16.sp, modifier = Modifier.padding(12.dp))
        }
        if (isUser) {
            Surface(
                shape = CircleShape,
                color = OmhSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp).size(32.dp)
            ) {
                Icon(Icons.Default.Person, contentDescription = null, tint = OmhMuted, modifier = Modifier.padding(4.dp))
            }
        }
    }
}

/** Floating composer: rounded input bar above the message list. */
@Composable
fun FloatingComposer(activity: MainActivity, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = OmhSurface,
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth()
            .border(1.dp, OmhBorder, RoundedCornerShape(28.dp))
            .imePadding()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            TextField(
                value = activity.composerText,
                onValueChange = { activity.composerText = it },
                placeholder = { Text("Message OpenMind Harness…", color = OmhMuted) },
                modifier = Modifier.weight(1f).focusRequester(activity.composerFocusRequester),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedTextColor = OmhText,
                    unfocusedTextColor = OmhText,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    cursorColor = OmhAccent,
                    focusedPlaceholderColor = OmhMuted,
                    unfocusedPlaceholderColor = OmhMuted
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { activity.submit() }),
                maxLines = 4
            )
            // Filled purple send button (reference layout).
            IconButton(
                onClick = { activity.submit() },
                enabled = !activity.sending,
                modifier = Modifier.size(48.dp).background(OmhAccent, RoundedCornerShape(14.dp))
            ) {
                Icon(Icons.Default.Send, contentDescription = "Send", tint = OmhBackground, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** Collapsible conversation sidebar (reference layout). */
@Composable
fun ConversationSidebar(activity: MainActivity, modifier: Modifier = Modifier, onNavigate: (String) -> Unit) {
    Column(modifier = modifier.background(OmhSurface).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OmhLogoMark()
            Text(
                text = "OpenMind Harness",
                color = OmhText,
                fontSize = 17.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 8.dp)
            )
            IconButton(onClick = { activity.sidebarOpen = false }) {
                Icon(Icons.Default.ChevronLeft, contentDescription = "Collapse sidebar", tint = OmhMuted)
            }
        }
        Button(
            onClick = { activity.clearHistory() },
            colors = ButtonDefaults.buttonColors(containerColor = OmhAccent, contentColor = OmhBackground),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = null)
            Text("New chat", modifier = Modifier.padding(start = 8.dp))
        }
        Column(modifier = Modifier.padding(top = 16.dp)) {
            SidebarNavItem("Chat", Icons.Default.ChatBubbleOutline, activity.screen == "chat") {
                onNavigate("chat")
            }
            SidebarNavItem("Runtime", Icons.Default.Speed, activity.screen == "runtime") {
                onNavigate("runtime")
            }
            SidebarNavItem("Settings", Icons.Default.Settings, activity.screen == "settings") {
                onNavigate("settings")
            }
        }
        HorizontalDivider(color = OmhBorder, modifier = Modifier.padding(vertical = 16.dp))
        Text("Recent chats", color = OmhMuted, fontSize = 14.sp)
        val firstUser = activity.messages.firstOrNull { it.role == "user" }?.content
        val title = firstUser?.take(40) ?: "New conversation"
        val subtitle = if (activity.messages.isEmpty()) "No messages yet" else "${activity.messages.size} messages"
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OmhSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(title, color = OmhText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = OmhMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
fun SidebarNavItem(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) OmhSurfaceVariant else Color.Transparent,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = if (selected) OmhAccentLight else OmhMuted)
            Text(
                text = label,
                color = if (selected) OmhText else OmhMuted,
                fontSize = 16.sp,
                modifier = Modifier.padding(start = 12.dp)
            )
        }
    }
}
