FROM eclipse-temurin:21-jre
COPY claj-metrics.jar claj-metrics.jar
EXPOSE 8080
ENTRYPOINT ["java"]
CMD ["-jar", "claj-metrics.jar"]
