// Збірка APK без Android Studio і без Google Maven.
// Інструменти: aapt2 (ресурси), d8 з Android SDK (байткод Android), zipalign, apksigner.
// Старий dx не годиться: він лишає в бібліотеках invokedynamic (LambdaMetafactory), якого на Android немає,
// і програма падає вже на створенні OkHttpClient.
// Бібліотеки Android беруться з Maven Central (org.robolectric:android-all),
// ресурси системи — з framework-res.apk (пакет android-framework-res у Ubuntu).
// Так само збирається на GitHub Actions (див. .github/workflows/build.yml).

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins { kotlin("jvm") }

val buildNumber = (findProperty("lastivka.build") as String).toInt()
// Які частини програми увімкнено: 1 — версія 1, 2 — фото й файли, 3 — групи.
val featureLevel = ((findProperty("lastivka.level") as String?) ?: "3").toInt()
// Адреса сервера береться з файлу adresa-servera.txt у корені репозиторію (його створює файл
// встановлення сервера). На GitHub її можна задати змінною LASTIVKA_SERVER (-Plastivka.server=...).
// Збірка для перевірки на віртуальному телефоні: свій сервер на комп'ютері (http://10.0.2.2:порт).
val testServer = (findProperty("lastivka.testServer") as String?)?.trim().orEmpty()
val serverUrl: String = run {
    val fromProp = testServer.ifEmpty { (findProperty("lastivka.server") as String?)?.trim().orEmpty() }
    val file = rootProject.file("../adresa-servera.txt")
    val raw = fromProp.ifEmpty { if (file.exists()) file.readText().trim() else "" }
    val url = raw.trimEnd('/')
    if (url.isEmpty()) throw GradleException("Немає адреси сервера: покладіть файл adresa-servera.txt у корінь репозиторію.")
    if (url.contains("example", ignoreCase = true)) throw GradleException("Адреса сервера «$url» — приклад, а не справжня. Збірку зупинено.")
    if (!Regex("^https://[a-z0-9.-]+(:[0-9]+)?$").matches(url) && !Regex("^http://(127\\.0\\.0\\.1|localhost|10\\.0\\.2\\.2)(:[0-9]+)?$").matches(url))
        throw GradleException("Адреса сервера «$url» неправильна. Потрібно https://назва-сервера")
    url
}
val googleApiKey = (findProperty("lastivka.googleApiKey") as String?) ?: ""
// Оновлення (розділ 11): адреса, де лежать version.json і APK. На GitHub — останній випуск
// публічного репозиторію lastivka-updates власника. Порожньо — програма не показує оновлень.
val updatesUrl: String = run {
    val u = ((findProperty("lastivka.updates") as String?) ?: "").trim()
    if (u.isNotEmpty() && !Regex("^https://github\\.com/[A-Za-z0-9-]+/lastivka-updates/releases/latest/download/$").matches(u) && !Regex("^http://10\\.0\\.2\\.2:[0-9]+/$").matches(u))
        throw GradleException("Адреса оновлень «$u» неправильна.")
    u
}
val nikaCert = (findProperty("lastivka.nikaCert") as String?) ?: ""
/**
 * Зб. 11: Firebase (миттєві сповіщення через Google). Вмикається сам, коли збірці дали файл google-services.json
 * (-Plastivka.googleServices=шлях; на GitHub — із секрету LASTIVKA_GOOGLE_SERVICES). Без файлу програма така, як була.
 * Значення з файлу потрапляють лише в згенерований BuildInfo (папка build), не в код і не в журнал збірки.
 */
