// CI-only harness: compiles the app's SSH engine (V2rayNG/app/src/main/java/com/v2ray/ang/core/ssh)
// on a plain JVM and tests it against real SSH servers started by start-servers.sh.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
rootProject.name = "ssh-engine-test"
