plugins {
	id("com.android.application")
	id("kotlin-android")
	id("org.jetbrains.dokka")
	id("org.jlleitschuh.gradle.ktlint")
}

tasks.dokkaGfm.configure {
	outputDirectory.set(file(layout.buildDirectory.dir("../../documentation/reference")))
	dokkaSourceSets {
		named("main") {
			skipDeprecated.set(true)
			skipEmptyPackages.set(true)
			sourceRoots.from(file("src/main/java"))
			suppressInheritedMembers.set(true)
			includeNonPublic.set(true)
		}
	}
}

tasks.register("genDocs") {
	val ref = layout.buildDirectory.dir("../../documentation/reference")
	delete(ref)
	dependsOn("dokkaGfm")
	doLast {
		copy {
			from("${ref.get()}/index.md")
			into(ref.get())
			rename { "README.md" }
		}
	}
}

android {
	compileSdk = 35
	buildToolsVersion = "35.0.0"
	namespace = "com.fredhappyface.ewesticker"

	kotlinOptions {
		jvmTarget = "17"
	}

	androidResources {
		generateLocaleConfig = true
	}

	lint {
		disable.add("ExtraTranslation")
		disable.add("MissingTranslation")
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
		versionCode = (System.currentTimeMillis() / 60000L).toInt()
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
			isMinifyEnabled = false
			if (fixedKeystore.exists()) {
				signingConfig = signingConfigs.getByName("fixed")
			}
		}
	}

	compileOptions {
		sourceCompatibility(JavaVersion.VERSION_17)
		targetCompatibility(JavaVersion.VERSION_17)
	}
}

dependencies {
	dokkaPlugin("org.jetbrains.dokka:android-documentation-plugin:2.0.0")
	implementation("org.jetbrains.kotlin:kotlin-stdlib:2.1.10")
	implementation("androidx.core:core-ktx:1.15.0")
	implementation("androidx.appcompat:appcompat:1.7.0")
	implementation("com.google.android.material:material:1.12.0")
	implementation("androidx.preference:preference-ktx:1.2.1")
	implementation("io.coil-kt:coil:2.7.0")
	implementation("io.coil-kt:coil-gif:2.7.0")
	implementation("io.coil-kt:coil-video:2.7.0")
	implementation("io.coil-kt:coil-svg:2.7.0")
	implementation("androidx.gridlayout:gridlayout:1.0.0")
	implementation("io.noties.markwon:core:4.6.2")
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
