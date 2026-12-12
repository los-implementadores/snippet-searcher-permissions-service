plugins {
    java
    checkstyle
    pmd
    jacoco
    id("org.springframework.boot") version "4.1.3"
    id("io.spring.dependency-management") version "1.1.7"
    id("com.diffplug.spotless") version "7.2.1"
}

group = "org.snippetsearcher"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
}

// New Relic agent: resolved by Gradle but kept off the classpath. The Dockerfile attaches it with
// -javaagent (see copyNewRelic).
val newRelic: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

val newRelicVersion = "9.5.0"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    // Redis Streams: reads another service's .out stream and publishes to this one's (messaging/)
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    // Distributed tracing across Redis Streams. Without the agent every call is a no-op.
    implementation("com.newrelic.agent.java:newrelic-api:$newRelicVersion")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-restclient-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
    // A real Redis and a real Postgres for what H2 can't play: consumer groups, ON CONFLICT, SKIP
    // LOCKED (see Containers in the tests). The rest of the tests keep H2.
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.awaitility:awaitility")
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    newRelic("com.newrelic.agent.java:newrelic-agent:$newRelicVersion")
}

checkstyle {
    toolVersion = "10.17.0"
    configFile = rootProject.file("config/checkstyle/checkstyle.xml")
    // A warning fails the build (and the pre-commit hook): if it could be ignored, nobody would look.
    maxWarnings = 0
}

pmd {
    toolVersion = "7.3.0"
    isConsoleOutput = true
    ruleSetFiles = files("${rootProject.projectDir}/config/pmd/pmd-rules.xml")
    ruleSets = listOf()
}

spotless {
    java {
        googleJavaFormat("1.22.0")
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

// Classes with no logic of their own, left out of the coverage report and the minimum: the Spring
// Boot entry point, the @ConfigurationProperties records (*Properties: the values come from the
// YAML) and SchedulingConfig (only annotations).
val coverageExclusions =
    listOf(
        "org/snippetsearcher/permissions/Application.class",
        "**/*Properties.class",
        "**/SchedulingConfig.class",
    )

fun coveredClasses() = sourceSets.main.get().output.asFileTree.matching { exclude(coverageExclusions) }

tasks.jacocoTestReport {
    classDirectories.setFrom(coveredClasses())
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

// Fails the build if coverage drops below the minimum, and says how much it got and how much was
// required. The minimum goes up, never down: the same as printscript-service.
tasks.jacocoTestCoverageVerification {
    classDirectories.setFrom(coveredClasses())
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "0.85".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                minimum = "0.75".toBigDecimal()
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification)
}

// Fixed name so the Dockerfile doesn't depend on the project name or version.
tasks.bootJar {
    archiveFileName.set("app.jar")
}

// Puts the agent and its config side by side in build/newrelic: the agent reads newrelic.yml from
// the directory of newrelic.jar.
val copyNewRelic by tasks.registering(Sync::class) {
    description = "Copies the New Relic agent and its config to build/newrelic."
    group = "build"
    from(newRelic) {
        rename { "newrelic.jar" }
    }
    from("newrelic") {
        include("newrelic.yml")
    }
    into(layout.buildDirectory.dir("newrelic"))
}

// Points git at the versioned hooks in hooks/ (core.hooksPath). Runs before any compilation, so
// nobody has to remember to install them, and a change to a hook reaches everyone on the next pull.
val installGitHooks by tasks.registering(Exec::class) {
    description = "Configures git to use the hooks in hooks/ (core.hooksPath)."
    group = "build setup"
    val gitDir = layout.projectDirectory.file(".git").asFile
    val currentHooksPath =
        providers
            .exec {
                commandLine("git", "config", "--get", "core.hooksPath")
                isIgnoreExitValue = true
            }
            .standardOutput
            .asText
            .map { it.trim() }
    onlyIf("it is a git clone") { gitDir.exists() }
    // An existing core.hooksPath (a global hook manager, for example) is left alone: that person's
    // hooks would silently stop running in this repo.
    onlyIf("no core.hooksPath is configured") {
        val current = currentHooksPath.get()
        if (current.isNotEmpty() && current != "hooks") {
            logger.warn(
                "git already uses core.hooksPath=$current, so the hooks in hooks/ are not configured. " +
                    "To use them in this repo: git config core.hooksPath hooks",
            )
        }
        current.isEmpty()
    }
    commandLine("git", "config", "core.hooksPath", "hooks")
}

tasks.compileJava {
    dependsOn(installGitHooks)
}
