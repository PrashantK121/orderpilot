# Build from the repo root:  docker build -f auth-server/Dockerfile .
# ---- build stage ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# All module poms first, so dependency downloads are cached between code changes
COPY pom.xml .
COPY agent-service/pom.xml agent-service/
COPY order-mcp-server/pom.xml order-mcp-server/
COPY auth-server/pom.xml auth-server/
RUN mvn -B -q -pl auth-server -am dependency:go-offline || true

COPY auth-server/src auth-server/src
# No -q here, so a failing build prints the real error
RUN mvn -B -pl auth-server -am package -DskipTests

# ---- run stage ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /src/auth-server/target/auth-server-*.jar app.jar
USER app
EXPOSE 9000
# Size the heap from the container's memory limit (important on Kubernetes)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
