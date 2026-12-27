FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
COPY src src
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
COPY --from=build /build/target/registration-agent-1.0.0.jar app.jar
ENV PORT=80 REGISTRATION_PUBLIC=true REGISTRATION_DATA=/tmp/meridian OPENROUTER_TIMEOUT_SECONDS=130 REGISTRATION_RESET_HOURS=24
CMD ["java", "-XX:MaxRAMPercentage=60", "-XX:TieredStopAtLevel=1", "-jar", "app.jar", "--demo"]
