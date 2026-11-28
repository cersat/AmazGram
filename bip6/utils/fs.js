import { readFileSync as read, writeFileSync as write } from '@zos/fs'

// файлы лежат в каталоге данных приложения; ошибки чтения — это просто «файла нет»
export function readFileSync(path) {
	try {
		return read({ path, options: { encoding: 'utf8' } }) || ''
	} catch (e) {
		return ''
	}
}

export function writeFileSync(path, data) {
	write({ path, data, options: { encoding: 'utf8' } })
}
