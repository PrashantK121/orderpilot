# Build from the repo root:  docker build -f order-mcp-server/Dockerfile .
# ---- build stage ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# All module poms first, so dependency downloads are cached between code changes
COPY pom.xml .
COPY agent-service/pom.xml agent-service/
COPY order-mcp-server/pom.xml order-mcp-server/
COPY auth-server/pom.xml auth-server/
RUN mvn -B -q -pl order-mcp-server -am dependency:go-offline || true

COPY order-mcp-server/src order-mcp-server/src
# No -q here, so a failing build prints the real error
RUN mvn -B -pl order-mcp-server -am package -DskipTests

# ---- run stage ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /src/order-mcp-server/target/order-mcp-server-*.jar app.jar
USER app
EXPOSE 8081 5006
# Size the heap from the container's memory limit (important on Kubernetes)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