class Fcm(val sender: String, val appId: String, val project: String, val key: String)
val fcm: Fcm? = run {
    val path = ((findProperty("lastivka.googleServices") as String?) ?: "").trim()
    if (path.isEmpty()) return@run null
    val f = File(path)
    if (!f.isFile || f.length() == 0L) { logger.warn("УВАГА: файлу google-services.json немає, збираю без Firebase."); return@run null }
    try {
        @Suppress("UNCHECKED_CAST")
        val j = groovy.json.JsonSlurper().parse(f) as Map<String, Any?>
        val info = j["project_info"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val client = (j["client"] as List<Map<String, Any?>>).firstOrNull {
            ((it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == "ua.lastivka.app"
        }
        if (client == null) { logger.warn("УВАГА: у google-services.json немає програми ua.lastivka.app. Збираю без Firebase."); return@run null }
        @Suppress("UNCHECKED_CAST")
        val key = ((client["api_key"] as List<Map<String, Any?>>).first()["current_key"] as String)
        val r = Fcm(info["project_number"].toString(), (client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"] as String, info["project_id"] as String, key)
        val ok = Regex("^[0-9]{5,20}$").matches(r.sender) && Regex("^[0-9]:[0-9]+:android:[0-9a-f]+$").matches(r.appId) &&
            Regex("^[a-z0-9-]{4,40}$").matches(r.project) && Regex("^[A-Za-z0-9_-]{20,80}$").matches(r.key)
        if (!ok) { logger.warn("УВАГА: google-services.json незвичний. Збираю без Firebase."); return@run null }
        r
    } catch (e: Exception) { logger.warn("УВАГА: google-services.json не прочитався. Збираю без Firebase."); null }
}
val frameworkRes = (findProperty("lastivka.frameworkRes") as String?) ?: "/usr/share/android-framework-res/framework-res.apk"
fun tool(name: String, def: String) = (findProperty("lastivka.$name") as String?) ?: def

val androidPlatform by configurations.creating
/** WebRTC для дзвінків (розділ 2): бібліотека aar з Maven Central, ліцензія BSD. Розпаковуємо самі, без Android Gradle Plugin. */
val webrtcAar by configurations.creating
val webrtcDir = layout.buildDirectory.dir("lastivka/webrtc")
val webrtcJar = webrtcDir.map { it.file("classes.jar") }
dependencies {
    webrtcAar("io.github.webrtc-sdk:android:137.7151.05@aar")
    androidPlatform("org.robolectric:android-all:15-robolectric-12650502")
    compileOnly(files(androidPlatform))
    compileOnly(files(webrtcJar).builtBy("webrtcUnpack"))
    testRuntimeOnly(files(webrtcJar).builtBy("webrtcUnpack"))
    implementation(project(":core"))
    // Перевірка екранів без телефона: Robolectric запускає справжній код Android на комп'ютері.
    testCompileOnly(files(androidPlatform))
    testRuntimeOnly(files(androidPlatform))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1") { exclude(group = "androidx.test"); exclude(group = "androidx.test.espresso") }
    testImplementation("org.json:json:20250517")
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_1_8); freeCompilerArgs.addAll("-Xlambdas=class", "-Xsam-conversions=class", "-Xstring-concat=inline") } }
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }

/** Розпаковує WebRTC: classes.jar для коду, .so лише для тих процесорів, для яких є бібліотека шифрування. */
val webrtcUnpack by tasks.registering {
    inputs.files(webrtcAar)
    outputs.dir(webrtcDir)
    doLast {
        val dir = webrtcDir.get().asFile
        dir.deleteRecursively(); dir.mkdirs()
        val abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64")
        ZipFile(webrtcAar.singleFile).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory) continue
                val target = when {
                    e.name == "classes.jar" -> File(dir, "classes.jar")
                    e.name.startsWith("jni/") && e.name.endsWith(".so") && e.name.split("/")[1] in abis -> File(dir, e.name)
                    else -> null
                } ?: continue
                target.parentFile.mkdirs()
                z.getInputStream(e).use { i -> target.outputStream().use { i.copyTo(it) } }
            }
        }
    }
}

val gen = layout.buildDirectory.dir("generated/lastivka")
val work = layout.buildDirectory.dir("lastivka")

