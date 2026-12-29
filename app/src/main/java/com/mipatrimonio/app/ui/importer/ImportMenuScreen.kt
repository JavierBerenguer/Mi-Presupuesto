package com.mipatrimonio.app.ui.importer

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.ui.common.LocalOnly
import com.mipatrimonio.app.ui.common.PortfolioEditable
import com.mipatrimonio.app.ui.components.SectionCard

@Composable
internal fun ImportMenuScreen(
    onTradeRepublic: () -> Unit,
    onNeverless: () -> Unit,
    onMyInvestor: () -> Unit,
    onTemplate: () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        SectionCard {
            ImportRow(R.string.import_menu_tr, R.string.import_tr_entry_description, onTradeRepublic)
            if (PortfolioEditable.current) {
                HorizontalDivider()
                ImportRow(R.string.inv_my, R.string.inv_my_description, onMyInvestor)
                HorizontalDivider()
                ImportRow(R.string.inv_template, R.string.inv_template_description, onTemplate)
            }
            if (!LocalOnly.current) {
                HorizontalDivider()
                ImportRow(R.string.import_menu_neverless, R.string.import_menu_neverless_description, onNeverless)
            }
        }
    }
}

@Composable
private fun ImportRow(@StringRes title: Int, @StringRes description: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}
