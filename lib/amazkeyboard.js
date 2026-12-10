// AmazKeyboard — экранная клавиатура для часов Amazfit.
//
// Работает на Amazfit GTS 4 mini (Zepp OS 1.0, глобальный hmUI) и на Amazfit Bip 5 (Zepp OS 2.1,
// модуль @zos/ui). Рисует только клавиши в заданной области; поле с текстом и заголовок делает
// страница, которая подключила клавиатуру.
//
//   getText(options)   — текстовая клавиатура, 7 рядов: буквы, DEL/пробел, шифт/цифры/язык/отправить
//   getNumber(options) — цифровая клавиатура: цифры, DEL, отправить (по желанию '.' и '-')
//
// Подробности и примеры — в README.md.

const COLS = 6
const ROWS = 7
const CELLS = 33 // клавиши-символы занимают ячейки 0..32, служебные идут после них

const LANGS = {
	ru: { label: 'РУ', abc: 'АБВ', keys: 'йцукенгшщзхъфывапролджэячсмитьбюё' },
	en: { label: 'EN', abc: 'ABC', keys: "qwertyuiopasdfghjklzxcvbnm.,?!'-:" }
}
const SYMBOLS = '1234567890.,?!-+=/():;"@#%*_~&\'<>'

const COLORS = {
	key: 0x1c1c1e,
	ctl: 0x3a3a3c,
	press: 0x1b6fb0,
	accent: 0x2ea6ff,
	text: 0xffffff
}

function assign(target) {
	for (let i = 1; i < arguments.length; i++) {
		const src = arguments[i]
		if (src) {
			Object.keys(src).forEach((k) => {
				target[k] = src[k]
			})
		}
	}
	return target
}

function resolveUi(o) {
	if (o.hmUI) return o.hmUI
	if (typeof hmUI !== 'undefined') return hmUI
	throw new Error("AmazKeyboard: передай hmUI (в Zepp OS 2+: import * as hmUI from '@zos/ui')")
}

// сетка кнопок rows x cols внутри области { x, y, w, h }
function makeGrid(ui, o, cols, rows) {
	const cw = Math.floor(o.w / cols)
	const ch = Math.floor(o.h / rows)
	const ox = o.x + Math.floor((o.w - cw * cols) / 2)
	const colors = assign({}, COLORS, o.colors)
	const radius = Math.min(14, Math.floor(ch / 3))
	const widgets = []

	function key(col, row, span, label, size, color, fn) {
		const props = {
			x: ox + col * cw + 2,
			y: o.y + row * ch + 2,
			w: span * cw - 4,
			h: ch - 4,
			radius,
			normal_color: color,
			press_color: colors.press,
			text: label,
			text_size: size,
			color: colors.text
		}
		const widget = ui.createWidget(ui.widget.BUTTON, assign({ click_func: fn }, props))
		widgets.push(widget)
		return {
			setLabel(text) {
				if (props.text === text) return
				props.text = text
				widget.setProperty(ui.prop.MORE, props)
			},
			setColor(color) {
				if (props.normal_color === color) return
				props.normal_color = color
				widget.setProperty(ui.prop.MORE, props)
			}
		}
	}

	return {
		colors,
		key,
		symbolSize: Math.min(26, Math.floor(ch * 0.6)),
		ctlSize: Math.min(20, Math.floor(ch * 0.5)),
		setVisible(visible) {
			widgets.forEach((w) => w.setProperty(ui.prop.VISIBLE, visible))
		},
		destroy() {
			widgets.forEach((w) => ui.deleteWidget(w))
			widgets.length = 0
		}
	}
}

