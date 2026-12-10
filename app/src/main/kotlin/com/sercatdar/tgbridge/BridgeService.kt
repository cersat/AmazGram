package com.sercatdar.tgbridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Держит соединение с Telegram (через TdSession) и HTTP-сервер (через BridgeHttpServer)
 * живыми, пока включён телефон, независимо от того, открыт ли экран приложения.
 */
class BridgeService : Service() {

	companion object {
		const val CHANNEL_ID = "tgbridge_running"
		const val NOTIF_ID = 1
		const val PREFS = "tgbridge"

		// последнее известное состояние авторизации — читает MainActivity, чтобы
		// нарисовать нужный экран (номер / код / пароль / готово), не дублируя сессию
		var lastAuthState: String = "starting"
		var lastError: String? = null

		// ссылка на живую TdSession, чтобы MainActivity могла отправить туда номер/код/пароль,
		// не запуская вторую параллельную сессию TDLib
		var activeSession: TdSession? = null

		@Volatile private var instance: BridgeService? = null

		/**
		 * На время звонка сервис объявляет себя ещё и службой телефонного звонка с микрофоном —
		 * без этого Android 11+ не отдаёт микрофон приложению в фоне. Если система отказала
		 * (нет разрешения и т.п.), остаёмся в обычном режиме: звонок всё равно попробует пойти.
		 */
		fun setCallMode(on: Boolean) {
			instance?.applyCallMode(on)
		}
	}

	private fun applyCallMode(on: Boolean) {
		try {
			var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
			if (on) {
				if (Build.VERSION.SDK_INT >= 29) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
				if (Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
			}
			ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(currentText()), type)
		} catch (e: Exception) {
			DiagLog.add("Режим звонка сервиса (${if (on) "вкл" else "выкл"}): ${e.javaClass.simpleName}: ${e.message}")
			if (on) {
				// запасной вариант: только обычный тип, чтобы сервис не упал
				try {
					ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(currentText()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
				} catch (e2: Exception) {
					DiagLog.add("Откат типа сервиса: ${e2.message}")
				}
			}
		}
	}

	private lateinit var prefs: SharedPreferences
	private lateinit var session: TdSession
	private var httpServer: BridgeHttpServer? = null
	private lateinit var calls: CallManager
	private val scope = CoroutineScope(Dispatchers.IO + Job())

	override fun onCreate() {
		super.onCreate()
		prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
		createChannel()
		ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Запуск..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
		instance = this

		val notifier = Notifier(applicationContext, prefs)
		calls = CallManager(applicationContext, scope)
		session = TdSession(
			applicationContext, prefs,
			onAuthState = { state ->
				lastAuthState = state
				updateNotification()
			},
			onIncoming = { chatId, title, from, text, unread -> notifier.post(chatId, title, from, text, unread) },
			onChatRead = { chatId -> notifier.clear(chatId) },
			onCallUpdate = { call -> calls.onTdCall(call) },
			onCallSignaling = { id, data -> calls.onTdSignaling(id, data) }
		)
		calls.attach(session)
		activeSession = session
		session.start(scope)

		val token = prefs.getString("token", null)
		if (token.isNullOrBlank()) {
			lastError = "Токен не задан — открой приложение и введи его"
		} else {
			httpServer = BridgeHttpServer(8787, token, session, calls)
			try {
				httpServer?.start()
			} catch (e: Exception) {
				lastError = "Не удалось поднять сервер на 8787: ${e.message}"
			}
		}
	}

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		// перечитываем токен на случай, если его только что сохранили в настройках,
		// и (пере)поднимаем HTTP-сервер, если он ещё не запущен
		val token = prefs.getString("token", null)
		if (!token.isNullOrBlank() && httpServer == null) {
			httpServer = BridgeHttpServer(8787, token, session, calls)
			try {
				httpServer?.start()
				lastError = null
			} catch (e: Exception) {
				lastError = "Не удалось поднять сервер на 8787: ${e.message}"
			}
		}
		return START_STICKY
	}

	override fun onDestroy() {
		httpServer?.stop()
		calls.release()
		session.close()
		activeSession = null
		instance = null
		super.onDestroy()
	}

	override fun onBind(intent: Intent?): IBinder? = null

	private fun createChannel() {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			val channel = NotificationChannel(
				CHANNEL_ID, "TG Bridge",
				NotificationManager.IMPORTANCE_LOW
			)
			channel.description = "Держит соединение с Telegram для часов"
			val manager = getSystemService(NotificationManager::class.java)
			manager.createNotificationChannel(channel)
		}
	}

	private fun buildNotification(text: String): Notification {
		return NotificationCompat.Builder(this, CHANNEL_ID)
			.setContentTitle("TG Bridge")
			.setContentText(text)
			.setSmallIcon(android.R.drawable.stat_notify_sync)
			.setOngoing(true)
			.setPriority(NotificationCompat.PRIORITY_LOW)
			.build()
	}

	private fun currentText(): String = when (lastAuthState) {
		"ready" -> "Подключено · порт 8787"
		"wait_phone" -> "Нужен номер телефона — открой приложение"
		"wait_code" -> "Нужен код подтверждения — открой приложение"
		"wait_password" -> "Нужен пароль (2FA) — открой приложение"
		"closed" -> "Отключено"
		else -> "Подключение..."
	}

	private fun updateNotification() {
		val manager = getSystemService(NotificationManager::class.java)
		manager.notify(NOTIF_ID, buildNotification(currentText()))
	}
}
