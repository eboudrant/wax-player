plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application { mainClass = "server.MainKt" }

tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileTestKotlin") { compilerOptions { javaParameters = true } }

dependencies {
    implementation(project(":base"))
    testImplementation(testFixtures(project(":base")))
    testImplementation(project(":launcher")) // test_launcher
}
