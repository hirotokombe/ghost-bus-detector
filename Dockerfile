# syntax=docker/dockerfile:1

# Stage 1: build the jar with the JDK and the Maven wrapper (same build as CI)
FROM eclipse-temurin:25-jdk AS build
WORKDIR /build

COPY mvnw pom.xml ./
COPY .mvn .mvn
# A Windows checkout can give mvnw Windows line endings, which Linux can't run
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw

COPY src src
# Tests need Docker (Testcontainers), so they run in CI, not inside this build
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -DskipTests package \
    && cp target/*.jar app.jar

# Stage 2: run it with only the Java runtime
FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --uid 10001 ghostbus
COPY --from=build /build/app.jar app.jar
USER ghostbus
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]