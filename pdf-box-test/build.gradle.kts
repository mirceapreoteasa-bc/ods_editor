import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * PC tests of the app's PDF code in ../pdf-box: the same source, with PdfBox-Android's package
 * names swapped for the desktop PDFBox 2 from the Ubuntu package libpdfbox2-java (the same
 * library; PdfBox-Android is a port of it). Nothing from here goes into the app.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

val generated = layout.buildDirectory.dir("generated/pdfbox")

val desktopSource by tasks.registering(Sync::class) {
    from("../pdf-box/src/main/kotlin")
    into(generated)
    filter { line -> line.replace("com.tom_roush.pdfbox", "org.apache.pdfbox").replace("com.tom_roush.fontbox", "org.apache.fontbox") }
}

sourceSets["main"].kotlin.srcDir(desktopSource)

val systemJars = listOf("pdfbox2.jar", "fontbox2.jar", "commons-logging.jar").map { "/usr/share/java/$it" }

dependencies {
    implementation(project(":pdf-core"))
    implementation(files(systemJars))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    // the app's own font files
    systemProperty("fonts", rootProject.file("app/src/main/assets/fonts").path)
    // REAL_PDFS=list.txt (one path a line) REAL_OUT=dir: fill / add text to real files
    environment("REAL_PDFS", System.getenv("REAL_PDFS") ?: "")
    environment("FORM_OUT", System.getenv("FORM_OUT") ?: "")
}
