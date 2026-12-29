package com.mipatrimonio.app.data.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mipatrimonio.app.MainActivity
import com.mipatrimonio.app.MiPatrimonioApplication
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.domain.calc.RecurringGenerator
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

class RecurringGenerationWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = runCatching {
        val container = (applicationContext as MiPatrimonioApplication).container
        container.recurring.generatePending(RecurringRepository.generationLimit(LocalDate.now()))
        container.recurringReminderScheduler.scheduleAll()
    }.fold(onSuccess = { Result.success() }, onFailure = { Result.retry() })
}

class RecurringReminderWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    @SuppressLint("MissingPermission")
    override suspend fun doWork(): Result {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return Result.success()

        val ruleId = inputData.getString(KEY_RULE_ID) ?: return Result.failure()
        val title = inputData.getString(KEY_TITLE).orEmpty()
        val body = inputData.getString(KEY_BODY).orEmpty()
        val intent = Intent(applicationContext, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            ruleId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(
            (ruleId + inputData.getLong(KEY_DATE, 0L)).hashCode(),
            notification,
        )
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "recurring_reminders"
        const val KEY_RULE_ID = "rule_id"
        const val KEY_DATE = "date"
        const val KEY_TITLE = "title"
        const val KEY_BODY = "body"
    }
}

internal inline fun <T> Iterable<T>.forEachReminder(action: (T) -> Unit) {
    for (item in this) {
        try {
            action(item)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            continue
        }
    }
}

internal fun reminderOccurrences(rule: RecurringRule, today: LocalDate): List<LocalDate> {
    if (rule.archived || rule.periodQuantity <= 0) return emptyList()
    val reminder = RecurringGenerator.reminderDate(today, rule.reminder, rule.reminderCustomDays)
        ?: return emptyList()
    val first = today.plusDays(ChronoUnit.DAYS.between(reminder, today))
    val horizon = if (rule.reminder == ReminderOption.PERSONALIZADO) first.plusDays(62) else today.plusDays(64)
    val last = minOf(horizon, rule.endDate ?: LocalDate.MAX)
    if (last < first || last < rule.startDate) return emptyList()
    val unit = when (rule.periodUnit) {
        RecurringPeriodUnit.DIA -> ChronoUnit.DAYS
        RecurringPeriodUnit.MES -> ChronoUnit.MONTHS
        RecurringPeriodUnit.ANIO -> ChronoUnit.YEARS
    }
    // Saltamos los periodos sin aviso y conservamos el día original al pasar por febrero.
    val period = rule.periodQuantity.toLong()
    val startIndex = unit.between(rule.startDate, first).coerceAtLeast(0) / period
    return generateSequence(startIndex) { it + 1 }
        .map { rule.startDate.plus(it * period, unit) }
        .takeWhile { it <= last }
        .filter { it >= first }
        .toList()
}

class RecurringReminderScheduler(
    private val context: Context,
    private val repository: RecurringRepository,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) {
    private val workManager get() = WorkManager.getInstance(context)

    fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                RecurringReminderWorker.CHANNEL_ID,
                context.getString(R.string.recurring_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = context.getString(R.string.recurring_notification_channel_description) }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    suspend fun scheduleAll() {
        repository.deletedRuleIds().forEachReminder(::cancel)
        repository.rules.first().forEachReminder { schedule(it) }
    }

    fun cancel(ruleId: String) {
        workManager.cancelAllWorkByTag(tag(ruleId))
    }

    suspend fun schedule(rule: RecurringRule) {
        cancel(rule.id)
        if (rule.archived || rule.reminder == ReminderOption.NO) return
        val current = now()
        val today = current.toLocalDate()
        reminderOccurrences(rule, today).forEach { occurrence ->
            val reminderDate = RecurringGenerator.reminderDate(
                occurrence,
                rule.reminder,
                rule.reminderCustomDays,
            ) ?: return@forEach
            if (reminderDate.isBefore(today)) return@forEach
            val preferred = reminderDate.atTime(9, 0).atZone(current.zone)
            val scheduled = if (preferred.isAfter(current)) preferred else current
            val body = rule.description.ifBlank {
                repository.productName(rule.productId)
                    ?: context.getString(R.string.recurring_notification_generic_body)
            }
            val data = Data.Builder()
                .putString(RecurringReminderWorker.KEY_RULE_ID, rule.id)
                .putLong(RecurringReminderWorker.KEY_DATE, occurrence.toEpochDay())
                .putString(RecurringReminderWorker.KEY_TITLE, context.getString(R.string.recurring_notification_title))
                .putString(RecurringReminderWorker.KEY_BODY, body)
                .build()
            val delay = Duration.between(current, scheduled).toMillis().coerceAtLeast(0)
            val request = OneTimeWorkRequestBuilder<RecurringReminderWorker>()
                .setInputData(data)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .addTag(tag(rule.id))
                .build()
            workManager.enqueueUniqueWork(
                "recurring-reminder-${rule.id}-${occurrence.toEpochDay()}",
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }

    companion object {
        private const val PERIODIC_WORK = "recurring-generation-daily"

        fun enqueuePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<RecurringGenerationWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        @SuppressLint("MissingPermission")
        fun notifyFailure(context: Context, rule: RecurringRule, date: LocalDate, reason: String) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) return
            val description = rule.description.ifBlank { context.getString(R.string.recurring_unnamed) }
            val body = context.getString(
                R.string.recurring_generation_failure_body,
                description,
                date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")),
                reason,
            )
            val notification = NotificationCompat.Builder(context, RecurringReminderWorker.CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(context.getString(R.string.recurring_generation_failure_title))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            NotificationManagerCompat.from(context).notify(
                ("recurring-failure-${rule.id}-${date.toEpochDay()}").hashCode(),
                notification,
            )
        }

        private fun tag(ruleId: String) = "recurring-rule-$ruleId"
    }
}
