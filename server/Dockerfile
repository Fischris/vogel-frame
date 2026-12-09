FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /workspace

COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src ./src
RUN mvn -B package -DskipTests

FROM eclipse-temurin:25-jre
WORKDIR /app

RUN groupadd --gid 10001 appgroup \
    && useradd --uid 10001 --gid 10001 --shell /usr/sbin/nologin --no-create-home appuser \
    && mkdir -p /data \
    && chown -R 10001:10001 /app /data

COPY --from=build --chown=10001:10001 /workspace/target/vogel-frame-server-*.jar /app/app.jar

USER 10001:10001

ENV JAVA_OPTS="-Djava.awt.headless=true -XX:MaxRAMPercentage=75.0"
EXPOSE 8080

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]