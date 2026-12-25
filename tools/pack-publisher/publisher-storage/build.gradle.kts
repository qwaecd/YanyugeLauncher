plugins {
    `java-library`
}

repositories { mavenCentral() }

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
    testCompileOnly("org.jetbrains:annotations:26.1.0")
    api(project(":publisher-core"))
    implementation("com.qcloud:cos_api:5.6.283")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
    compileOnly("org.jetbrains:annotations:26.1.0")
}

tasks.test { useJUnitPlatform() }

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}
