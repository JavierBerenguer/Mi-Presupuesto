package com.mipatrimonio.app.ui.wealth

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioSummaryResult
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.MoneyColors
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.portfolio.formatDesktopTime
import com.mipatrimonio.app.ui.portfolio.signedMoney
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal class WealthViewModel(
    private val sync: SyncRepository,
    settings: SettingsRepository,
) : ViewModel() {
    private val refreshing = MutableStateFlow(false)
    private val refreshFailed = MutableStateFlow(false)
    val uiState: StateFlow<WealthState?> = combine(
        sync.portfolioSummary, settings.settings, refreshing, refreshFailed,
    ) { result, config, busy, failed ->
        WealthState(
            summary = (result as? PortfolioSummaryResult.Success)?.summary,
            hidden = config.hideAmounts,
            refreshing = busy,
            failed = failed,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            try {
                refreshFailed.value = false
                sync.synchronize()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                refreshFailed.value = true
            } finally {
                refreshing.value = false
            }
        }
    }
}

internal data class WealthState(
    val summary: PortfolioSummary?,
    val hidden: Boolean,
    val refreshing: Boolean,
    val failed: Boolean,
)

internal class WealthAmounts(val hidden: Boolean, private val placeholder: String) {
    fun money(minor: Long, currency: String = WEALTH_CURRENCY): String =
        if (hidden) placeholder else MoneyMath.format(minor, currency)

    fun signed(minor: Long): String = when {
        hidden -> placeholder
        else -> signedMoney(minor, WEALTH_CURRENCY)
    }
}

@Composable
internal fun WealthPage(
    @StringRes title: Int,
    viewModel: WealthViewModel,
    onConnect: () -> Unit,
    content: @Composable (PortfolioSummary, WealthAmounts) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    WealthContent(title, state, onConnect, viewModel::refresh, content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WealthContent(
    @StringRes title: Int,
    state: WealthState?,
    onConnect: () -> Unit,
    onRefresh: () -> Unit,
    content: @Composable (PortfolioSummary, WealthAmounts) -> Unit,
) {
    val shown = state ?: run { LoadingBox(); return }
    val amounts = WealthAmounts(shown.hidden, stringResource(R.string.common_hidden_amount))
    PullToRefreshBox(
        isRefreshing = shown.refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge,
                )
                shown.summary?.let { WealthNote(desktopCaption(it.generated)) }
            }
            if (shown.failed) WealthNote(stringResource(R.string.wealth_sync_failed))
            if (shown.summary == null) {
                SectionCard {
                    Text(stringResource(R.string.cartera_no_session))
                    Button(onClick = onConnect, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.cartera_connect))
                    }
                }
            } else {
                content(shown.summary, amounts)
            }
        }
    }
}

@Composable
private fun desktopCaption(generated: String): String {
    val formatted = formatDesktopTime(generated)
    val today = formatDesktopTime(LocalDate.now().toString())
    val time = formatted.removePrefix("$today ")
    return if (time != formatted) stringResource(R.string.wealth_desktop_today, time)
    else stringResource(R.string.wealth_desktop, formatted)
}

@Composable
internal fun MissingWealthBlock() {
    SectionCard { Text(stringResource(R.string.wealth_missing_block)) }
}

@Composable
internal fun WealthNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun WealthRows(content: @Composable () -> Unit) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        content()
    }
}

@Composable
internal fun WealthRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    valueNote: String? = null,
    valueNoteColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            note?.let { WealthNote(it) }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.titleMedium, color = valueColor, textAlign = TextAlign.End)
            valueNote?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = valueNoteColor, textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
internal fun amountColor(minor: Long, hidden: Boolean): Color = when {
    hidden || minor == 0L -> MaterialTheme.colorScheme.onSurface
    minor > 0L -> MoneyColors.positive
    else -> MoneyColors.negative
}

@Composable
internal fun monthsLabel(months: BigDecimal): String =
    stringResource(R.string.wealth_months, formatDecimal(months, 1))
