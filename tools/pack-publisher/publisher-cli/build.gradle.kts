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

tasks.test {
    useJUnitPlatform()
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
    mergeServiceFiles()
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
