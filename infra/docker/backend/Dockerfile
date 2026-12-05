# 빌드: 프로젝트의 Maven Wrapper 사용
FROM eclipse-temurin:21-jdk AS build

WORKDIR /app

# Maven reads all module POMs before selecting the API and its dependencies.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY common/pom.xml common/pom.xml
COPY common/src/ common/src/
COPY api/pom.xml api/pom.xml
COPY api/src/ api/src/
COPY batch/pom.xml batch/pom.xml

RUN bash ./mvnw --batch-mode --no-transfer-progress \
    -pl api -am -DskipTests package

# 실행: 빌드한 JAR만 포함
FROM eclipse-temurin:21-jre

WORKDIR /app

# 실행 jar는 api 모듈에서만 나온다 (common은 라이브러리 jar)
COPY --from=build /app/api/target/*.jar app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]