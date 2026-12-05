# Build context: backend/. Build only batch and its common dependency.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY common/pom.xml common/pom.xml
COPY common/src/ common/src/
COPY api/pom.xml api/pom.xml
COPY batch/pom.xml batch/pom.xml
COPY batch/src/ batch/src/
RUN bash ./mvnw --batch-mode --no-transfer-progress -pl batch -am -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/batch/target/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
