plugins {
    `java-library`
    application
}

application {
    mainClass.set("org.dru.agm.asm.source.AsmCli")
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

group = "org.dru"
version = "1.0-SNAPSHOT"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("tools.aqua:z3-turnkey:4.14.1")

    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform { excludeTags("native") }
}

tasks.register<Test>("nativeTest") {
    inputs.property("crinkler", providers.environmentVariable("AGM_CRINKLER").orElse(""))
    outputs.upToDateWhen { System.getenv("AGM_CRINKLER") == null }
    inputs.files(fileTree(".local/4klang") { include("4klang.asm", "4klang.inc") })
    group = "verification"
    description = "Run integration tests that require NASM"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("native") }
}
