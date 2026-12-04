// Sarah home base: the Windows service that keeps every session, Sarah's long memory and her brain.
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":analysis"))
    implementation("org.json:json:20240303")
    implementation("com.anthropic:anthropic-java:3.3.0")
    testImplementation("junit:junit:4.13.2")
}

application {
    mainClass.set("com.pulsepointlabs.sarahhome.MainKt")
    applicationName = "sarah-home"
}

val homeVersion = Regex("versionName = \"([^\"]+)\"").find(rootProject.file("app/build.gradle.kts").readText())?.groupValues?.get(1) ?: "dev"
tasks.processResources {
    inputs.property("homeVersion", homeVersion)
    filesMatching("version.txt") { expand("version" to homeVersion) }
}

// The tests send a tailnet Host header, like Tailscale serve does.
tasks.test { systemProperty("jdk.httpclient.allowRestrictedHeaders", "host") }
