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
# Autorité de certification de la base MySQL gérée (Aiven, certificat public) : ajoutée aux autorités de confiance de
# Java, pour une connexion chiffrée ET vérifiée (DB_SSL_MODE=VERIFY_IDENTITY). Les autres autorités restent en place.
COPY certs/db-ca.pem /tmp/db-ca.pem
RUN keytool -importcert -cacerts -noprompt -alias kifaa-db-ca -file /tmp/db-ca.pem -storepass changeit \
    && rm /tmp/db-ca.pem
WORKDIR /app
COPY --from=build /src/target/kifaa-backend-*.jar /app/kifaa.jar
USER kifaa
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/kifaa.jar"]
