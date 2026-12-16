plugins {
    application
}

application { mainClass.set("org.dru.agm.mcp.AgmServer") }

group = "org.dru"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    implementation("tools.aqua:z3-turnkey:4.14.1")
    implementation("com.google.code.gson:gson:2.13.2")
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    useJUnitPlatform { excludeTags("native") }
}

tasks.register<Test>("nativeTest") {
    group = "verification"
    description = "Compile and execute Win64 NASM integration tests"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("native") }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("generateNasmExample32") {
    group = "examples"
    description = "Build the MicroIR audio example as a Win32 object and DLL"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.NasmExample")
    args(layout.buildDirectory.dir("examples").get().asFile, "X86_32",
        providers.gradleProperty("floatingPoint").getOrElse("SSE2"),
        providers.gradleProperty("size").getOrElse("false"))
}

tasks.register<JavaExec>("generateNasmExample") {
    group = "examples"
    description = "Build and run the MicroIR audio example as a Windows x64 DLL"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.NasmExample")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("examples").get().asFile, "X86_64",
        providers.gradleProperty("floatingPoint").getOrElse("SSE2"),
        providers.gradleProperty("size").getOrElse("false"))
}

tasks.register<JavaExec>("benchmarkNasm") {
    group = "verification"
    description = "Compare Win64 machine code and native execution before and after AST optimization"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.codegen.nasm.NasmBenchmark")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("benchmark").get().asFile)
}

tasks.register<JavaExec>("measureFuture") {
    group = "verification"
    description = "Measure verified continuations on training and validation programs"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.FutureRewards")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("rewards").get().asFile)
}

tasks.register<JavaExec>("valueRewards") {
    group = "verification"
    description = "Compare learned size estimates and probability-guided beam search"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.RewardRollout")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("rewards").get().asFile,
        providers.gradleProperty("slmPython").getOrElse("build/slm-env/Scripts/python.exe"), "value",
        providers.gradleProperty("searchOnly").getOrElse("false"))
}

tasks.register<JavaExec>("beamRewards") {
    group = "verification"
    description = "Compare greedy decoding, second choices and beam search on held-out programs"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.RewardRollout")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("rewards").get().asFile,
        providers.gradleProperty("slmPython").getOrElse("build/slm-env/Scripts/python.exe"), "beam")
}

tasks.register<JavaExec>("compareFuture") {
    group = "verification"
    description = "Compare original, matched one-step and cumulative selectors in one native run"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.RewardRollout")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("rewards").get().asFile,
        providers.gradleProperty("slmPython").getOrElse("build/slm-env/Scripts/python.exe"), "future")
}

tasks.register<JavaExec>("rolloutRewards") {
    group = "verification"
    description = "Run saved selectors repeatedly and measure complete verified NASM trajectories"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.RewardRollout")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("rewards").get().asFile,
        providers.gradleProperty("slmPython").getOrElse("build/slm-env/Scripts/python.exe"))
}

tasks.register<JavaExec>("measureRewards") {
    group = "verification"
    description = "Measure verified node rewrites using Win64 code size, raw DEFLATE and native timings"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.MachineRewards")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("rewards").get().asFile)
}

tasks.register<JavaExec>("generateRenderExample") {
    group = "examples"
    description = "Generate standalone Java 25 source for the MicroIR audio example"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.RenderExample")
    args(layout.buildDirectory.dir("examples").get().asFile)
}

for (mode in listOf("generate", "score")) {
    tasks.register<JavaExec>("${mode}Actions") {
        group = "verification"
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass.set("org.dru.agm.ast.optimization.AstActionExperiment")
        args(mode, layout.buildDirectory.dir("actions").get().asFile)
    }
}

tasks.register<JavaExec>("scoreSlm") {
    group = "verification"
    description = "Decode, validate and evaluate held-out MicroIR predictions"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.AstPredictionScorer")
    args(layout.buildDirectory.file("training/microir.jsonl").get().asFile,
        providers.gradleProperty("predictions").getOrElse("build/slm"))
}

tasks.register<JavaExec>("generateTrainingData") {
    group = "verification"
    description = "Verify and export MicroIR optimization traces as JSON Lines"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.dru.agm.ast.optimization.AstTrainingData")
    args(layout.buildDirectory.file("training/microir.jsonl").get().asFile,
        providers.gradleProperty("programsPerType").getOrElse("100"),
        providers.gradleProperty("firstSeed").getOrElse("0"))
}
