@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package app.sona.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import java.time.LocalDate

/** Detail page behind the drawer's habit card: totals, a range chart and the most heard songs. */
@UnstableApi
@Composable
internal fun ListeningStatsScreen(model: MusicViewModel, back: () -> Unit) {
    val history by model.settings.listeningHistory.updates.collectAsStateWithLifecycle()
    var range by rememberSaveable { mutableStateOf(0) }
    val today = LocalDate.now()
    val window = if (range == 0) 7 else 30
    val days = remember(history, today, window) { history.lastDays(today, window) }
    val total = days.sumOf { it.milliseconds }
    val active = days.count { it.milliseconds > 0 }
    val known = remember(model.localSongs, model.recent) { (model.localSongs + model.recent).associateBy { it.key } }
    val top = remember(history, today, window, known) { history.topHeard(today, window, known, 50) }
    val topSongs = remember(top) { top.map { it.song } }
    val source = "stats:$today:$window"
    Column(Modifier.fillMaxSize()) {
        PageHeader("听歌统计", back)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = contentBottomPadding(model.current != null)),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SummaryCard(if (range == 0) "本周" else "近 30 天", total, total / window, active)
            RangeToggle(range) { range = it }
            ChartCard(days, range == 0)
            if (top.isNotEmpty()) TopSongsCard(top.take(20), model.current?.key,
                onViewAll = if (top.size > 20) ({ model.openSongs("常听歌曲", topSongs, source) }) else null) { index ->
                model.play(topSongs, index, source = source)
            }
        }
    }
}

@Composable
private fun SummaryCard(label: String, total: Long, daily: Long, activeDays: Int) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerHigh, contentColor = scheme.onSurface) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                Text(listeningDurationLabel(total), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Stat("日均", listeningDurationLabel(daily), Modifier.weight(1f))
                Stat("听歌天数", "$activeDays 天", Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RangeToggle(range: Int, onRange: (Int) -> Unit) {
    val labels = listOf("本周", "近 30 天")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        labels.forEachIndexed { index, label ->
            ToggleButton(checked = range == index, onCheckedChange = { onRange(index) },
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                shapes = if (index == 0) ButtonGroupDefaults.connectedLeadingButtonShapes()
                else ButtonGroupDefaults.connectedTrailingButtonShapes()) { Text(label) }
        }
    }
}

@Composable
private fun ChartCard(days: List<ListeningDay>, labelled: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerHigh, contentColor = scheme.onSurface) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("每天时长", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            ListeningDayChart(days, labelled)
        }
    }
}

@Composable
private fun TopSongsCard(entries: List<HeardEntry>, currentKey: String?, onViewAll: (() -> Unit)?, onPlay: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerHigh, contentColor = scheme.onSurface) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("常听歌曲", Modifier.weight(1f).padding(vertical = 8.dp),
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = scheme.onSurfaceVariant)
                onViewAll?.let { TextButton(onClick = it, shapes = ButtonDefaults.shapes()) { Text("查看全部") } }
            }
            entries.forEachIndexed { index, entry ->
                // Tapping a row starts playback, so the sounding track has to stay visible here.
                val active = entry.song.key == currentKey
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(16.dp))
                    .then(if (active) Modifier.background(scheme.primaryContainer) else Modifier)
                    .clickable { onPlay(index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${index + 1}", style = MaterialTheme.typography.labelLarge,
                        color = if (active) scheme.primary else scheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
                    Artwork(entry.song.cover, Modifier.size(40.dp)
                        .clip(if (active) CircleShape else RoundedCornerShape(12.dp)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.song.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (active) scheme.onPrimaryContainer else scheme.onSurface,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold)
                        Text(entry.song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (active) scheme.onPrimaryContainer.copy(alpha = .8f) else scheme.onSurfaceVariant)
                    }
                    Text("${entry.plays} 次", style = MaterialTheme.typography.labelMedium,
                        color = if (active) scheme.onPrimaryContainer.copy(alpha = .8f) else scheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun weekdayLabel(date: LocalDate): String = "一二三四五六日"[date.dayOfWeek.value - 1].toString()

@Composable
internal fun ListeningDayChart(days: List<ListeningDay>, labelled: Boolean = true, barHeight: Dp = 84.dp) {
    if (days.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    var selectedDate by rememberSaveable(days.first().date.toString(), days.last().date.toString()) {
        mutableStateOf(days.last().date.toString())
    }
    val selected = days.firstOrNull { it.date.toString() == selectedDate } ?: days.last()
    val max = days.maxOf { it.milliseconds }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${selected.date.monthValue}月${selected.date.dayOfMonth}日 · 周${weekdayLabel(selected.date)}",
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            Text(listeningDurationLabel(selected.milliseconds), style = MaterialTheme.typography.titleMedium,
                color = scheme.primary, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (labelled) 8.dp else 2.dp)) {
            days.forEach { day ->
                val chosen = day.date == selected.date
                val fraction = if (max > 0) (day.milliseconds.toFloat() / max).coerceIn(0f, 1f) else 0f
                Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .selectable(selected = chosen, role = Role.RadioButton,
                        onClick = { selectedDate = day.date.toString() })
                    .semantics { contentDescription = "${day.date}，${listeningDurationLabel(day.milliseconds)}" },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(barHeight), contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.fillMaxWidth().height((barHeight * fraction).coerceAtLeast(4.dp))
                            .clip(CircleShape).background(if (chosen) scheme.primary else scheme.primary.copy(alpha = .26f)))
                    }
                    if (labelled) {
                        Spacer(Modifier.height(6.dp))
                        Text(if (day.date == days.last().date) "今" else weekdayLabel(day.date),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (chosen) scheme.primary else scheme.onSurfaceVariant,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}
