# syntax=docker/dockerfile:1.7
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY . .
RUN --mount=type=cache,id=learning-java-maven-repository,target=/root/.m2,sharing=locked mvn -pl settings-service -am -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/settings-service/target/settings-service-*.jar /app/service.jar
EXPOSE 8106
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
