package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.PortfolioGoals
import com.mipatrimonio.app.data.sync.PortfolioMilestone
import com.mipatrimonio.app.data.sync.WealthTarget
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalCoroutinesApi::class)
internal class WealthTargetViewModel(settings: SettingsRepository, goals: PortfolioGoals) : ViewModel() {
    val target = settings.settings.map { it.investmentProfile }.distinctUntilChanged()
        .flatMapLatest { it?.let(goals::observeTarget) ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

internal data class TargetProgress(
    val label: String?,
    val amountMinor: Long,
    val fraction: BigDecimal,
    val remainingMinor: Long?,
)

internal fun targetProgress(
    target: WealthTarget?, netWorth: Long, milestones: List<PortfolioMilestone>,
): TargetProgress? {
    val own = target?.takeIf { it.active && (it.amountMinor ?: 0L) > maxOf(0L, netWorth) }
    val amount = own?.amountMinor ?: milestones.firstOrNull { it.amountMinor > maxOf(0L, netWorth) }?.amountMinor
        ?: return null
    val fraction = netWorth.coerceAtLeast(0L).toBigDecimal().divide(amount.toBigDecimal(), 8, RoundingMode.HALF_EVEN)
    val remaining = runCatching { Math.subtractExact(amount, netWorth) }.getOrNull()
    return TargetProgress(own?.label, amount, fraction, remaining)
}
