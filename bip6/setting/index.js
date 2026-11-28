const DEFAULT_URL = 'http://127.0.0.1:8787'
const DEFAULT_QUICK = 'Ок|Да|Нет|Сейчас не могу, напишу позже|Уже иду|Спасибо!'

// тёмная тема: те же цвета, что у приложения на часах и у TG Bridge
const D = {
	bg: '#0E1117',
	card: '#171C26',
	stroke: '#262D3B',
	text: '#E8ECF2',
	dim: '#8B96A8'
}

const box = {
	marginBottom: '14px',
	padding: '10px 12px',
	border: '1px solid ' + D.stroke,
	borderRadius: '10px',
	background: D.card
}

const hint = {
	fontSize: '12px',
	color: D.dim,
	marginTop: '4px'
}

const label = { color: D.text, fontSize: '14px' }

AppSettingsPage({
	build(props) {
		const s = props.settingsStorage
		const url = s.getItem('url') || DEFAULT_URL
		const token = s.getItem('token') || ''
		const quick = s.getItem('quick') || DEFAULT_QUICK

		return View({ style: { padding: '14px 18px', minHeight: '100vh', background: D.bg } }, [
			Text({ style: { fontSize: '20px', fontWeight: 'bold', marginBottom: '14px', color: D.text } }, 'TG Watch'),

			View({ style: box }, [
				TextInput({
					label: 'Адрес TG Bridge',
					labelStyle: label,
					value: url,
					subStyle: { fontSize: '14px', color: D.text },
					onChange: (v) => s.setItem('url', String(v).trim())
				}),
				Text({ style: hint }, 'Обычно http://127.0.0.1:8787 — приложение TG Bridge на этом же телефоне')
			]),

			View({ style: box }, [
				TextInput({
					label: token ? 'Токен: задан (..' + token.slice(-4) + '), нажми чтобы заменить' : 'Токен: НЕ задан, нажми чтобы ввести',
					labelStyle: label,
					value: '',
					subStyle: { fontSize: '14px', color: D.text },
					onChange: (v) => s.setItem('token', String(v).trim())
				}),
				Text({ style: hint }, 'Токен из приложения TG Bridge (кнопка «Скопировать токен»). Хранится только на телефоне.')
			]),

			View({ style: box }, [
				TextInput({
					label: 'Шаблоны ответов',
					labelStyle: label,
					value: quick,
					subStyle: { fontSize: '14px', color: D.text },
					maxLength: 1000,
					onChange: (v) => s.setItem('quick', String(v))
				}),
				Text({ style: hint }, 'Через вертикальную черту: Ок|Да|Нет|Перезвоню. Короткие (до 13 символов) встают по два в ряд, влезает 5 рядов.')
			])
		])
	}
})