/** Налаштування для Robolectric: де ресурси і маніфест програми. */
val testConfig by tasks.registering {
    dependsOn("linkRes")
    val out = gen.map { it.dir("testconfig") }
    outputs.dir(out)
    doLast {
        val f = out.get().file("com/android/tools/test_config.properties").asFile
        f.parentFile.mkdirs()
        f.writeText("android_resource_apk=${work.get().file("base.apk").asFile.absolutePath}\n" +
            "android_merged_manifest=${work.get().file("AndroidManifest.xml").asFile.absolutePath}\n" +
            "android_custom_package=ua.lastivka.app\n")
    }
}
sourceSets["test"].resources.srcDir(gen.map { it.dir("testconfig") })
tasks.named("processTestResources") { dependsOn(testConfig) }
tasks.withType<Test>().configureEach {
    useJUnit()
    // 12 (ніч): кожен клас перевірок — в окремій JVM. Інакше Robolectric з різними налаштуваннями вантажить бібліотеку шифрування
    // у другий завантажувач класів, і решта перевірок падає («already loaded in another classloader»).
    forkEvery = 1
    systemProperty("java.library.path", rootProject.file("../crypto/target/release").absolutePath)
    systemProperty("lastivka.shots", rootProject.file("../build/znimky").absolutePath)
    // Перевірки екранів не звертаються до справжнього сервера.
    systemProperty("lastivka.test.server", "http://127.0.0.1:9")
    maxHeapSize = "3g"
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
    systemProperty("robolectric.dependency.repo.id", "central-mirror")
    testLogging { events("passed", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; showStandardStreams = false }
}

val buildInfo by tasks.registering {
    val out = gen.map { it.dir("info") }
    inputs.property("build", buildNumber); inputs.property("level", featureLevel); inputs.property("server", serverUrl); inputs.property("key", googleApiKey); inputs.property("nika", nikaCert); inputs.property("updates", updatesUrl)
    inputs.property("fcm", fcm?.let { "${it.sender}|${it.appId}|${it.project}|${it.key}" } ?: "")
    outputs.dir(out)
    doLast {
        val f = out.get().file("ua/lastivka/app/BuildInfo.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("""
            package ua.lastivka.app
            /** Створено під час збірки. Адреса сервера — з файлу adresa-servera.txt. */
            object BuildInfo {
                const val BUILD = $buildNumber
                const val LEVEL = $featureLevel
                const val SERVER = "$serverUrl"
                const val GOOGLE_API_KEY = "$googleApiKey"
                const val NIKA_CERT = "$nikaCert"
                /** Звідки брати оновлення (розділ 11). Порожньо — оновлень немає. */
                const val UPDATES = "$updatesUrl"
                /** Firebase: є, лише коли збірці дали google-services.json. Без нього — «Завжди на зв'язку». */
                const val FCM = ${fcm != null}
                const val FCM_SENDER = "${fcm?.sender ?: ""}"
                const val FCM_APP_ID = "${fcm?.appId ?: ""}"
                const val FCM_PROJECT = "${fcm?.project ?: ""}"
                const val FCM_KEY = "${fcm?.key ?: ""}"
            }
        """.trimIndent())
    }
}

val compileRes by tasks.registering(Exec::class) {
    val res = file("src/main/res")
    val out = work.map { it.file("res.zip") }
    inputs.dir(res); outputs.file(out)
    doFirst { out.get().asFile.parentFile.mkdirs() }
    commandLine(tool("aapt2", "aapt2"), "compile", "--dir", res.absolutePath, "-o", out.get().asFile.absolutePath)
}

/** Манифест з адресою сервера (для посилань-запрошень https://сервер/i#...). */
val manifestFile by tasks.registering {
    val src = file("src/main/AndroidManifest.xml")
    val out = work.map { it.file("AndroidManifest.xml") }
    inputs.file(src); inputs.property("server", serverUrl); inputs.property("fcm", fcm != null); outputs.file(out)
    doLast {
        val host = serverUrl.substringAfter("://").substringBefore("/").substringBefore(":")
        out.get().asFile.parentFile.mkdirs()
        // Незашифрований зв'язок дозволено лише в збірці для перевірки з сервером на комп'ютері.
        // Firebase: дозвіл отримувати сигнал від Google і приймач для нього — лише коли Firebase увімкнено.
        val fcmPerm = if (fcm != null) "<uses-permission android:name=\"com.google.android.c2dm.permission.RECEIVE\"/>" else ""
        val fcmReceiver = if (fcm != null) "<receiver android:name=\".PushReceiver\" android:exported=\"true\" android:permission=\"com.google.android.c2dm.permission.SEND\">" +
            "<intent-filter><action android:name=\"com.google.android.c2dm.intent.RECEIVE\"/></intent-filter></receiver>" else ""
        out.get().asFile.writeText(src.readText().replace("\${SERVER_HOST}", host).replace("\${CLEARTEXT}", if (testServer.isNotEmpty()) "true" else "false")
            .replace("<!--FCM_PERMISSION-->", fcmPerm).replace("<!--FCM_RECEIVER-->", fcmReceiver))
    }
}

/**
 * 12: правила мережі. Незашифрований зв'язок заборонено (крім збірки для перевірки з сервером на комп'ютері);
 * дозволено лише 127.0.0.1 — це посередник радіо «Вітальні» на самому телефоні (станції на http).
 */
val netsecRes by tasks.registering(Exec::class) {
    val dir = work.map { it.dir("netsec/xml") }
    val out = work.map { it.file("netsec.zip") }
    inputs.property("server", serverUrl); outputs.file(out)
    doFirst {
        val d = dir.get().asFile; d.mkdirs()
        val clear = if (testServer.isNotEmpty()) "true" else "false"
        File(d, "network_security.xml").writeText("""<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="$clear"><trust-anchors><certificates src="system"/></trust-anchors></base-config>
    <domain-config cleartextTrafficPermitted="true"><domain includeSubdomains="false">127.0.0.1</domain></domain-config>
</network-security-config>
""")
    }
    commandLine(tool("aapt2", "aapt2"), "compile", "--dir", work.get().dir("netsec").asFile.absolutePath, "-o", out.get().asFile.absolutePath)
}

val linkRes by tasks.registering(Exec::class) {
    dependsOn(compileRes, manifestFile, netsecRes)
    val manifest = work.get().file("AndroidManifest.xml").asFile
    val resZip = work.map { it.file("res.zip") }
    val baseApk = work.map { it.file("base.apk") }
    val rDir = gen.map { it.dir("r") }
    // 12 (ніч): файли програми (таблиця емодзі) — папка assets.
    val assetsDir = file("src/main/assets")
    inputs.file(manifest); inputs.file(resZip); inputs.property("build", buildNumber); inputs.dir(assetsDir)
    outputs.file(baseApk); outputs.dir(rDir)
    doFirst { rDir.get().asFile.mkdirs() }
    commandLine(tool("aapt2", "aapt2"), "link", "-I", frameworkRes, "--manifest", manifest.absolutePath,
        "--min-sdk-version", "26", "--target-sdk-version", "35",
        "--version-code", buildNumber.toString(), "--version-name", buildNumber.toString(),
        "--auto-add-overlay", "--no-version-vectors", "-A", assetsDir.absolutePath,
        "-o", baseApk.get().asFile.absolutePath, "--java", rDir.get().asFile.absolutePath, resZip.get().asFile.absolutePath, work.get().file("netsec.zip").asFile.absolutePath)
}

sourceSets["main"].java.srcDir(gen.map { it.dir("r") })
sourceSets["main"].kotlin.srcDir(gen.map { it.dir("info") })
tasks.named("compileKotlin") { dependsOn(linkRes, buildInfo, webrtcUnpack) }
tasks.named("compileJava") { dependsOn(linkRes) }

/** Бібліотеки для d8: без module-info і META-INF/versions. */
val dexInputs by tasks.registering {
    dependsOn("classes", ":core:jar", webrtcUnpack)
    val out = work.map { it.dir("dexin") }
    inputs.files(configurations.runtimeClasspath)
    inputs.files(webrtcJar)
    outputs.dir(out)
    doLast {
        val dir = out.get().asFile
        dir.deleteRecursively(); dir.mkdirs()
        val jars = configurations.runtimeClasspath.get().files.filter { it.name.endsWith(".jar") && !it.name.startsWith("json-") } + webrtcJar.get().asFile
        for ((i, jar) in jars.withIndex()) {
            val target = File(dir, "lib$i.jar")
            ZipFile(jar).use { zin ->
                ZipOutputStream(target.outputStream()).use { zout ->
                    for (e in zin.entries()) {
                        if (e.isDirectory || !e.name.endsWith(".class") || e.name.startsWith("META-INF/") || e.name.endsWith("module-info.class")) continue
                        zout.putNextEntry(ZipEntry(e.name)); zin.getInputStream(e).use { it.copyTo(zout) }; zout.closeEntry()
                    }
                }
            }
        }
    }
}

val dex by tasks.registering(Exec::class) {
    dependsOn(dexInputs, "classes")
    val out = work.map { it.dir("dex") }
    val classesDirs = sourceSets["main"].output.classesDirs
    inputs.files(classesDirs); inputs.dir(work.map { it.dir("dexin") })
    outputs.dir(out)
    val sdk = androidSdk()
    val argFile = work.map { it.file("d8-args.txt") }
    doFirst {
        if (sdk == null) throw GradleException("Немає Android SDK з d8. Задайте ANDROID_HOME (на GitHub він уже є). Старий dx не підходить: програма з ним падає.")
        out.get().asFile.deleteRecursively(); out.get().asFile.mkdirs()
        val inputs = classesDirs.files.filter { it.exists() }.flatMap { d -> d.walkTopDown().filter { it.isFile && it.extension == "class" }.toList() } +
            (work.get().dir("dexin").asFile.listFiles()?.toList() ?: emptyList())
        argFile.get().asFile.writeText(inputs.map { it.absolutePath }.sorted().joinToString("\n"))
    }
    commandLine(listOf(sdk?.first ?: "d8", "--release", "--min-api", "26", "--lib", sdk?.second ?: "android.jar", "--output", out.get().asFile.absolutePath, "@" + argFile.get().asFile.absolutePath))
    doLast {
        // Сторож: якщо в програмі лишилася фабрика лямбд Java, на телефоні вона впаде. Краще зупинити збірку.
        val bad = "Ljava/lang/invoke/LambdaMetafactory;".toByteArray()
        for (f in out.get().asFile.listFiles()!!.filter { it.extension == "dex" }) {
            val b = f.readBytes()
            val found = (0..b.size - bad.size).any { i -> var k = 0; while (k < bad.size && b[i + k] == bad[k]) k++; k == bad.size }
            if (found) throw GradleException("${f.name}: лишився LambdaMetafactory, на Android такого немає. Програма впаде.")
        }
    }
}

/** d8 і android.jar з найновішого встановленого Android SDK. */
fun androidSdk(): Pair<String, String>? {
    val home = File(System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: return null)
    fun ver(f: File) = f.name.removePrefix("android-").split('.').map { it.toIntOrNull() ?: -1 }.let { v -> v.getOrElse(0) { -1 } * 1_000_000L + v.getOrElse(1) { 0 } * 1000L + v.getOrElse(2) { 0 } }
    val d8 = File(home, "build-tools").listFiles()?.filter { File(it, "d8").exists() && ver(it) > 0 }?.maxByOrNull { ver(it) } ?: return null
    val jar = File(home, "platforms").listFiles()?.filter { File(it, "android.jar").exists() && ver(it) >= 35_000_000L }?.maxByOrNull { ver(it) } ?: return null
    return File(d8, "d8").absolutePath to File(jar, "android.jar").absolutePath
}

/**
 * Ресурси системи тут від Android 13, у яких ще немає типу служби remoteMessaging (Android 14).
 * Тому в маніфесті пишемо dataSync (1) і тут міняємо число на remoteMessaging (0x200)
 * у вже скомпільованому маніфесті.
 */
fun patchServiceType(bin: ByteArray): ByteArray {
    val b = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
    var pos = 8
    var attrIndex = -1
    var patched = 0
    while (pos < bin.size) {
        val type = b.getShort(pos).toInt() and 0xffff
        val header = b.getShort(pos + 2).toInt() and 0xffff
        val size = b.getInt(pos + 4)
        if (type == 0x0180) { // карта ресурсів
            val n = (size - header) / 4
            for (i in 0 until n) if (b.getInt(pos + header + i * 4) == 0x01010599) attrIndex = i
        }
        if (type == 0x0102 && attrIndex >= 0) { // початок елемента
            val ext = pos + header
            val attrStart = b.getShort(ext + 8).toInt() and 0xffff
            val attrSize = b.getShort(ext + 10).toInt() and 0xffff
            val count = b.getShort(ext + 12).toInt() and 0xffff
            for (i in 0 until count) {
                val a = ext + attrStart + i * attrSize
                if (b.getInt(a + 4) == attrIndex && b.getInt(a + 16) == 1) { b.putInt(a + 16, 0x200); patched++ }
            }
        }
        if (size <= 0) break
        pos += size
    }
    require(patched == 1) { "foregroundServiceType not patched ($patched)" }
    return bin
}

/** Складає APK: ресурси, код, бібліотека шифрування для трьох видів процесорів. */
val packageApk by tasks.registering {
    dependsOn(linkRes, dex, webrtcUnpack)
    val unsigned = work.map { it.file("unsigned.apk") }
    val jni = file("jniLibs")
    val webrtcJni = webrtcDir.map { it.dir("jni") }
    inputs.files(work.map { it.file("base.apk") }, work.map { it.dir("dex") }); inputs.dir(jni).optional()
    outputs.file(unsigned)
    doLast {
        val stored = setOf("resources.arsc")
        // Звуки — без стиснення: SoundPool і MediaPlayer читають ресурс прямо з APK і стиснений не відкривають (усі звуки чату мовчали).
        val sounds = listOf(".png", ".wav", ".mp3", ".ogg", ".m4a")
        ZipOutputStream(unsigned.get().asFile.outputStream()).use { zout ->
            fun add(name: String, bytes: ByteArray, store: Boolean) {
                val e = ZipEntry(name)
                if (store) { e.method = ZipEntry.STORED; e.size = bytes.size.toLong(); e.compressedSize = bytes.size.toLong(); e.crc = CRC32().also { it.update(bytes) }.value }
                zout.putNextEntry(e); zout.write(bytes); zout.closeEntry()
            }
            ZipFile(work.get().file("base.apk").asFile).use { z -> for (e in z.entries()) if (!e.isDirectory) {
                var bytes = z.getInputStream(e).readBytes()
                if (e.name == "AndroidManifest.xml") bytes = patchServiceType(bytes)
                add(e.name, bytes, e.name in stored || sounds.any { e.name.endsWith(it) })
            } }
            work.get().dir("dex").asFile.listFiles()!!.sortedBy { it.name }.forEach { add(it.name, it.readBytes(), false) }
            // Бібліотеки стиснуті (у маніфесті extractNativeLibs="true"), щоб програма менше важила.
            val abis = if (jni.exists()) jni.listFiles()!!.filter { it.isDirectory }.map { it.name }.toSet() else emptySet()
            if (jni.exists()) jni.walkTopDown().filter { it.isFile && it.name.endsWith(".so") }.forEach { add("lib/" + it.relativeTo(jni).invariantSeparatorsPath, it.readBytes(), false) }
            // WebRTC лише для тих процесорів, для яких є бібліотека шифрування: інакше телефон узяв би чужу папку.
            val wj = webrtcJni.get().asFile
            if (wj.exists()) wj.walkTopDown().filter { it.isFile && it.name.endsWith(".so") && it.parentFile.name in abis }.forEach { add("lib/" + it.relativeTo(wj).invariantSeparatorsPath, it.readBytes(), false) }
        }
    }
}

val apk by tasks.registering {
    dependsOn(packageApk)
    group = "lastivka"
    description = "Збирає lastivka-N.apk"
    val testName = (findProperty("lastivka.testApkName") as String?) ?: "lastivka-perevirka.apk"
    val outFile = rootProject.layout.projectDirectory.file(if (testServer.isNotEmpty()) "../build/perevirka/$testName" else "../build/lastivka-$buildNumber.apk")
    outputs.file(outFile)
    doLast {
        val aligned = work.get().file("aligned.apk").asFile
        aligned.delete()
        project.exec { commandLine(tool("zipalign", "zipalign"), "-p", "-f", "4", work.get().file("unsigned.apk").asFile.absolutePath, aligned.absolutePath) }
        val ks = (findProperty("lastivka.keystore") as String?) ?: System.getenv("LASTIVKA_KEYSTORE") ?: "${System.getProperty("user.home")}/.lastivka/test-key.jks"
        val pass = System.getenv("LASTIVKA_KEYSTORE_PASS")?.ifEmpty { null } ?: "lastivka-test"
        if (!File(ks).exists()) {
            File(ks).parentFile.mkdirs()
            project.exec { commandLine("keytool", "-genkeypair", "-keystore", ks, "-storepass", pass, "-keypass", pass, "-alias", "lastivka", "-keyalg", "RSA", "-keysize", "3072", "-validity", "10000", "-dname", "CN=Lastivka test") }
        }
        val out = outFile.asFile
        out.parentFile.mkdirs()
        project.exec { commandLine(tool("apksigner", "apksigner"), "sign", "--ks", ks, "--ks-pass", "pass:$pass", "--min-sdk-version", "26", "--out", out.absolutePath, aligned.absolutePath) }
        // 11.6: перевірка вже готового APK — усі звуки .wav мають лежати без стиснення (STORED).
        // До 11.4 пакувальник їх стискав, Android не міг їх відкрити, і звуки в чаті мовчали.
        ZipFile(out).use { z ->
            val wavs = z.entries().toList().filter { it.name.endsWith(".wav") }
            val packed = wavs.filter { it.method != ZipEntry.STORED }.map { it.name }
            if (wavs.isEmpty()) { out.delete(); throw GradleException("У APK немає жодного звуку .wav. Збірку зупинено.") }
            if (packed.isNotEmpty()) { out.delete(); throw GradleException("Звуки в APK стиснуті (Android їх не відкриє): ${packed.joinToString()}. Збірку зупинено.") }
            println("Звуки в APK без стиснення: ${wavs.size}")
        }
        println("APK: ${out.absolutePath}")
    }
}

// Перевірки екранів працюють на Java 17 (Robolectric), сама програма — на Java 8 для Android.
for (c in listOf("testCompileClasspath", "testRuntimeClasspath")) configurations[c].attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 17)
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileTestKotlin") { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
tasks.named<JavaCompile>("compileTestJava") { sourceCompatibility = "17"; targetCompatibility = "17" }
