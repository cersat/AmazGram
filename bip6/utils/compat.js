// Страницы TG Watch написаны под Zepp OS 1.0 (hmUI, hmApp, hmSetting). В Zepp OS 3+ эти глобальные
// объекты исчезли, а то же самое лежит в модулях @zos/*. Здесь они собираются обратно под старыми
// именами, чтобы страницы для Bip 6 оставались копиями страниц для GTS 4 mini.
import * as ui from '@zos/ui'
import { push, back } from '@zos/router'
import { getScrollTop, scrollTo } from '@zos/page'
import { onGesture, GESTURE_UP, GESTURE_DOWN } from '@zos/interaction'
import { getDeviceInfo } from '@zos/device'

export const hmUI = ui

export const hmApp = {
	// param у 1.0 и params у @zos/router — одна и та же строка, её страница получает в onInit
	gotoPage({ url, param }) {
		push({ url, params: param })
	},
	goBack() {
		back()
	},
	// знак тот же: прокрутка вниз — отрицательные значения
	getLayerY() {
		return getScrollTop()
	},
	setLayerY(y) {
		scrollTo({ y })
	},
	// на всё приложение разрешён один обработчик жестов, повторная регистрация ломает предыдущий
	registerGestureEvent(callback) {
		onGesture({ callback })
	},
	gesture: { UP: GESTURE_UP, DOWN: GESTURE_DOWN }
}

export const hmSetting = {
	getDeviceInfo
}
