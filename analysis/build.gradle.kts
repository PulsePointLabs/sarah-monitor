// The analysis the phone and the home base share: the very same source files the app compiles (no copies, so the
// PC can't drift from the phone). Only files with no Android imports belong here.
plugins { id("org.jetbrains.kotlin.jvm") }

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

sourceSets {
    main {
        kotlin {
            srcDir("../app/src/main/java")
            include(
                "com/pulsepointlabs/sarahmonitor/core/BodySignals.kt",
                "com/pulsepointlabs/sarahmonitor/core/BodyMotion.kt",
                "com/pulsepointlabs/sarahmonitor/core/ReadingTrend.kt",
                // 0.71.1: the PC judges pressure quality by the phone's own rule (audit finding 2).
                "com/pulsepointlabs/sarahmonitor/core/PressureQuality.kt",
                "com/pulsepointlabs/sarahmonitor/hrv/Hrv.kt",
                // 0.73: the safety watch is replayed over every recording on the PC (no false alarms on real data).
                "com/pulsepointlabs/sarahmonitor/safety/SafetyDetect.kt",
                // 0.75: the alert page's privacy screen runs on the home base too.
                "com/pulsepointlabs/sarahmonitor/safety/SafetyNote.kt",
                // 0.75.2: the ectopy detector is replayed over real recordings on the PC.
                "com/pulsepointlabs/sarahmonitor/hrv/Ectopy.kt"
            )
        }
    }
}
