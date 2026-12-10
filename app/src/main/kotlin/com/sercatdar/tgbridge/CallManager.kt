package com.sercatdar.tgbridge

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import io.github.pytgcalls.ConnectionChangeCallback
import io.github.pytgcalls.ConnectionState
import io.github.pytgcalls.NTgCalls
import io.github.pytgcalls.SignalingDataCallback
import io.github.pytgcalls.media.AudioDescription
import io.github.pytgcalls.media.MediaDescription
import io.github.pytgcalls.media.MediaSource
import io.github.pytgcalls.media.StreamMode
import io.github.pytgcalls.p2p.RTCServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Голосовые звонки Telegram. Сигналинг ведёт TDLib (TdSession), звук — ntgcalls. Мини-приложения
 * Zepp не умеют передавать звук в реальном времени, поэтому звонок целиком живёт на телефоне, а
 * часы работают как Bluetooth-гарнитура (Zepp > устройство > Bluetooth-звонки) и пультом:
 * экран звонка на часах просто опрашивает /call и шлёт команды.
 *
 * Все изменения состояния идут под одним замком [lock]; тяжёлые вызовы ntgcalls — в отдельном
 * одиночном потоке [ntExec], потому что они блокирующие.
 */
class CallManager(
	private val context: Context,
	private val scope: CoroutineScope
) {

	enum class Phase { IDLE, OUTGOING, INCOMING, CONNECTING, ACTIVE, ENDED }

	companion object {
		const val CH_RING = "tgbridge_call_ring"
		const val CH_CALL = "tgbridge_call"
		const val NOTIF_ID = 2
		const val ACTION_ANSWER = "com.sercatdar.tgbridge.CALL_ANSWER"
		const val ACTION_HANGUP = "com.sercatdar.tgbridge.CALL_HANGUP"
		private const val ENDED_KEEP_MS = 5000L
		private const val SAMPLE_RATE = 48000

		@Volatile var instance: CallManager? = null

		fun hasMic(context: Context): Boolean =
			ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
	}

	private val lock = Any()
	private val ntExec = Executors.newSingleThreadExecutor { r -> Thread(r, "tgbridge-ntgcalls") }
	private val notifications = context.getSystemService(NotificationManager::class.java)
	private val audio = context.getSystemService(AudioManager::class.java)
	private val telecom = CallTelecom(context)
	private lateinit var session: TdSession
	private var ntgcalls: NTgCalls? = null

	// --- состояние звонка (всё под lock) ---
	private var phase = Phase.IDLE
	private var tdId = 0
	private var userId = 0L
	private var peerName = ""
	private var outgoing = false
	private var activeSince = 0L
	private var endedAt = 0L
	private var muted = false
	private var route = "?"
	private var text = ""
	private var mediaStarted = false
	private var mediaReady = false
	private var telecomActivated = false
	@Volatile private var audioFallback = false
	private val pendingSignals = ArrayList<ByteArray>()

	init {
		instance = this
		createChannels()
		telecom.ensureRegistered()
	}

	fun attach(s: TdSession) {
		session = s
	}

	fun release() {
		synchronized(lock) {
			if (phase != Phase.IDLE && phase != Phase.ENDED) {
				val id = tdId
				scope.launch { try { session.discardCall(id, false, 0) } catch (e: Exception) { } }
			}
		}
		stopMedia(userId)
		restoreAudio()
		cancelNotification()
		instance = null
		ntExec.shutdown()
	}

	// ============================== вызовы с часов (HTTP) ==============================

	fun snapshot(): JSONObject = synchronized(lock) {
		expireEnded()
		JSONObject().apply {
			put("ok", true)
			put("id", tdId)
			put("state", phase.name.lowercase())
			put("name", peerName)
			put("user", userId)
			put("seconds", if (phase == Phase.ACTIVE) (System.currentTimeMillis() - activeSince) / 1000 else 0)
			put("muted", muted)
			put("route", route)
			put("text", text)
		}
	}

	suspend fun start(uid: Long): JSONObject {
		if (!hasMic(context)) return fail("Нет доступа к микрофону — открой TG Bridge, раздел «Звонки»")
		synchronized(lock) {
			expireEnded()
			if (phase != Phase.IDLE && phase != Phase.ENDED) return fail("Уже идёт звонок")
			resetLocked()
			phase = Phase.OUTGOING
			userId = uid
			outgoing = true
			peerName = "…"
		}
		val protocol = try {
			tdProtocol()
		} catch (e: Throwable) {
			finish("Не загрузилась библиотека звонков: ${e.message}")
			return fail("Не загрузилась библиотека звонков")
		}
		val name = session.userName(uid)
		synchronized(lock) { peerName = name }
		telecom.requestOutgoing(uid)
		postNotification()
		try {
			val id = session.createCall(uid, protocol)
			val cancelled = synchronized(lock) {
				if (tdId == id) false
				else if (phase == Phase.OUTGOING && tdId == 0) { tdId = id; false }
				else true
			}
			// пока звонок создавался, его успели отменить — гасим уже созданный на стороне Telegram
			if (cancelled) {
				try { session.discardCall(id, false, 0) } catch (e: Exception) { }
				return snapshot()
			}
		} catch (e: Exception) {
			val msg = e.message ?: "не удалось позвонить"
			finish(msg)
			return fail(msg)
		}
		return snapshot()
	}

	suspend fun accept(): JSONObject {
		val id: Int
		synchronized(lock) {
			if (phase != Phase.INCOMING) return fail("Нет входящего звонка")
			if (!hasMic(context)) return fail("Нет доступа к микрофону — открой TG Bridge, раздел «Звонки»")
			id = tdId
		}
		try {
			session.acceptCall(id, tdProtocol())
		} catch (e: Throwable) {
			val msg = e.message ?: "не удалось принять"
			finish(msg)
			return fail(msg)
		}
		synchronized(lock) {
			if (phase == Phase.INCOMING) {
				phase = Phase.CONNECTING
				text = ""
			}
		}
		onConnecting()
		postNotification()
		return snapshot()
	}

	/** Отбой: отклонить входящий, отменить исходящий, завершить идущий. */
	suspend fun end(): JSONObject {
		val id: Int
		val secs: Int
		val label: String
		synchronized(lock) {
			if (phase == Phase.IDLE || phase == Phase.ENDED) return snapshot()
			id = tdId
			secs = durationLocked()
			label = when (phase) {
				Phase.INCOMING -> "Отклонён"
				Phase.OUTGOING -> "Отменён"
				else -> "Завершён"
			}
		}
		if (id != 0) {
			try { session.discardCall(id, false, secs) } catch (e: Exception) { DiagLog.add("discardCall: ${e.message}") }
		}
		finish(label)
		return snapshot()
	}

	fun setMuted(value: Boolean): JSONObject {
		val u: Long
		synchronized(lock) {
			if (phase != Phase.ACTIVE && phase != Phase.CONNECTING) return fail("Нет активного звонка")
			muted = value
			u = userId
		}
		ntExec.execute {
			try {
				val nt = ntgcalls ?: return@execute
				if (value) nt.mute(u) else nt.unmute(u)
			} catch (e: Throwable) {
				DiagLog.add("mute: ${e.message}")
			}
		}
		return snapshot()
	}

	/** where: "bt" (часы/гарнитура), "speaker", "earpiece". */
	fun setRoute(where: String): JSONObject {
		synchronized(lock) {
			if (phase != Phase.ACTIVE && phase != Phase.CONNECTING) return fail("Нет активного звонка")
		}
		if (audioFallback) applyFallbackRoute(where) else telecom.setRoute(where)
		return snapshot()
	}

	// вызовы из Telecom / уведомления (без корутин у вызывающего)
	fun acceptAsync() { scope.launch { accept() } }
	fun endAsync() { scope.launch { end() } }
	fun onTelecomMute(value: Boolean) { if (value != muted) setMuted(value) }
	fun onTelecomRoute(name: String) { synchronized(lock) { route = name } }
	fun isLive(): Boolean = synchronized(lock) { phase != Phase.IDLE && phase != Phase.ENDED }
	fun peerNameNow(): String = synchronized(lock) { peerName }
	fun phaseNow(): Phase = synchronized(lock) { phase }

	// ============================== события TDLib ==============================

	fun onTdCall(call: TdApi.Call) {
		var newIncoming = false
		var busyDecline = false
		var startMediaWith: TdApi.CallStateReady? = null
		var connecting = false
		var finishText: String? = null
		synchronized(lock) {
			expireEnded()
			val mine = tdId != 0 && call.id == tdId
			val adopt = !mine && phase == Phase.OUTGOING && tdId == 0 && call.isOutgoing && call.userId == userId
			if (!mine && !adopt) {
				if (!call.isOutgoing && call.state is TdApi.CallStatePending) {
					if (phase == Phase.IDLE || phase == Phase.ENDED) {
						resetLocked()
						phase = Phase.INCOMING
						tdId = call.id
						userId = call.userId
						outgoing = false
						peerName = "…"
						newIncoming = true
					} else {
						busyDecline = true
					}
				}
			} else {
				if (adopt) tdId = call.id
				if (phase == Phase.ENDED) return
				when (val st = call.state) {
					is TdApi.CallStatePending -> {}
					is TdApi.CallStateExchangingKeys -> {
						if (phase == Phase.OUTGOING || phase == Phase.INCOMING) phase = Phase.CONNECTING
						connecting = true
					}
					is TdApi.CallStateReady -> {
						if (phase == Phase.OUTGOING || phase == Phase.INCOMING) phase = Phase.CONNECTING
						connecting = true
						if (!mediaStarted) {
							mediaStarted = true
							startMediaWith = st
						}
					}
					is TdApi.CallStateHangingUp -> {}
					is TdApi.CallStateDiscarded -> {
						finishText = when (st.reason) {
							is TdApi.CallDiscardReasonMissed -> if (outgoing) "Не ответил" else "Пропущен"
							is TdApi.CallDiscardReasonDeclined -> if (outgoing) "Занято или отклонён" else "Отклонён"
							is TdApi.CallDiscardReasonDisconnected -> "Нет связи"
							else -> "Завершён"
						}
					}
					is TdApi.CallStateError -> {
						finishText = st.error.message.ifBlank { "Ошибка звонка" }
					}
					else -> {}
				}
			}
		}
		if (busyDecline) {
			scope.launch { try { session.discardCall(call.id, false, 0) } catch (e: Exception) { } }
			return
		}
		if (newIncoming) {
			val uid = call.userId
			telecom.requestIncoming(uid)
			postNotification()
			scope.launch {
				val name = session.userName(uid)
				synchronized(lock) { if (userId == uid && phase == Phase.INCOMING) peerName = name }
				postNotification()
			}
		}
		if (connecting) onConnecting()
		startMediaWith?.let { launchMedia(call, it) }
		if (finishText != null) finish(finishText!!)
	}

	fun onTdSignaling(callId: Int, data: ByteArray) {
		val u: Long
		synchronized(lock) {
			if (callId != tdId || tdId == 0) return
			if (!mediaReady) {
				pendingSignals.add(data)
				return
			}
			u = userId
		}
		ntExec.execute {
			try { ntgcalls?.sendSignalingData(u, data) } catch (e: Throwable) { DiagLog.add("signaling in: ${e.message}") }
		}
	}

	// ============================== звук (ntgcalls) ==============================

	private fun tdProtocol(): TdApi.CallProtocol {
		val p = NTgCalls.getProtocol()
		return TdApi.CallProtocol(p.udp_p2p, p.udp_reflector, p.min_layer, p.max_layer, p.library_versions.toTypedArray())
	}

	private fun nt(): NTgCalls {
		ntgcalls?.let { return it }
		val created = NTgCalls()
		created.onSignalingData(SignalingDataCallback { _, data ->
			val id: Int
			synchronized(lock) { id = tdId }
			if (id != 0) scope.launch {
				try { session.sendCallSignaling(id, data) } catch (e: Exception) { DiagLog.add("signaling out: ${e.message}") }
			}
		})
		created.onConnectionChange(ConnectionChangeCallback { _, info -> onConnection(info.state) })
		ntgcalls = created
		return created
	}

	private fun launchMedia(call: TdApi.Call, ready: TdApi.CallStateReady) {
		val uid = call.userId
		val isOutgoing = call.isOutgoing
		ntExec.execute {
			try {
				// маршрут звука должен быть готов до того, как Oboe откроет микрофон
				if (!telecom.hasConnection()) startAudioFallback()
				val n = nt()
				n.createP2pCall(uid)
				n.skipExchange(uid, ready.encryptionKey, isOutgoing)

				val devices = NTgCalls.getMediaDevices()
				val micName = devices.microphone.firstOrNull()?.name ?: "default"
				val spkName = devices.speaker.firstOrNull()?.name ?: "default"
				n.setStreamSources(uid, StreamMode.CAPTURE,
					MediaDescription(AudioDescription(MediaSource.DEVICE, SAMPLE_RATE, 1, micName, false), null, null, null))
				n.setStreamSources(uid, StreamMode.PLAYBACK,
					MediaDescription(null, AudioDescription(MediaSource.DEVICE, SAMPLE_RATE, 1, spkName, false), null, null))

				val servers = ready.servers.mapNotNull { sv ->
					when (val t = sv.type) {
						is TdApi.CallServerTypeTelegramReflector ->
							RTCServer(sv.id, sv.ipAddress, sv.ipv6Address, sv.port, null, null, false, false, t.isTcp, t.peerTag)
						is TdApi.CallServerTypeWebrtc ->
							RTCServer(sv.id, sv.ipAddress, sv.ipv6Address, sv.port, t.username, t.password, t.supportsTurn, t.supportsStun, false, null)
						else -> null
					}
				}
				n.connectP2p(uid, servers, ready.protocol.libraryVersions.toList(), ready.allowP2p, ready.customParameters)

				// то, что собеседник успел прислать до готовности ntgcalls, теперь можно отдать
				val early: List<ByteArray>
				synchronized(lock) {
					early = ArrayList(pendingSignals)
					pendingSignals.clear()
					mediaReady = true
				}
				for (d in early) n.sendSignalingData(uid, d)
				val wasMuted = synchronized(lock) { muted }
				if (wasMuted) n.mute(uid)
			} catch (e: Throwable) {
				DiagLog.add("startMedia: ${e.javaClass.simpleName}: ${e.message}")
				scope.launch { abort("Не удалось запустить звук: ${e.message ?: e.javaClass.simpleName}") }
			}
		}
	}

	private fun stopMedia(uid: Long) {
		ntExec.execute {
			try { ntgcalls?.stop(uid) } catch (e: Throwable) { /* уже остановлен */ }
		}
	}

	private fun onConnection(state: ConnectionState) {
		DiagLog.add("ntgcalls: $state")
		when (state) {
			ConnectionState.CONNECTED -> {
				var changed = false
				synchronized(lock) {
					if (phase == Phase.CONNECTING) {
						phase = Phase.ACTIVE
						activeSince = System.currentTimeMillis()
						changed = true
					}
				}
				if (changed) postNotification()
			}
			ConnectionState.FAILED, ConnectionState.TIMEOUT ->
				scope.launch { abort(if (state == ConnectionState.TIMEOUT) "Нет связи (таймаут)" else "Не удалось соединиться") }
			ConnectionState.CLOSED -> {
				if (isLive()) scope.launch { abort("Соединение закрыто") }
			}
			else -> {}
		}
	}

	/** Аварийный отбой со стороны моста: говорим TDLib, что связь потеряна, и закрываем звонок. */
	private suspend fun abort(why: String) {
		val id: Int
		val secs: Int
		synchronized(lock) {
			if (phase == Phase.IDLE || phase == Phase.ENDED) return
			id = tdId
			secs = durationLocked()
		}
		if (id != 0) {
			try { session.discardCall(id, true, secs) } catch (e: Exception) { DiagLog.add("abort discard: ${e.message}") }
		}
		finish(why)
	}

	// ============================== завершение и служебное ==============================

	private fun finish(why: String) {
		val uid: Long
		synchronized(lock) {
			if (phase == Phase.ENDED) return
			uid = userId
			phase = Phase.ENDED
			text = why
			endedAt = System.currentTimeMillis()
			mediaReady = false
			pendingSignals.clear()
		}
		stopMedia(uid)
		telecom.end()
		restoreAudio()
		BridgeService.setCallMode(false)
		cancelNotification()
		val stamp = endedAt
		scope.launch {
			delay(ENDED_KEEP_MS + 200)
			synchronized(lock) { if (phase == Phase.ENDED && endedAt == stamp) { phase = Phase.IDLE } }
		}
	}

	private fun onConnecting() {
		// первый переход в CONNECTING: включаем режим звонка в системе и Telecom
		val first: Boolean
		synchronized(lock) {
			first = !telecomActivated
			telecomActivated = true
		}
		if (first) {
			BridgeService.setCallMode(true)
			telecom.markActive()
		}
		postNotification()
	}

	private fun expireEnded() {
		if (phase == Phase.ENDED && System.currentTimeMillis() - endedAt > ENDED_KEEP_MS) phase = Phase.IDLE
	}

	private fun resetLocked() {
		tdId = 0
		userId = 0
		peerName = ""
		outgoing = false
		activeSince = 0
		muted = false
		route = "?"
		text = ""
		mediaStarted = false
		mediaReady = false
		telecomActivated = false
		pendingSignals.clear()
	}

	private fun durationLocked(): Int =
		if (phase == Phase.ACTIVE && activeSince > 0) ((System.currentTimeMillis() - activeSince) / 1000).toInt() else 0

	private fun fail(msg: String): JSONObject = JSONObject().apply { put("ok", false); put("error", msg) }

	// --- запасной путь звука, если Telecom не поднял соединение ---

	private fun startAudioFallback() {
		audioFallback = true
		try {
			audio.mode = AudioManager.MODE_IN_COMMUNICATION
			route = "?"
			applyFallbackRoute("bt")
		} catch (e: Throwable) {
			DiagLog.add("audio fallback: ${e.message}")
		}
	}

	private fun applyFallbackRoute(where: String) {
		try {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
				val wanted = when (where) {
					"speaker" -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
					"earpiece" -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
					else -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
				}
				val dev = audio.availableCommunicationDevices.firstOrNull { it.type == wanted }
				if (dev != null && audio.setCommunicationDevice(dev)) {
					synchronized(lock) { route = where }
				}
			} else {
				@Suppress("DEPRECATION")
				if (where == "bt") {
					audio.startBluetoothSco()
					audio.isBluetoothScoOn = true
				} else {
					audio.stopBluetoothSco()
					audio.isBluetoothScoOn = false
					audio.isSpeakerphoneOn = where == "speaker"
				}
				synchronized(lock) { route = where }
			}
		} catch (e: Throwable) {
			DiagLog.add("fallback route: ${e.message}")
		}
	}

	private fun restoreAudio() {
		if (!audioFallback) return
		audioFallback = false
		try {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.clearCommunicationDevice()
			@Suppress("DEPRECATION")
			if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
				audio.stopBluetoothSco()
				audio.isBluetoothScoOn = false
				audio.isSpeakerphoneOn = false
			}
			audio.mode = AudioManager.MODE_NORMAL
		} catch (e: Throwable) {
			DiagLog.add("restore audio: ${e.message}")
		}
	}

	// ============================== уведомления ==============================

	private fun createChannels() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
		val ring = NotificationChannel(CH_RING, "Входящие звонки Telegram", NotificationManager.IMPORTANCE_HIGH)
		ring.description = "Входящий звонок; Zepp показывает его и на часах"
		ring.setSound(
			RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
			AudioAttributes.Builder()
				.setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
				.setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
				.build()
		)
		ring.enableVibration(true)
		notifications.createNotificationChannel(ring)
		val call = NotificationChannel(CH_CALL, "Идущий звонок", NotificationManager.IMPORTANCE_LOW)
		call.description = "Показывает звонок, пока он идёт"
		notifications.createNotificationChannel(call)
	}

	private fun actionIntent(action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
		context, code,
		Intent(context, CallActionReceiver::class.java).setAction(action),
		PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
	)

	fun buildNotification(): Notification? {
		val p: Phase
		val name: String
		val txt: String
		synchronized(lock) {
			p = phase
			name = peerName.ifBlank { "Telegram" }
			txt = when (phase) {
				Phase.INCOMING -> "Входящий звонок"
				Phase.OUTGOING -> "Вызываем…"
				Phase.CONNECTING -> "Соединение…"
				Phase.ACTIVE -> "Идёт разговор"
				else -> ""
			}
		}
		if (p == Phase.IDLE || p == Phase.ENDED) return null
		val open = PendingIntent.getActivity(
			context, 20, Intent(context, MainActivity::class.java),
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
		)
		val answer = actionIntent(ACTION_ANSWER, 21)
		val hangup = actionIntent(ACTION_HANGUP, 22)
		val person = Person.Builder().setName(name).setImportant(true).build()

		if (p == Phase.INCOMING) {
			try {
				val b = NotificationCompat.Builder(context, CH_RING)
					.setSmallIcon(android.R.drawable.sym_action_call)
					.setContentTitle(name)
					.setContentText(txt)
					.setCategory(NotificationCompat.CATEGORY_CALL)
					.setPriority(NotificationCompat.PRIORITY_MAX)
					.setOngoing(true)
					.setContentIntent(open)
					.setFullScreenIntent(open, true)
					.setStyle(NotificationCompat.CallStyle.forIncomingCall(person, hangup, answer))
				val n = b.build()
				n.flags = n.flags or Notification.FLAG_INSISTENT
				return n
			} catch (e: Exception) {
				DiagLog.add("CallStyle: ${e.message}")
				return NotificationCompat.Builder(context, CH_RING)
					.setSmallIcon(android.R.drawable.sym_action_call)
					.setContentTitle(name)
					.setContentText(txt)
					.setCategory(NotificationCompat.CATEGORY_CALL)
					.setPriority(NotificationCompat.PRIORITY_MAX)
					.setOngoing(true)
					.setContentIntent(open)
					.setFullScreenIntent(open, true)
					.addAction(0, "Принять", answer)
					.addAction(0, "Отклонить", hangup)
					.build()
			}
		}
		return NotificationCompat.Builder(context, CH_CALL)
			.setSmallIcon(android.R.drawable.sym_action_call)
			.setContentTitle(name)
			.setContentText(txt)
			.setCategory(NotificationCompat.CATEGORY_CALL)
			.setOngoing(true)
			.setOnlyAlertOnce(true)
			.setUsesChronometer(p == Phase.ACTIVE)
			.setContentIntent(open)
			.addAction(0, "Завершить", hangup)
			.build()
	}

	fun postNotification() {
		try {
			val n = buildNotification()
			if (n == null) cancelNotification() else notifications.notify(NOTIF_ID, n)
		} catch (e: Exception) {
			DiagLog.add("call notification: ${e.message}")
		}
	}

	private fun cancelNotification() {
		notifications.cancel(NOTIF_ID)
	}
}
