package com.sercatdar.tgbridge

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.OutcomeReceiver
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager

/**
 * Мост к системному Telecom Android. Звонок Telegram регистрируется как собственный (self-managed)
 * звонок: система переводит звук в режим телефонного разговора и может вести его на Bluetooth-
 * гарнитуру, то есть на часы. Если Telecom по какой-то причине не поднял соединение, CallManager
 * включает запасной путь через AudioManager.
 */
class CallTelecom(private val context: Context) {

	companion object {
		const val ACCOUNT_ID = "tgbridge_calls"
		@Volatile var current: CallConnection? = null
	}

	private val tm: TelecomManager? = context.getSystemService(TelecomManager::class.java)
	val handle = PhoneAccountHandle(ComponentName(context, CallConnectionService::class.java), ACCOUNT_ID)

	fun ensureRegistered(): Boolean {
		return try {
			val account = PhoneAccount.Builder(handle, "Telegram")
				.setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
				.addSupportedUriScheme(PhoneAccount.SCHEME_SIP)
				.build()
			tm?.registerPhoneAccount(account)
			tm != null
		} catch (e: Throwable) {
			DiagLog.add("Telecom: регистрация не удалась: ${e.message}")
			false
		}
	}

	private fun address(userId: Long): Uri = Uri.fromParts(PhoneAccount.SCHEME_SIP, "tg$userId", null)

	fun requestOutgoing(userId: Long): Boolean {
		return try {
			val extras = Bundle().apply { putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle) }
			tm!!.placeCall(address(userId), extras)
			true
		} catch (e: Throwable) {
			DiagLog.add("Telecom: placeCall: ${e.message}")
			false
		}
	}

	fun requestIncoming(userId: Long): Boolean {
		return try {
			val extras = Bundle().apply { putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, address(userId)) }
			tm!!.addNewIncomingCall(handle, extras)
			true
		} catch (e: Throwable) {
			DiagLog.add("Telecom: addNewIncomingCall: ${e.message}")
			false
		}
	}

	fun hasConnection(): Boolean = current != null

	fun markActive() {
		try { current?.setActive() } catch (e: Throwable) { DiagLog.add("Telecom: setActive: ${e.message}") }
	}

	fun end() {
		val c = current ?: return
		current = null
		try {
			c.setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
			c.destroy()
		} catch (e: Throwable) {
			DiagLog.add("Telecom: end: ${e.message}")
		}
	}

	fun setRoute(where: String) {
		current?.requestRoute(where)
	}
}

class CallConnection : Connection() {

	@Volatile private var endpoints: List<CallEndpoint> = emptyList()

	init {
		setConnectionProperties(PROPERTY_SELF_MANAGED)
		setConnectionCapabilities(CAPABILITY_MUTE)
		setAudioModeIsVoip(true)
	}

	override fun onAnswer() {
		CallManager.instance?.acceptAsync()
	}

	override fun onAnswer(videoState: Int) {
		CallManager.instance?.acceptAsync()
	}

	override fun onReject() {
		CallManager.instance?.endAsync()
	}

	override fun onReject(rejectReason: Int) {
		CallManager.instance?.endAsync()
	}

	override fun onReject(replyMessage: String?) {
		CallManager.instance?.endAsync()
	}

	override fun onDisconnect() {
		CallManager.instance?.endAsync()
	}

	override fun onAbort() {
		CallManager.instance?.endAsync()
	}

	override fun onShowIncomingCallUi() {
		// своё уведомление с кнопками CallManager уже показал
		CallManager.instance?.postNotification()
	}

	override fun onMuteStateChanged(isMuted: Boolean) {
		CallManager.instance?.onTelecomMute(isMuted)
	}

