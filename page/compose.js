import { W, H, PAD, C, hideStatusBar, req, Layer, button } from '../utils/ui'
import { getText } from '../lib/amazkeyboard'

const COLS = 6
const ROWS = 7
const GRID_X = 6
const GRID_Y = 96 // ниже строки контекста (ответ/редактирование) и поля с текстом
const KEY_W = Math.floor((W - GRID_X * 2) / COLS)
const KEY_H = Math.min(48, Math.floor((H - GRID_Y - 4) / ROWS))
const TPL_ROWS = ROWS - 1 // последний ряд занят кнопкой возврата
const TPL_SHORT = 13 // шаблон до стольких символов занимает пол-ряда
const MAX_LEN = 300

Page({
	state: {
		chat: null,
		text: '',
		kb: null,
		tpl: null,
		tplOpen: false,
		preview: null,
		sending: false,
		editId: null
	},

	onInit(param) {
		try {
			this.state.chat = JSON.parse(param)
		} catch (e) {
			this.state.chat = null
		}
		if (this.state.chat && this.state.chat.editId) {
			this.state.editId = this.state.chat.editId
			this.state.text = this.state.chat.editText || ''
		}
	},

	build() {
		hideStatusBar()
		const ui = new Layer()
		const chat = this.state.chat || {}

		if (this.state.editId || chat.replyTo) {
			ui.add(hmUI.widget.FILL_RECT, { x: PAD, y: 4, w: W - PAD * 2, h: 26, radius: 8, color: C.card })
			ui.add(hmUI.widget.TEXT, {
				x: PAD + 10,
				y: 4,
				w: W - PAD * 2 - 20,
				h: 26,
				color: C.dim,
				text_size: 16,
				align_h: hmUI.align.LEFT,
				align_v: hmUI.align.CENTER_V,
				text_style: hmUI.text_style.ELLIPSIS,
				text: this.state.editId ? 'Редактирование' : 'Ответ: ' + (chat.replyPreview || '')
			})
		}

		ui.add(hmUI.widget.FILL_RECT, {
			x: PAD + 4,
			y: 36,
			w: W - PAD * 2 - 8,
			h: 48,
			radius: 12,
			color: C.card
		})
		this.state.preview = ui.add(hmUI.widget.TEXT, {
			x: PAD + 14,
			y: 36,
			w: W - PAD * 2 - 28,
			h: 48,
			color: C.text,
			text_size: 22,
			align_h: hmUI.align.RIGHT,
			align_v: hmUI.align.CENTER_V,
			text: '|'
		})

		this.state.kb = getText({
			hmUI,
			x: GRID_X,
			y: GRID_Y,
			w: KEY_W * COLS,
			h: KEY_H * ROWS,
			text: this.state.text,
			maxLen: MAX_LEN,
			onChange: (t) => {
				this.state.text = t
				if (!this.state.sending) this.updatePreview()
			},
			onSend: () => this.send(),
			extraKey: { label: 'Шаб', onPress: () => this.showTemplates(true) }
		})

		// шаблоны лежат отдельным слоем поверх клавиатуры и прячутся, пока он не открыт
		this.state.tpl = new Layer()
		const backY = GRID_Y + (ROWS - 1) * KEY_H + 2
		button(this.state.tpl, GRID_X + 2, backY, KEY_W * COLS - 4, KEY_H - 4, 'Назад', () => this.showTemplates(false), 0x3a3a3c, C.accentPress, 20)
		this.state.tpl.setVisible(false)
		this.loadTemplates()

		if (this.state.text) this.updatePreview()
	},

	showTemplates(open) {
		this.state.tplOpen = open
		this.state.kb.setVisible(!open)
		this.state.tpl.setVisible(open)
	},

	loadTemplates() {
		req('QUICK')
			.then((r) => this.buildTemplates(r.items || []))
			.catch(() => this.buildTemplates([]))
			.then(() => this.state.tpl.setVisible(this.state.tplOpen))
	},

	// раскладываем шаблоны по рядам: короткие по два в ряд, длинные на весь ряд
	buildTemplates(items) {
		const set = this.state.tpl
		const fullW = KEY_W * COLS - 4
		const halfW = Math.floor((KEY_W * COLS) / 2) - 4
		if (!items.length) {
			set.add(hmUI.widget.TEXT, {
				x: GRID_X,
				y: GRID_Y + 40,
				w: KEY_W * COLS,
				h: 120,
				color: C.dim,
				text_size: 22,
				align_h: hmUI.align.CENTER_H,
				align_v: hmUI.align.TOP,
				text_style: hmUI.text_style.WRAP,
				text: 'Шаблонов нет.\nДобавь их в настройках TG Watch в Zepp.'
			})
			return
		}
		let row = 0
		let half = 0
		for (let i = 0; i < items.length && row < TPL_ROWS; i++) {
			const t = items[i]
			const wide = t.length > TPL_SHORT
			if (wide && half === 1) {
				row++
				half = 0
				if (row >= TPL_ROWS) break
			}
			const x = GRID_X + 2 + (half === 1 ? halfW + 4 : 0)
			const y = GRID_Y + row * KEY_H + 2
			button(set, x, y, wide ? fullW : halfW, KEY_H - 4, t, () => this.insert(t), C.card, C.accentPress, 20)
			if (wide || half === 1) {
				row++
				half = 0
			} else {
				half = 1
			}
		}
	},

	insert(tpl) {
		if (this.state.sending) return
		let t = this.state.text
		if (t.length && t[t.length - 1] !== ' ') t += ' '
		this.state.kb.setValue(t + tpl)
	},

	updatePreview(override) {
		const t = override !== undefined ? override : this.state.text
		// в поле влезает ~16 символов — показываем хвост
		const tail = t.length > 16 ? '..' + t.slice(-15) : t
		this.state.preview.setProperty(hmUI.prop.TEXT, tail + (override !== undefined ? '' : '|'))
	},

	send() {
		const text = this.state.text.trim()
		if (!text || this.state.sending || !this.state.chat) return
		this.state.sending = true
		this.updatePreview(this.state.editId ? 'Сохранение...' : 'Отправка...')

		const request = this.state.editId
			? req('EDIT', { chat: this.state.chat.id, id: this.state.editId, text })
			: req('SEND', { chat: this.state.chat.id, topic: this.state.chat.topicId, replyTo: this.state.chat.replyTo, text })

		request
			.then(() => {
				this.updatePreview(this.state.editId ? 'Сохранено' : 'Отправлено')
				getApp()._options.globalData.lastChatChange = Date.now()
				setTimeout(() => hmApp.goBack(), 500)
			})
			.catch((e) => {
				this.state.sending = false
				this.updatePreview('Ошибка: ' + e.message)
				setTimeout(() => this.updatePreview(), 2500)
			})
	}
})
