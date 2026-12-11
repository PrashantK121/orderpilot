# Build from the repo root:  docker build -f agent-service/Dockerfile .
# ---- build stage ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# All module poms first, so dependency downloads are cached between code changes
COPY pom.xml .
COPY agent-service/pom.xml agent-service/
COPY order-mcp-server/pom.xml order-mcp-server/
COPY auth-server/pom.xml auth-server/
RUN mvn -B  -pl agent-service -am dependency:go-offline || true

COPY agent-service/src agent-service/src
RUN mvn -B  -pl agent-service -am package -DskipTests

# ---- run stage ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /src/agent-service/target/agent-service-*.jar app.jar
USER app
EXPOSE 8080 5005
# Size the heap from the container's memory limit (important on Kubernetes)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
