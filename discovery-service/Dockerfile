# syntax=docker/dockerfile:1
# ————— Build stage —————
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

COPY pom.xml .
COPY discovery-service/pom.xml discovery-service/pom.xml
COPY gateway-service/pom.xml gateway-service/pom.xml
COPY credit-service/pom.xml credit-service/pom.xml
COPY notification-service/pom.xml notification-service/pom.xml
COPY insight-service/pom.xml insight-service/pom.xml
COPY telegram-mcp-bot/pom.xml telegram-mcp-bot/pom.xml

COPY discovery-service/src discovery-service/src

RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -pl discovery-service -am package -DskipTests

# ————— Runtime stage —————
FROM eclipse-temurin:17-jre-alpine
RUN addgroup -S lumen && adduser -S -G lumen lumen
WORKDIR /app
COPY --from=build /build/discovery-service/target/discovery-service-1.0.0.jar app.jar
USER lumen
EXPOSE 8761
ENV JAVA_OPTS=""
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -XX:MaxRAMPercentage=75.0 -jar app.jar"]
