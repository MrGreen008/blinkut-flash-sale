FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /source
COPY . .
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre-alpine
ARG SERVICE
COPY --from=build /source/${SERVICE}/target/*-exec.jar /app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "/app.jar"]
