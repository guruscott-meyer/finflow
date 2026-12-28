# Builds one FinFlow service. Pass its module name: --build-arg SERVICE=account-service
# The jar is built with Maven here, then copied into a small Java runtime image.

FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /src
ARG SERVICE

# Poms first, so a code change does not download the dependencies again.
COPY pom.xml ./
COPY finflow-security/pom.xml finflow-security/
COPY finflow-events/pom.xml finflow-events/
COPY account-service/pom.xml account-service/
COPY transfer-service/pom.xml transfer-service/
COPY ledger-service/pom.xml ledger-service/
COPY fraud-detection-service/pom.xml fraud-detection-service/
COPY notification-service/pom.xml notification-service/

# Code last: only the chosen service and the shared modules it needs.
COPY finflow-security/src finflow-security/src
COPY finflow-events/src finflow-events/src
COPY ${SERVICE}/src ${SERVICE}/src
RUN mvn -B -ntp -pl "${SERVICE}" -am -DskipTests package

FROM eclipse-temurin:21-jre
ARG SERVICE
# Kubernetes checks that the container does not run as root (helm/values: runAsUser 10001).
RUN groupadd --gid 10001 app \
 && useradd --uid 10001 --gid 10001 --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=build "/src/${SERVICE}/target/*.jar" /app/app.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
