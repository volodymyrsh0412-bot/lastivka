import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins { kotlin("jvm") }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_1_8); freeCompilerArgs.addAll("-Xlambdas=class", "-Xsam-conversions=class", "-Xstring-concat=inline") } }
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
dependencies {
    api("com.squareup.okhttp3:okhttp:4.12.0")
    compileOnly("org.json:json:20250517")
    testImplementation("org.json:json:20250517")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test {
    useJUnitPlatform()
    systemProperty("java.library.path", rootProject.file("../crypto/target/release").absolutePath)
    systemProperty("lastivka.server", System.getProperty("lastivka.server") ?: "")
    systemProperty("lastivka.migration.phase", System.getProperty("lastivka.migration.phase") ?: "")
    systemProperty("lastivka.migration.state", System.getProperty("lastivka.migration.state") ?: "/tmp/lastivka-migration.json")
    testLogging { events("passed", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// «Другий телефон» для перевірки на віртуальному телефоні: gradle :core:emulatorPeer -Pserver=... -Pdir=...
tasks.register<JavaExec>("emulatorPeer") {
    dependsOn("testClasses")
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("ua.lastivka.core.tools.EmulatorPeerKt")
    systemProperty("java.library.path", rootProject.file("../crypto/target/release").absolutePath)
    args((findProperty("server") as String?) ?: "http://127.0.0.1:8799", (findProperty("dir") as String?) ?: "/tmp/lastivka-peer")
}
