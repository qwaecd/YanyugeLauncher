plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":publisher-core"))
    implementation(project(":publisher-source"))
    implementation(project(":publisher-storage"))
    implementation("info.picocli:picocli:4.7.7")
    implementation("org.tomlj:tomlj:2.2.0")
    implementation("com.google.code.gson:gson:2.14.0")
    compileOnly("org.jetbrains:annotations:26.1.0")
    testCompileOnly("org.jetbrains:annotations:26.1.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}

// 工具自带静态界面。只在独立工程构建阶段需要 Node，不启动 Vite 开发服务器。
val web = rootProject.layout.projectDirectory.dir("webui")
val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"
val offline = gradle.startParameter.isOffline
val installWeb = tasks.register<Exec>("installWeb") {
    workingDir(web)
    inputs.files(web.file("package.json"), web.file("package-lock.json"))
    outputs.dir(web.dir("node_modules"))
    commandLine(npm, "ci", "--ignore-scripts", "--no-audit", "--no-fund")
    if (offline) args("--offline")
}

val bundleWeb = tasks.register<Exec>("bundleWeb") {
    dependsOn(installWeb)
    workingDir(web)
    inputs.files(web.file("package.json"), web.file("package-lock.json"), web.file("tsconfig.json"), web.file("index.html"))
    inputs.dir(web.dir("src"))
    inputs.dir(web.dir("public"))
    outputs.dir(web.dir("dist"))
    commandLine(npm, "run", "build")
}

val testWeb = tasks.register<Exec>("testWeb") {
    dependsOn(installWeb)
    workingDir(web)
    commandLine(npm, "test")
}

tasks.check {
    dependsOn(testWeb)
}

tasks.processResources {
    from(bundleWeb) { into("webui") }
    for (module in listOf("react", "react-dom", "scheduler")) {
        from(web.file("node_modules/$module/LICENSE")) {
            into("META-INF")
            rename { "$module-LICENSE.txt" }
        }
    }
}

tasks.test {
    useJUnitPlatform { excludeTags("cos") }
    val jar = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.file(jar)
    systemProperty("publisher.jar", jar.get().asFile.absolutePath)
    systemProperty("publisher.version", project.version.toString())
}

tasks.shadowJar {
    archiveFileName.set("pack-publisher-${project.version}.jar")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("libs"))
    manifest.attributes("Main-Class" to "cn.qwaecd.publisher.cli.Publisher",
        "Implementation-Version" to project.version)
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
    filesMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    // 同名许可与声明在发行物中依次保留。
    listOf("META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/NOTICE", "META-INF/NOTICE.txt",
        "LICENSE", "NOTICE").forEach { resource ->
        filesMatching(resource) { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
        append(resource)
    }
    mergeServiceFiles()
}

tasks.register<Test>("cosIntegration") {
    description = "显式使用授权的 COS 开发桶，在新前缀写入合成对象"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("cos") }
    val jar = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.file(jar)
    systemProperty("publisher.jar", jar.get().asFile.absolutePath)
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
