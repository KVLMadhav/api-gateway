FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
COPY src ./src
RUN mvn -B -ntp package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/target/app.jar ./app.jar
COPY --from=build /src/target/lib ./lib
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "app.jar:lib/*", "demo.Main"]
CMD ["gateway"]
