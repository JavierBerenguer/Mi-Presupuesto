package com.mipatrimonio.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.MoneyColors
import com.mipatrimonio.app.ui.portfolio.formatDesktopTime
import com.mipatrimonio.app.ui.portfolio.formatPortfolioPriceTime
import com.mipatrimonio.app.data.prices.PriceRefreshRepository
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
    private val prices: PriceRefreshRepository,
) : ViewModel() {
    private val refreshing = MutableStateFlow(false)
    private val refreshFailure = MutableStateFlow<Int?>(null)
    val uiState: StateFlow<WealthState?> = combine(
        sync.portfolioSummary, settings.settings, refreshing, refreshFailure,
    ) { result, config, busy, failure ->
        WealthState(
            summary = (result as? PortfolioSummaryResult.Success)?.summary,
            hidden = config.hideAmounts,
            localOnly = config.localOnly,
            canEditPortfolio = config.canEditPortfolio,
            error = (result as? PortfolioSummaryResult.Error)?.message?.takeIf { config.localOnly },
            refreshing = busy,
            failed = failure != null,
            failureText = failure ?: R.string.wealth_sync_failed,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            try {
                refreshFailure.value = null
                val result = sync.refreshPortfolio(prices)
                if (result.catalogUnavailable || result.failedProducts > 0) {
                    refreshFailure.value = R.string.local_prices_failed
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                refreshFailure.value = R.string.wealth_sync_failed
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
    val localOnly: Boolean = false,
    val error: String? = null,
    @StringRes val failureText: Int = R.string.wealth_sync_failed,
    val canEditPortfolio: Boolean = localOnly,
) {
    val ownFigures get() = summary?.isOwn ?: localOnly
}

internal class WealthAmounts(state: WealthState, private val placeholder: String) {
    val hidden = state.hidden
    val localOnly = state.localOnly
    val canEditPortfolio = state.canEditPortfolio
    val missingText = if (state.ownFigures) R.string.local_sections_empty else R.string.wealth_missing_block
    fun money(minor: Long, currency: String = Currencies.EUR): String =
        if (hidden) placeholder else MoneyMath.format(minor, currency)

    fun signed(minor: Long): String = when {
        hidden -> placeholder
        else -> signedMoney(minor, Currencies.EUR)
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

@Composable
internal fun WealthContent(
    @StringRes title: Int,
    state: WealthState?,
    onConnect: () -> Unit,
    onRefresh: () -> Unit,
    content: @Composable (PortfolioSummary, WealthAmounts) -> Unit,
) {
    val shown = state ?: run { LoadingBox(); return }
    val amounts = WealthAmounts(shown, stringResource(R.string.common_hidden_amount))
    DesktopDataRefresh(shown.refreshing, onRefresh) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DesktopDataHeader(title, shown.summary)
            if (shown.failed) WealthNote(stringResource(shown.failureText))
            if (shown.error != null) {
                WealthNote(shown.error)
            } else if (shown.summary == null) {
                if (shown.localOnly) MissingWealthBlock(amounts) else DesktopDataUnavailable(onConnect)
            } else {
                content(shown.summary, amounts)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DesktopDataRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(Modifier.fillMaxSize().statusBarsPadding()) { content() }
        return
    }
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
    ) { content() }
}

@Composable
internal fun DesktopDataHeader(@StringRes title: Int, summary: PortfolioSummary?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(title),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
        )
        if (summary?.isOwn == true) {
            summary.localPricesAt?.let {
                WealthNote(stringResource(R.string.cartera_prices_at, formatPortfolioPriceTime(it)))
            }
        } else summary?.let { WealthNote(desktopCaption(it.generated)) }
    }
}

@Composable
internal fun DesktopDataUnavailable(onConnect: () -> Unit) {
    SectionCard {
        Text(stringResource(R.string.cartera_no_session))
        Button(onClick = onConnect, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.cartera_connect))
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
internal fun MissingWealthBlock(amounts: WealthAmounts) {
    SectionCard { Text(stringResource(amounts.missingText)) }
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
            Text(value, style = MaterialTheme.typography.titleMedium, color = valueColor, textAlign = TextAlign.End, softWrap = false)
            valueNote?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = valueNoteColor, textAlign = TextAlign.End, softWrap = false)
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

internal fun signedMoney(amount: Long, currency: String): String =
    (if (amount > 0) "+" else "") + MoneyMath.format(amount, currency)
