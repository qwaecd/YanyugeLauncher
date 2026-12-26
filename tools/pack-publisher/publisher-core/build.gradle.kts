plugins {
    `java-library`
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.tomlj:tomlj:2.2.0")
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("net.lingala.zip4j:zip4j:2.12.0")
    compileOnly("org.jetbrains:annotations:26.1.0")
    testCompileOnly("org.jetbrains:annotations:26.1.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
}
