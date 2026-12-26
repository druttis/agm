plugins {
    `java-library`
    application
}

application {
    mainClass.set("org.dru.agm.asm.source.AsmCli")
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

group = "org.dru"
version = "1.0.2-preview.3"

tasks.jar {
    from("LICENSE") { into("META-INF") }
}

distributions {
    main {
        contents {
            from("LICENSE", "README.md", "INSTRUCTIONS.md", "CHANGELOG.md", "THIRD-PARTY.md")
            from("licenses") { into("licenses") }
            from("examples") {
                include("optimize.asm", "include/copies.inc", "project/demo.agm", "project/main.asm", "project/helper.asm")
                into("examples")
            }
        }
    }
}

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
    useJUnitPlatform { excludeTags("native", "optional") }
}

tasks.register<Test>("nativeTest") {
    group = "verification"
    description = "Run integration tests that require NASM"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("native")
        excludeTags("optional")
    }
}

tasks.register<Test>("optionalTest") {
    inputs.property("projectObjects", providers.environmentVariable("AGM_PROJECT_OBJECTS").orElse(""))
    outputs.upToDateWhen { System.getenv("AGM_PROJECT_OBJECTS") == null }
    inputs.property("demos", providers.environmentVariable("AGM_DEMOS").orElse(""))
    outputs.upToDateWhen { System.getenv("AGM_DEMOS") == null }
    inputs.property("corpus", providers.environmentVariable("AGM_CORPUS").orElse(""))
    outputs.upToDateWhen { System.getenv("AGM_CORPUS") == null }
    inputs.property("crinkler", providers.environmentVariable("AGM_CRINKLER").orElse(""))
    outputs.upToDateWhen { System.getenv("AGM_CRINKLER") == null }
    inputs.files(fileTree(".local/4klang") { include("4klang.asm", "4klang.inc") })
    group = "verification"
    description = "Run local 4klang and Crinkler integration tests"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("optional") }
}

tasks.register<JavaExec>("benchmark") {
    group = "verification"
    description = "Measure the Java pipeline and generate NASM reference inputs"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.asm.AsmBenchmark")
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xmx1g")
    args(layout.buildDirectory.dir("benchmark").get().asFile)
}
