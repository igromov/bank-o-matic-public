# syntax=docker/dockerfile:1

# Stage 1: Build Vue frontend
FROM node:22-alpine AS frontend
WORKDIR /app
COPY frontend/package*.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY frontend/ .
RUN npm run build

# Stage 2: Build Spring Boot jar (jOOQ генерируется из миграций, БД не нужна)
FROM eclipse-temurin:21-jdk AS builder
WORKDIR /app
COPY settings.gradle.kts build.gradle.kts ./
COPY --chmod=755 gradlew ./
COPY gradle gradle
COPY src/main src/main
COPY --from=frontend /app/dist src/main/resources/static/
RUN --mount=type=cache,target=/root/.gradle ./gradlew bootJar --no-daemon

# Stage 3: Runtime
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=builder /app/build/libs/*-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
