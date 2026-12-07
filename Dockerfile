# Stage 1: build the jar with Maven (so you don't need Java or Maven installed to run the demo).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B package -DskipTests

# Stage 2: a small runtime image with only the JRE and the jar.
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 commoncents
COPY --from=build /src/target/common-cents.jar /app/common-cents.jar
USER commoncents
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/common-cents.jar"]
