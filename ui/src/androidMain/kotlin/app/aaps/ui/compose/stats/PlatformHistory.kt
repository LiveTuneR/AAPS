package app.aaps.ui.compose.stats

import android.content.Context
import androidx.compose.runtime.Composable
import app.aaps.core.data.model.GV
import app.aaps.ui.compose.stats.viewmodels.StatsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

@Composable
internal actual fun PlatformHistory(viewModel: StatsViewModel) {
    CarbReviewCard(viewModel)
    DailyProfileCard(viewModel)
    LumiHistoryCard(viewModel)
    TelemetryExportCard()
}

private suspend fun StatsViewModel.reviewReadings(archive: Context?, start: Long, end: Long): List<GV> {
    if (archive == null) return persistenceLayer.getBgReadingsDataFromTimeToTime(start, end, ascending = true)
    val existing = persistenceLayer.getRecordedMinutesForReview(start - 86_400_000L, end + 86_400_000L)
    return HistoryArchive.forReview(archive, existing, start, end)
}

internal suspend fun StatsViewModel.loadDailyProfile(archive: Context?): DailyProfile = withContext(Dispatchers.IO) {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(dateUtil.now()).atZone(zone).toLocalDate()
    val start = today.minusDays(14).atStartOfDay(zone).toInstant().toEpochMilli()
    val end = today.atStartOfDay(zone).toInstant().toEpochMilli() - 1
    dailyProfile(today, zone, reviewReadings(archive, start, end))
}

internal suspend fun StatsViewModel.loadCarbReview(archive: Context?, days: Int): CarbReview = withContext(Dispatchers.IO) {
    val now = dateUtil.now()
    require(days == 4 || days == 7 || days == 14)
    val from = now - days * 86_400_000L
    carbReview(
        now,
        persistenceLayer.getCarbsFromTimeNotExpanded(from, ascending = false),
        persistenceLayer.getBolusesFromTimeToTime(from - BOLUS_MARGIN, now, ascending = true),
        reviewReadings(archive, from - 300_000L, now),
        start = from
    )
}
