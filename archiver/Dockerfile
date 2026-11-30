# 빌드한 jar만 담는 실행 이미지. 먼저 ./gradlew :archiver:bootJar
# Graviton(ARM64)과 Apple Silicon 모두 같은 이미지로 실행된다
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY build/libs/archiver-0.0.1-SNAPSHOT.jar app.jar
# 컨테이너 메모리 제한을 기준으로 힙을 잡는다 (JVM은 cgroup CPU·메모리 제한을 인식)
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "-jar", "app.jar"]
