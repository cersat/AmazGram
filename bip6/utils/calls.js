import { push } from '@zos/router'

// Пока приложение открыто, раз в несколько секунд спрашиваем у TG Bridge, нет ли входящего
// звонка, и открываем экран звонка поверх любой страницы. Если приложение закрыто, звонок на
// часах показывает обычное уведомление, которое Zepp пересылает с телефона.
const POLL_MS = 4000
let lastId = 0

export function startCallWatcher() {
	setInterval(() => {
		const g = getApp()._options.globalData
		if (g.callPageOpen || !g.messaging) return
		g.messaging
			.request({ method: 'CALL_STATE', params: {} }, { timeout: 6000 })
			.then((data) => {
				const s = data && data.result
				// один и тот же звонок поднимаем один раз: если человек ушёл с экрана, не возвращаем силой
				if (s && !s.error && s.state === 'incoming' && s.id && s.id !== lastId) {
					lastId = s.id
					push({ url: 'page/call' })
				}
			})
			.catch(() => {})
	}, POLL_MS)
}