	@Deprecated("Deprecated in Java")
	override fun onCallAudioStateChanged(state: CallAudioState?) {
		if (state == null) return
		CallManager.instance?.onTelecomRoute(
			when (state.route) {
				CallAudioState.ROUTE_BLUETOOTH -> "bt"
				CallAudioState.ROUTE_SPEAKER -> "speaker"
				CallAudioState.ROUTE_EARPIECE -> "earpiece"
				CallAudioState.ROUTE_WIRED_HEADSET -> "wired"
				else -> "?"
			}
		)
	}

	override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
		CallManager.instance?.onTelecomRoute(
			when (callEndpoint.endpointType) {
				CallEndpoint.TYPE_BLUETOOTH -> "bt"
				CallEndpoint.TYPE_SPEAKER -> "speaker"
				CallEndpoint.TYPE_EARPIECE -> "earpiece"
				CallEndpoint.TYPE_WIRED_HEADSET -> "wired"
				else -> "?"
			}
		)
	}

	override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
		endpoints = availableEndpoints
	}

	fun requestRoute(where: String) {
		try {
			if (Build.VERSION.SDK_INT >= 34 && endpoints.isNotEmpty()) {
				val wanted = when (where) {
					"speaker" -> CallEndpoint.TYPE_SPEAKER
					"earpiece" -> CallEndpoint.TYPE_EARPIECE
					else -> CallEndpoint.TYPE_BLUETOOTH
				}
				val target = endpoints.firstOrNull { it.endpointType == wanted } ?: return
				requestCallEndpointChange(target, { it.run() }, object : OutcomeReceiver<Void, CallEndpointException> {
					override fun onResult(result: Void?) {}
					override fun onError(error: CallEndpointException) {
						DiagLog.add("Telecom: смена маршрута: ${error.message}")
					}
				})
			} else {
				@Suppress("DEPRECATION")
				setAudioRoute(
					when (where) {
						"speaker" -> CallAudioState.ROUTE_SPEAKER
						"earpiece" -> CallAudioState.ROUTE_EARPIECE
						else -> CallAudioState.ROUTE_BLUETOOTH
					}
				)
			}
		} catch (e: Throwable) {
			DiagLog.add("Telecom: requestRoute: ${e.message}")
		}
	}
}

class CallConnectionService : ConnectionService() {

	private fun make(request: ConnectionRequest?, incoming: Boolean): Connection {
		val mgr = CallManager.instance
		val conn = CallConnection()
		// звонок уже закончился, пока Telecom раскачивался
		if (mgr == null || !mgr.isLive()) {
			conn.setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
			conn.destroy()
			return conn
		}
		request?.address?.let { conn.setAddress(it, TelecomManager.PRESENTATION_ALLOWED) }
		conn.setCallerDisplayName(mgr.peerNameNow(), TelecomManager.PRESENTATION_ALLOWED)
		CallTelecom.current = conn
		if (incoming) conn.setRinging() else conn.setDialing()
		// если к этому моменту звонок уже соединяется — переводим в активный сразу
		val p = mgr.phaseNow()
		if (p == CallManager.Phase.CONNECTING || p == CallManager.Phase.ACTIVE) conn.setActive()
		return conn
	}

	override fun onCreateOutgoingConnection(account: PhoneAccountHandle?, request: ConnectionRequest?): Connection =
		make(request, false)

	override fun onCreateIncomingConnection(account: PhoneAccountHandle?, request: ConnectionRequest?): Connection =
		make(request, true)

	override fun onCreateOutgoingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
		DiagLog.add("Telecom: исходящее соединение не создано, будет запасной звук")
	}

	override fun onCreateIncomingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
		DiagLog.add("Telecom: входящее соединение не создано, будет запасной звук")
	}
}

/** Кнопки «Принять» / «Завершить» в уведомлении о звонке. */
class CallActionReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) {
		val mgr = CallManager.instance ?: return
		when (intent.action) {
			CallManager.ACTION_ANSWER -> mgr.acceptAsync()
			CallManager.ACTION_HANGUP -> mgr.endAsync()
		}
	}
}
