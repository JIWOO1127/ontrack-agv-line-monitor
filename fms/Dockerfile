# FMS(AGV 배차 서버) 이미지. 빌드: docker compose -f compose.fms.yml build fms
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN chmod +x gradlew
COPY src src
RUN ./gradlew bootJar -x test --no-daemon

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/build/libs/fms.jar /app/fms.jar
# 기준정보 JSON 은 이미지에 넣지 않고 마운트한다(/app/master-data). 없으면 FMS 가 시작하지 않는다.
ENV FMS_MASTER_DATA_DIR=/app/master-data
USER 10001
ENTRYPOINT ["java", "-jar", "/app/fms.jar"]
