import { hmUI, hmApp } from '../utils/compat'
import { createKeyboard, deleteKeyboard, inputType } from '@zos/ui'
import { BasePage } from '@zeppos/zml/base-page'
import { W, H, PAD, C, hideStatusBar, req, Layer, button } from '../utils/ui'

// Ввод текста — системная клавиатура Zepp OS (createKeyboard, API_LEVEL 4.0+). Страница показывает
// набранный текст, кнопки «Ввод» и «Отправить» и шаблоны: системная клавиатура шаблонов не умеет.
const GRID_X = 6
const FIELD_Y = 36
const FIELD_H = 100
const BTN_Y = FIELD_Y + FIELD_H + 8
const BTN_H = 50
const TPL_Y = BTN_Y + BTN_H + 8
const KEY_H = 48
const TPL_ROWS = Math.max(1, Math.floor((H - TPL_Y - 6) / KEY_H))
const TPL_SHORT = 13 // шаблон до стольких символов занимает пол-ряда
const TAIL = 90 // в поле показываем хвост длинного текста
const MAX_LEN = 300

Page(BasePage({
	state: {
		chat: null,
		text: '',
		preview: null,
		tpl: null,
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
		// «Написать» сразу открывает клавиатуру; отмена оставляет страницу с шаблонами
		this.openKeyboard()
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
			y: FIELD_Y,
			w: W - PAD * 2 - 8,
			h: FIELD_H,
			radius: 12,
			color: C.card
		})
		this.state.preview = ui.add(hmUI.widget.TEXT, {
			x: PAD + 14,
			y: FIELD_Y + 4,
			w: W - PAD * 2 - 28,
			h: FIELD_H - 8,
			color: C.text,
			text_size: 22,
			align_h: hmUI.align.LEFT,
			align_v: hmUI.align.TOP,
			text_style: hmUI.text_style.WRAP,
			text: ''
		})

		const half = Math.floor((W - PAD * 2 - 8) / 2)
		button(ui, PAD + 4, BTN_Y, half - 4, BTN_H, 'Ввод', () => this.openKeyboard(), 0x3a3a3c, C.accentPress, 22)
		button(ui, PAD + 4 + half + 4, BTN_Y, half - 4, BTN_H, 'Отправить', () => this.send(), C.accent, C.accentPress, 22)

		this.state.tpl = new Layer()
		this.loadTemplates()
		this.updatePreview()
	},

	openKeyboard() {
		if (this.state.sending) return
		createKeyboard({
			inputType: inputType.CHAR,
			text: this.state.text,
			onComplete: (_, result) => {
				deleteKeyboard()
				this.setText(String((result && result.data) || '').slice(0, MAX_LEN))
			},
			onCancel: () => deleteKeyboard()
		})
	},

	setText(text) {
		this.state.text = text
		if (!this.state.sending) this.updatePreview()
	},

	loadTemplates() {
		req('QUICK')
			.then((r) => this.buildTemplates(r.items || []))
			.catch(() => this.buildTemplates([]))
	},

	// раскладываем шаблоны по рядам: короткие по два в ряд, длинные на весь ряд
	buildTemplates(items) {
		const set = this.state.tpl
		const fullW = W - GRID_X * 2 - 4
		const halfW = Math.floor((W - GRID_X * 2) / 2) - 4
		if (!items.length) {
			set.add(hmUI.widget.TEXT, {
				x: GRID_X,
				y: TPL_Y + 20,
				w: W - GRID_X * 2,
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
			const y = TPL_Y + row * KEY_H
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
		this.setText((t + tpl).slice(0, MAX_LEN))
	},

	updatePreview(override) {
		const t = override !== undefined ? override : this.state.text
		const tail = t.length > TAIL ? '..' + t.slice(-(TAIL - 2)) : t
		this.state.preview.setProperty(hmUI.prop.TEXT, tail || 'Нажми «Ввод»')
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
}))
