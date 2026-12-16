plugins {
	id("com.android.application")
	id("kotlin-android")
	id("org.jlleitschuh.gradle.ktlint")
}

android {
	compileSdk = 35
	namespace = "com.fredhappyface.ewesticker"

	kotlinOptions {
		jvmTarget = "17"
	}

	androidResources {
		generateLocaleConfig = true
	}

	lint {
		disable.add("MissingTranslation")
	}

	// X.Y.Z -> X * 100_000_000 + Y * 100_000 + Z. Deterministic (needed for F-Droid), and always
	// above the old timestamp-based codes (~30 million) so existing installs can still update.
	fun versionCodeFrom(version: String): Int {
		val m = Regex("""(\d+)\.(\d+)\.(\d+)""").find(version) ?: return 1
		val (major, minor, patch) = m.destructured
		return major.toInt() * 100_000_000 + minor.toInt() * 100_000 + patch.toInt()
	}

	val buildNum = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
	val releaseVer = System.getenv("RELEASE_VERSION")
		?.trim()
		?.removePrefix("v")
		?.takeIf { it.isNotBlank() }
		?: "1.0.$buildNum"

	defaultConfig {
		applicationId = "com.alism.reaktions"
		minSdk = 26
		targetSdk = 35
		versionCode = versionCodeFrom(releaseVer)
		versionName = releaseVer
		testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
		setProperty("archivesBaseName", "$applicationId-$versionName")
	}

	val fixedKeystore = file("reaktions.jks")
	signingConfigs {
		create("fixed") {
			if (fixedKeystore.exists()) {
				storeFile = fixedKeystore
				storePassword = System.getenv("KEY_STORE_PASSWORD") ?: ""
				keyAlias = System.getenv("KEY_ALIAS") ?: ""
				keyPassword = System.getenv("KEY_PASSWORD") ?: ""
			}
		}
	}

	buildTypes {
		getByName("debug") {
			versionNameSuffix = "-debug"
			if (fixedKeystore.exists()) {
				signingConfig = signingConfigs.getByName("fixed")
			}
		}
		getByName("release") {
			proguardFiles("proguard-android-optimize.txt", "proguard-rules.pro")
			isMinifyEnabled = true
			isShrinkResources = true
			if (fixedKeystore.exists()) {
				signingConfig = signingConfigs.getByName("fixed")
			}
		}
	}

	// No Google-signed dependency metadata blob in the APK (smaller, and F-Droid rejects it).
	dependenciesInfo {
		includeInApk = false
		includeInBundle = false
	}

	packaging {
		resources {
			excludes += setOf(
				"DebugProbesKt.bin",
				"kotlin-tooling-metadata.json",
				"META-INF/*.version",
				"META-INF/{AL2.0,LGPL2.1}",
				"META-INF/com/android/build/gradle/app-metadata.properties",
			)
		}
	}

	compileOptions {
		sourceCompatibility(JavaVersion.VERSION_17)
		targetCompatibility(JavaVersion.VERSION_17)
	}
}

dependencies {
	implementation("androidx.core:core-ktx:1.15.0")
	implementation("androidx.appcompat:appcompat:1.7.0")
	implementation("com.google.android.material:material:1.12.0")
	implementation("androidx.recyclerview:recyclerview:1.3.2")
	implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
	implementation("io.coil-kt:coil:2.7.0")
	implementation("io.coil-kt:coil-gif:2.7.0")
	implementation("io.coil-kt:coil-video:2.7.0")
	implementation("io.coil-kt:coil-svg:2.7.0")
	implementation("com.elvishew:xlog:1.11.1")
	androidTestImplementation("junit:junit:4.13.2")
	androidTestImplementation("androidx.test:core:1.6.1")
	androidTestImplementation("androidx.test.ext:junit:1.2.1")
	androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}

configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
	version.set("0.50.0")
	android.set(true)
	coloredOutput.set(false)
}
