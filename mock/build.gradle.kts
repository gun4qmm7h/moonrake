// A fake Moonraker with a simulated printer. Used by the tests, and runnable on its own:
//   ./gradlew :mock:run            (listens on this machine only)
//   ./gradlew :mock:run --args="--lan"   (reachable from a phone on the same network)
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application { mainClass.set("app.moonrake.mock.MainKt") }

dependencies {
    implementation(libs.serialization.json)
    implementation(libs.mockwebserver)
}
