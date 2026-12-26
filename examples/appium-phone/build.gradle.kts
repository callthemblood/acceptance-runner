plugins { kotlin("jvm") version "2.3.0" }

repositories { mavenCentral() }

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.seleniumhq.selenium:selenium-java:4.55.0")
    testImplementation("io.appium:java-client:11.1.0")
}

tasks.test {
    useJUnitPlatform()
    // The phone is outside this build, so an earlier result says nothing.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
}
