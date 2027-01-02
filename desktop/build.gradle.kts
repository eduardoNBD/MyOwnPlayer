import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.desktop)
    alias(libs.plugins.ksp)
}

kotlin { jvmToolchain(21) }

// Código que también usa la app del teléfono.
sourceSets.main { kotlin.srcDir("../comun/src") }
sourceSets.test { resources.srcDir("../app/src/sharedTest") }

// SQLite dejó de publicarse para los Mac con Intel después de la 2.6.2: solo ahí se usa esa.
val intelMac = System.getProperty("os.name").startsWith("Mac") && System.getProperty("os.arch") == "x86_64"
if (intelMac || providers.gradleProperty("sqliteAnterior").isPresent) configurations.configureEach {
    resolutionStrategy.eachDependency { if (requested.group == "androidx.sqlite") useVersion("2.6.2") }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.desktop.material3)
    implementation(libs.desktop.icons)
    implementation(libs.desktop.navigation)
    implementation(libs.desktop.lifecycle)
    implementation(libs.coroutines.swing)
    implementation(libs.serialization.json)
    implementation(libs.datastore)
    implementation(libs.room.runtime)
    implementation(libs.sqlite.bundled)
    ksp(libs.room.compiler)
    implementation(libs.coil.compose)
    implementation(libs.jmdns)
    runtimeOnly(libs.slf4j.nop)
    testImplementation(libs.junit)
}

tasks.test {
    // En las pruebas se usa el FFmpeg ya compilado para este sistema.
    systemProperty("myownplayer.recursos", file("recursos").path)
    systemProperty("capturas", providers.gradleProperty("capturas").orNull ?: "")
    // Pruebas a mano: -Pmanual=biblioteca, -Pmanual=recibir, -Pmanual=enviar:PUERTO
    systemProperty("manual", providers.gradleProperty("manual").orNull ?: "")
    testLogging.showStandardStreams = true
    // En los equipos de GitHub la red local no siempre deja encontrarse: allí esas pruebas van aparte.
    if (providers.gradleProperty("sinRedLocal").isPresent) filter.excludeTestsMatching("*DiscoveryTest")
    maxHeapSize = "1g"
    if (providers.gradleProperty("manual").orNull == "memoria") { maxHeapSize = "384m"; jvmArgs("-Xms32m", "-XX:+UseSerialGC", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=25") }
}

// Al copiar los recursos se pierde el permiso de ejecución, y sin él no suena nada.
for ((task, folder) in listOf("createDistributableImpl" to "main", "createReleaseDistributableImpl" to "main-release")) tasks.matching { it.name == task }.configureEach {
    val app = layout.buildDirectory.dir("compose/binaries/$folder/app").get().asFile
    doLast {
        val programs = app.walkTopDown().filter { it.name == "ffmpeg" || it.name == "ffmpeg.exe" }.toList()
        check(programs.isNotEmpty()) { "Falta FFmpeg: compílalo antes con desktop/ffmpeg/compilar.sh" }
        programs.forEach { it.setExecutable(true, false); check(it.canExecute()) }
    }
}

compose.desktop {
    application {
        mainClass = "com.myownplayer.app.MainKt"
        // Recolector sencillo y que devuelve al sistema la memoria que ya no usa.
        jvmArgs += listOf("-Xmx384m", "-Xms32m", "-XX:+UseSerialGC", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=25", "-Dfile.encoding=UTF-8")
        if (System.getProperty("os.name") == "Linux") jvmArgs += listOf("--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt=ALL-UNNAMED")
        buildTypes.release.proguard { isEnabled = false }
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Dmg)
            packageName = "MyOwnPlayer"
            packageVersion = "1.4.4"
            description = "Reproductor de música que comparte canciones con tu teléfono"
            licenseFile = rootProject.file("LICENSE")
            appResourcesRootDir = layout.projectDirectory.dir("recursos")
            modules("java.sql", "java.naming", "jdk.crypto.ec", "jdk.unsupported")
            vendor = "MyOwnPlayer"
            // Los .rpm y .deb se hacen con desktop/instaladores/linux.sh.
            linux { iconFile = file("iconos/icono.png") }
            windows { iconFile = file("iconos/icono.ico"); menu = true; shortcut = true; upgradeUuid = "3b7f5a0e-6a0c-4a53-9d0e-0f6c5f5a7c11" }
            macOS { iconFile = file("iconos/icono.icns"); bundleID = "com.myownplayer.app" }
        }
    }
}
