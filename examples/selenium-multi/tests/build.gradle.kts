plugins { kotlin("jvm") version "2.3.0" }

repositories { mavenCentral() }

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.seleniumhq.selenium:selenium-java:4.55.0")
}

tasks.test {
    useJUnitPlatform()
    // The application is outside this build, so an earlier result says nothing.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
}
