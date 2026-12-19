# Corretto 25.0.5.1.2 includes the CVE-2026-114938 fix. PDF rendering needs AWT and font libraries.
FROM amazoncorretto:25-al2023-headful@sha256:1e0e4294c6cb32e814a431cc7029d0cf2d1e1a4afa3ce508424c0f5d694f9594
WORKDIR /app
COPY target/portfolio-headless-*.jar /app/portfolio.jar
USER 10001:10001
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "/app/portfolio.jar"]
