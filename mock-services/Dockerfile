# syntax=docker/dockerfile:1
# Build context: the repository root (see docker-compose.yml).

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml ./
COPY game-backend/pom.xml game-backend/
COPY mock-services/pom.xml mock-services/
COPY mock-services/src mock-services/src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -pl mock-services -am -DskipTests package

FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app app
WORKDIR /app
COPY --from=build /src/mock-services/target/mock-services.jar app.jar
USER app
EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
