plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    `java-test-fixtures` // `testing`: what Python has in unittest and unittest.mock
}

// the tests replace functions by the names of their parameters. `src/native` is the other base, without Java: tools/native.sh makes that
kotlin { compilerOptions { javaParameters = true } }

tasks.withType<JavaCompile>().configureEach { options.compilerArgs.add("-parameters") }

dependencies {
    implementation(libs.sqlite)
    testFixturesApi(libs.junit)
    testFixturesImplementation(libs.bytebuddy)
    testFixturesImplementation(libs.bytebuddy.agent)
    testImplementation(libs.junit)
}
