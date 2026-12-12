import { hmUI, hmApp } from '../utils/compat'
import { BasePage } from '@zeppos/zml/base-page'
import { W, H, PAD, TOP, C, hideStatusBar, req, Layer, button } from '../utils/ui'

const POLL_MS = 2000
const BTN_H = 54
const ROW_LOW = H - 40 - BTN_H // нижний ряд кнопок; снизу скруглённые углы экрана
const ROW_HIGH = ROW_LOW - BTN_H - 8
const HALF = Math.floor((W - PAD * 2 - 8) / 2)
const FULL = W - PAD * 2
const END_SHOW_MS = 2500

const ROUTE_LABEL = {
	bt: 'Звук: часы',
	earpiece: 'Звук: телефон',
	speaker: 'Динамик тел.',
	wired: 'Звук: провод',
	'?': 'Звук: ?'
}

function clock(sec) {
	const m = Math.floor(sec / 60)
	const s = sec % 60
	return (m < 10 ? '0' : '') + m + ':' + (s < 10 ? '0' : '') + s
}

Page(BasePage({
	state: {
		view: null,
		pollTimer: null,
		clockTimer: null,
		endTimer: null,
		snap: null,
		key: '',
		baseSec: 0,
		baseAt: 0,
		clockWidget: null,
		note: '',
		noteAt: 0,
		busy: false,
		leaving: false
	},

	build() {
		hideStatusBar()
		getApp()._options.globalData.callPageOpen = true
		this.state.view = new Layer()
		this.poll()
		this.state.pollTimer = setInterval(() => this.poll(), POLL_MS)
		this.state.clockTimer = setInterval(() => this.tickClock(), 1000)
	},

	onDestroy() {
		getApp()._options.globalData.callPageOpen = false
		if (this.state.pollTimer) clearInterval(this.state.pollTimer)
		if (this.state.clockTimer) clearInterval(this.state.clockTimer)
		if (this.state.endTimer) clearTimeout(this.state.endTimer)
	},

	// уходим с экрана звонка ровно один раз: иначе ответ «idle», пришедший до срабатывания
	// endTimer, и сам endTimer дважды вызовут goBack и закроют ещё и страницу под звонком
	leave() {
		if (this.state.leaving) return
		this.state.leaving = true
		if (this.state.pollTimer) clearInterval(this.state.pollTimer)
		if (this.state.endTimer) clearTimeout(this.state.endTimer)
		hmApp.goBack()
	},

	poll() {
		if (this.state.busy || this.state.leaving) return
		req('CALL_STATE', {}, 8000)
			.then((s) => this.apply(s))
			.catch((e) => this.setNote('Нет связи: ' + e.message))
	},

	// выполнить команду и сразу показать новое состояние
	command(method, params) {
		this.state.busy = true
		req(method, params || {}, 20000)
			.then((s) => {
				this.state.busy = false
				this.apply(s)
			})
			.catch((e) => {
				this.state.busy = false
				this.setNote(e.message)
			})
	},

	setNote(text) {
		this.state.note = text
		this.state.noteAt = Date.now()
		this.state.key = '' // принудительная перерисовка
		if (this.state.snap) this.draw(this.state.snap)
	},

	apply(s) {
		if (this.state.leaving) return
		// сообщение об ошибке команды висит несколько секунд и пропадает само
		if (this.state.note && Date.now() - this.state.noteAt > 4000) this.state.note = ''
		this.state.snap = s
		this.state.baseSec = s.seconds || 0
		this.state.baseAt = Date.now()
		const key = [s.state, s.name, s.muted, s.route, s.text, this.state.note].join('|')
		if (key !== this.state.key) {
			this.state.key = key
			this.draw(s)
		}
		if (s.state === 'idle') {
			// звонка нет (уже закончился и показан) — выходим
			this.leave()
		} else if (s.state === 'ended' && !this.state.endTimer) {
			this.state.endTimer = setTimeout(() => this.leave(), END_SHOW_MS)
		}
	},

	tickClock() {
		const s = this.state.snap
		if (!s || s.state !== 'active' || !this.state.clockWidget) return
		const sec = this.state.baseSec + Math.floor((Date.now() - this.state.baseAt) / 1000)
		this.state.clockWidget.setProperty(hmUI.prop.TEXT, clock(sec))
	},

	label(view, y, h, size, color, text) {
		return view.add(hmUI.widget.TEXT, {
			x: PAD,
			y,
			w: FULL,
			h,
			color,
			text_size: size,
			align_h: hmUI.align.CENTER_H,
			align_v: hmUI.align.CENTER_V,
			text_style: hmUI.text_style.ELLIPSIS,
			text
		})
	},

	draw(s) {
		const view = this.state.view
		view.clear()
		this.state.clockWidget = null
		const st = s.state

		this.label(view, TOP, 50, 34, C.text, s.name || 'Telegram')

		const status = {
			outgoing: 'Вызываем...',
			incoming: 'Входящий звонок',
			connecting: 'Соединение...',
			active: '',
			ended: s.text || 'Завершён'
		}[st]
		if (status) this.label(view, TOP + 56, 40, 26, st === 'ended' ? C.dim : C.accent, status)

		if (st === 'active') {
			const sec = this.state.baseSec
			this.state.clockWidget = this.label(view, TOP + 70, 70, 54, C.text, clock(sec))
		}
		if (this.state.note) {
			view.add(hmUI.widget.TEXT, {
				x: PAD,
				y: TOP + 130,
				w: FULL,
				h: 80,
				color: C.danger,
				text_size: 20,
				align_h: hmUI.align.CENTER_H,
				align_v: hmUI.align.TOP,
				text_style: hmUI.text_style.WRAP,
				text: this.state.note
			})
		}

		if (st === 'incoming') {
			button(view, PAD, ROW_HIGH, FULL, BTN_H, 'Принять', () => this.command('CALL_ACCEPT'), C.ok, C.ok, 26, 0x000000)
			button(view, PAD, ROW_LOW, FULL, BTN_H, 'Отклонить', () => this.command('CALL_END'), C.danger, C.danger, 26)
		} else if (st === 'active' || st === 'connecting') {
			button(
				view, PAD, ROW_HIGH, HALF, BTN_H, s.muted ? 'Микр. выкл' : 'Микр. вкл',
				() => this.command('CALL_MUTE', { on: !s.muted }),
				s.muted ? C.danger : C.card, s.muted ? C.danger : C.cardPress, 21
			)
			button(
				view, PAD + HALF + 8, ROW_HIGH, HALF, BTN_H, ROUTE_LABEL[s.route] || ROUTE_LABEL['?'],
				() => this.command('CALL_ROUTE', { to: s.route === 'bt' ? 'earpiece' : 'bt' }),
				C.card, C.cardPress, 21
			)
			button(view, PAD, ROW_LOW, FULL, BTN_H, 'Завершить', () => this.command('CALL_END'), C.danger, C.danger, 26)
		} else if (st === 'outgoing') {
			button(view, PAD, ROW_LOW, FULL, BTN_H, 'Отмена', () => this.command('CALL_END'), C.danger, C.danger, 26)
		} else {
			button(view, PAD, ROW_LOW, FULL, BTN_H, 'Назад', () => this.leave(), C.card, C.cardPress, 24)
		}
	}
}))
