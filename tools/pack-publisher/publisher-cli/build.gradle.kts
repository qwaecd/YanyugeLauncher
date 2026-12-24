plugins {
    `java-library`
}

dependencies {
    implementation(project(":publisher-core"))
    implementation(project(":publisher-source"))
    implementation(project(":publisher-storage"))
}
