import { BaseApp } from '@zeppos/zml/base-app'
import { startCallWatcher } from './utils/calls'

App(
	BaseApp({
		globalData: {
			// метка времени последнего успешного отправленного/изменённого сообщения;
			// chat.js сверяет её в своём таймере и обновляется сразу, не дожидаясь автотика
			lastChatChange: 0,
			// жесты: коллбэк регистрируется один раз, страница чата подставляет onSwipe
			gestureRegistered: false,
			onSwipe: null,
			// открыт ли экран звонка: пока открыт, он опрашивает звонок сам
			callPageOpen: false
		},
		onCreate() {
			startCallWatcher()
		},
		onDestroy() {}
	})
)
