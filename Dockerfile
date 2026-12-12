# syntax=docker/dockerfile:1
# Locally (docker compose up --build) the image is built from the code: build compiles, app keeps
# just what the image needs, and the last stage runs it. The CI already has the jar and the agent
# from Build & Test, and passes them as a build context named app (--build-context app=<dir>):
# that replaces the app stage, so build doesn't run and Gradle doesn't run inside Docker.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
# Dependencies first: this layer is reused while build.gradle.kts doesn't change.
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew dependencies --no-daemon -q > /dev/null
COPY newrelic newrelic
COPY src src
RUN ./gradlew bootJar copyNewRelic --no-daemon -q

# Same layout as build/ (libs/app.jar and newrelic/), the one the CI's build context has.
FROM scratch AS app
COPY --from=build /app/build/libs/app.jar /libs/app.jar
COPY --from=build /app/build/newrelic /newrelic

FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app --no-create-home app
WORKDIR /app
COPY --from=app /libs/app.jar app.jar
COPY --from=app /newrelic newrelic
USER app
EXPOSE 8080
# The agent stays off until the environment turns it on with a license key (see .env.example).
ENV SPRING_PROFILES_ACTIVE=production \
    NEW_RELIC_APP_NAME=permissions \
    NEW_RELIC_AGENT_ENABLED=false
ENTRYPOINT ["java", "-javaagent:/app/newrelic/newrelic.jar", "-jar", "/app/app.jar"]
