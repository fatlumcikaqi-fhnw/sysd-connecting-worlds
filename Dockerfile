FROM quay.io/quarkus/ubi-quarkus-mandrel-builder-image:jdk-21@sha256:b6675e4757ad4ec8fa9d9ef50b9b733293c35dd7a695c1efd9a7329d5ee6843c as build

WORKDIR /app

# Copy the files
COPY .mvn ./.mvn
COPY mvnw ./mvnw
COPY pom.xml ./pom.xml
COPY src ./src

RUN ./mvnw package -Dnative -DskipTests


FROM quay.io/quarkus/quarkus-micro-image:2.0@sha256:6ba0458812b5d27a843abd8c3e846217dfe1d669c0752fd4db715f4c3bb14c93
WORKDIR /work/
RUN chown 1001 /work \
    && chmod "g+rwX" /work \
    && chown 1001:root /work
COPY --from=build --chown=1001:root /app/target/*-runner /work/application

EXPOSE 8080
USER 1001

ENTRYPOINT ["./application", "-Dquarkus.http.host=0.0.0.0"]
