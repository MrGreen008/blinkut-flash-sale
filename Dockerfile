FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /source
COPY pom.xml ./
COPY common common
COPY catalog catalog
COPY inventory inventory
COPY checkout checkout
COPY payment payment
COPY notification notification
COPY integration-tests/pom.xml integration-tests/pom.xml
RUN --mount=type=cache,id=blinkut-maven,target=/root/.m2 mvn -B -ntp -pl catalog,inventory,checkout,payment,notification -am -Dmaven.test.skip=true package

FROM eclipse-temurin:17-jre-alpine
ARG SERVICE
COPY --from=build /source/${SERVICE}/target/*-exec.jar /app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "/app.jar"]
