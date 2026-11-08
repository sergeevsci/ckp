FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S ckp && adduser -S ckp -G ckp
WORKDIR /app
COPY --from=build /app/target/ckp-0.1.0.jar app.jar
USER ckp
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
