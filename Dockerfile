# --- build ---
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

# --- runtime ---
FROM eclipse-temurin:17-jre
RUN useradd --system --uid 10001 kifaa
WORKDIR /app
COPY --from=build /src/target/kifaa-backend-*.jar /app/kifaa.jar
USER kifaa
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/kifaa.jar"]
