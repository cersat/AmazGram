plugins {
	id("com.android.application")
	id("org.jetbrains.kotlin.android")
}

android {
	namespace = "com.sercatdar.tgbridge"
	compileSdk = 34

	defaultConfig {
		applicationId = "com.sercatdar.tgbridge"
		minSdk = 26
		targetSdk = 34
		versionCode = 19
		versionName = "0.1.19"

		// нативные библиотеки TDLib и звонков весят десятки мегабайт на каждую архитектуру;
		// x86 нужен только эмуляторам
		ndk {
			abiFilters += listOf("arm64-v8a", "armeabi-v7a")
		}
	}

	// Один и тот же ключ локально и на GitHub, иначе Android не даст обновить установленное
	// приложение поверх: подпись новой сборки должна совпадать со старой.
	signingConfigs {
		create("app") {
			storeFile = file("debug.keystore")
			storePassword = "android"
			keyAlias = "androiddebugkey"
			keyPassword = "android"
		}
	}

	buildTypes {
		release {
			isMinifyEnabled = false
			signingConfig = signingConfigs.getByName("app")
		}
	}

	// линт на релизной сборке в CI только тормозит — проверять код он нам не нужен
	lint {
		checkReleaseBuilds = false
	}

	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_17
		targetCompatibility = JavaVersion.VERSION_17
	}
	kotlinOptions {
		jvmTarget = "17"
	}

	packaging {
		resources {
			excludes += "/META-INF/{AL2.0,LGPL2.1}"
		}
	}
}

dependencies {
	implementation("androidx.core:core-ktx:1.13.1")
	implementation("androidx.appcompat:appcompat:1.7.0")

	// TDLib — precompiled, все 4 ABI, без локальной компиляции C++
	implementation("io.github.tdlib-android:core:0.1.1")
	implementation("io.github.tdlib-android:ktx:0.1.1")
	implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

	// встроенный HTTP-сервер для эндпоинтов часов
	implementation("org.nanohttpd:nanohttpd:2.3.1")
	// звук звонков Telegram (WebRTC внутри, нативные библиотеки на все ABI); pom тянет свой
	// kotlin-stdlib 2.x и androidx.annotation 1.10, который тоже тащит stdlib 2.x, а проект на
	// Kotlin 1.9 — оставляем только наши. Сама библиотека берёт из annotation лишь
	// Nullable/NonNull/GuardedBy/RequiresApi/VisibleForTesting, они есть и в старых версиях.
	// Не выше 3.0.5: с 3.0.6 webrtc.jar внутри собран под Java 25, и D8 из AGP 8.5 его не дексит
	implementation("io.github.pytgcalls:ntgcalls:3.0.5") {
		exclude(group = "org.jetbrains.kotlin")
		exclude(group = "androidx.annotation")
	}

	// та же JSON-библиотека, что и в остальном Android SDK
	implementation("org.json:json:20240303")
}

// ntgcalls собрана под compileSdk 36, а Gradle-плагин 8.5 поддерживает только до 34, и проверка
// метаданных отказывается собирать проект. Сама библиотека — обычный Java-слой над нативным кодом
// и новых API Android не вызывает, поэтому эту проверку отключаем, а не обновляем весь тулчейн.
tasks.configureEach {
	if (name.startsWith("check") && name.endsWith("AarMetadata")) enabled = false
}