// Текстовая клавиатура.
// options:
//   hmUI        — модуль интерфейса; в Zepp OS 1.0 можно не передавать (берётся глобальный hmUI)
//   x, y, w, h  — область под клавиши; ряды делят высоту поровну (на 336x384 хватает h = 280)
//   languages   — ['ru', 'en'] по умолчанию; порядок — порядок переключения
//   language    — язык при старте (по умолчанию первый из languages)
//   text        — начальный текст
//   maxLen      — предел длины (300)
//   autoCapital — шифт сам включается в начале текста и после . ! ? (true)
//   sendLabel   — подпись кнопки отправки ('Отправить')
//   extraKey    — { label, onPress }: дополнительная кнопка в шестом ряду справа от пробела
//   colors      — { key, ctl, press, accent, text }
//   onChange(text), onSend(text)
// Возвращает { getValue, setValue, space, backspace, clear, setVisible, destroy }.
export function getText(options) {
	const o = assign({ x: 0, y: 0, w: 320, h: 280, languages: ['ru', 'en'], text: '', maxLen: 300, autoCapital: true, sendLabel: 'Отправить' }, options)
	const ui = resolveUi(o)
	const langs = o.languages.filter((l) => LANGS[l])
	if (!langs.length) throw new Error('AmazKeyboard: нет доступных языков')

	let text = String(o.text).slice(0, o.maxLen)
	let lang = Math.max(0, langs.indexOf(o.language))
	let numMode = false
	let shift = false

	function autoShift() {
		shift = o.autoCapital && (text === '' || /[.!?]\s$/.test(text))
	}
	autoShift()

	function labelFor(i) {
		if (numMode) return SYMBOLS[i]
		const ch = LANGS[langs[lang]].keys[i]
		return shift ? ch.toUpperCase() : ch
	}

	const g = makeGrid(ui, o, COLS, ROWS)
	const c = g.colors
	const letters = []
	for (let i = 0; i < CELLS; i++) {
		letters.push(g.key(i % COLS, Math.floor(i / COLS), 1, labelFor(i), g.symbolSize, c.key, () => put(labelFor(i))))
	}

	// шестой ряд: DEL, пробел, дополнительная кнопка
	const ctlRow = Math.floor(CELLS / COLS)
	const ctlCol = CELLS % COLS
	g.key(ctlCol, ctlRow, 1, 'DEL', g.ctlSize, c.ctl, () => backspace())
	g.key(ctlCol + 1, ctlRow, o.extraKey ? 1 : COLS - ctlCol - 1, '', g.ctlSize, c.ctl, () => space())
	if (o.extraKey) {
		g.key(COLS - 1, ctlRow, 1, o.extraKey.label, g.ctlSize, c.ctl, () => o.extraKey.onPress && o.extraKey.onPress())
	}

	// седьмой ряд: шифт, цифры, язык, отправить
	const last = ROWS - 1
	let col = 0
	const shiftKey = g.key(col++, last, 1, 'Aa', g.ctlSize, c.ctl, () => toggleShift())
	const modeKey = g.key(col++, last, 1, '123', g.ctlSize, c.ctl, () => toggleMode())
	let langKey = null
	if (langs.length > 1) {
		langKey = g.key(col++, last, 1, LANGS[langs[lang]].label, g.ctlSize, c.ctl, () => nextLang())
	}
	g.key(col, last, COLS - col, o.sendLabel, g.ctlSize, c.accent, () => o.onSend && o.onSend(text))

	function refresh() {
		for (let i = 0; i < CELLS; i++) letters[i].setLabel(labelFor(i))
		shiftKey.setColor(shift && !numMode ? c.accent : c.ctl)
		modeKey.setLabel(numMode ? LANGS[langs[lang]].abc : '123')
		if (langKey) langKey.setLabel(LANGS[langs[lang]].label)
	}
	refresh()

	function changed() {
		autoShift()
		refresh()
		if (o.onChange) o.onChange(text)
	}

	function put(s) {
		if (text.length + s.length > o.maxLen) return
		text += s
		changed()
	}

	function backspace() {
		text = text.slice(0, -1)
		changed()
	}

	function space() {
		if (text.length && text[text.length - 1] !== ' ' && text.length < o.maxLen) {
			text += ' '
			changed()
		}
	}

	function toggleShift() {
		if (numMode) return
		shift = !shift
		refresh()
	}

	function toggleMode() {
		numMode = !numMode
		refresh()
	}

	function nextLang() {
		lang = (lang + 1) % langs.length
		numMode = false
		refresh()
	}

	return {
		getValue: () => text,
		setValue(value) {
			text = String(value).slice(0, o.maxLen)
			changed()
		},
		space,
		backspace,
		clear() {
			text = ''
			changed()
		},
		setVisible: g.setVisible,
		destroy: g.destroy
	}
}

// Цифровая клавиатура.
// options:
//   hmUI, x, y, w, h, colors, sendLabel, onChange, onSend — как у getText (h делится на 5 рядов)
//   value    — начальное значение (строка)
//   maxLen   — предел длины (12)
//   decimal  — кнопка '.' (false)
//   negative — кнопка '-' для знака числа (false)
// Возвращает { getValue, getNumber, setValue, backspace, clear, setVisible, destroy };
// getValue даёт строку как набрана, getNumber — число (NaN, если ничего не набрано).
export function getNumber(options) {
	const o = assign({ x: 0, y: 0, w: 320, h: 250, value: '', maxLen: 12, decimal: false, negative: false, sendLabel: 'Отправить' }, options)
	const ui = resolveUi(o)

	let value = clean(o.value)

	function clean(v) {
		return String(v).replace(/[^0-9.\-]/g, '').slice(0, o.maxLen)
	}

	const g = makeGrid(ui, o, 3, 5)
	const c = g.colors

	for (let d = 1; d <= 9; d++) {
		g.key((d - 1) % 3, Math.floor((d - 1) / 3), 1, String(d), g.symbolSize, c.key, () => digit(String(d)))
	}
	if (o.negative) g.key(0, 3, 1, '-', g.symbolSize, c.ctl, () => sign())
	g.key(1, 3, 1, '0', g.symbolSize, c.key, () => digit('0'))
	if (o.decimal) g.key(2, 3, 1, '.', g.symbolSize, c.ctl, () => dot())
	g.key(0, 4, 1, 'DEL', g.ctlSize, c.ctl, () => backspace())
	g.key(1, 4, 2, o.sendLabel, g.ctlSize, c.accent, () => o.onSend && o.onSend(value))

	function changed() {
		if (o.onChange) o.onChange(value)
	}

	function digit(d) {
		// ведущий ноль заменяем следующей цифрой: 0 -> 5, а не 05
		if (value === '0') value = ''
		else if (value === '-0') value = '-'
		if (value.length >= o.maxLen) return
		value += d
		changed()
	}

	function dot() {
		if (value.indexOf('.') >= 0) return
		if (value === '' || value === '-') value += '0'
		if (value.length >= o.maxLen) return
		value += '.'
		changed()
	}

	function sign() {
		if (value[0] === '-') value = value.slice(1)
		else if (value.length < o.maxLen) value = '-' + value
		changed()
	}

	function backspace() {
		value = value.slice(0, -1)
		changed()
	}

	return {
		getValue: () => value,
		getNumber: () => parseFloat(value),
		setValue(v) {
			value = clean(v)
			changed()
		},
		backspace,
		clear() {
			value = ''
			changed()
		},
		setVisible: g.setVisible,
		destroy: g.destroy
	}
}
